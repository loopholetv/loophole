package io.github.loopholetv.multiview

import androidx.media3.common.Player
import io.github.loopholetv.i18n.UiText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

/** One cell of the grid that holds a picture: a live channel or a recording. Used on the main thread. */
interface Picture {
    val id: Int
    val source: TileSource
    val status: TileStatus

    /** The name for the strip; null until it is known, and for a locked channel. */
    val name: UiText?

    /** Completes when the next picture may start opening. */
    val settled: CompletableDeferred<Unit>
    val released: Boolean

    /** Whether a first video frame was drawn. */
    val hasRenderedFirstFrame: Boolean

    /** The player a view draws; null when none exists. */
    val player: Player?

    /** Whether this picture holds, or is about to hold, a decoder: it counts against the picture cap. */
    val holdsDecoder: Boolean

    /** Whether a player exists now, so a decoder is, or is about to be, in use. */
    val decoderHeld: Boolean

    /** Whether the picture may be the one with sound: it is opening or playing, and its audio did not fail. */
    val canHaveSound: Boolean

    /** A recording still being written. */
    val inProgress: Boolean get() = false

    /** Turns the sound of this picture on or off; a picture is made muted. */
    fun setSound(on: Boolean)

    /** Limits the video this picture's player selects, now and for the players it makes later. */
    fun setMaxVideo(width: Int, height: Int)

    /** Looks again at whether this picture is silent: ready for long, never drawing, while another one draws. */
    fun checkSilent()

    /** Lets go of everything and never opens again. Idempotent. */
    fun release()
}

/**
 * What the two kinds of picture share: the status, the player, the sound switch and the watch for a picture that
 * is ready but never draws. Work that a player callback starts is moved to the next turn of the main loop
 * ([later]) so a player is never released from inside its own callback.
 */
abstract class PlayerPicture(
    final override val id: Int,
    protected val scope: CoroutineScope,
    protected val clockMs: () -> Long,
    protected val hooks: TileHooks,
) : Picture, TilePlayerListener {

    final override var status: TileStatus = TileStatus.Connecting
        private set

    final override var name: UiText? = null
        protected set

    final override val settled = CompletableDeferred<Unit>()

    final override var released = false
        protected set

    final override var hasRenderedFirstFrame = false
        protected set

    final override val player: Player? get() = player0?.player

    final override val decoderHeld: Boolean get() = !released && player0 != null

    final override val canHaveSound: Boolean
        get() = !released && !audioFailed && (status == TileStatus.Connecting || status == TileStatus.Playing)

    protected var player0: TilePlayer? = null

    /** Bumped by every reopen and by release; work that carries an older value is dropped. */
    protected var generation = 0

    /** Whether a player is attached: events from one that was released meanwhile are not this picture's. */
    protected var opened = false

    /** Set once the audio of this picture failed: it plays on without sound for good. */
    protected var audioFailed = false

    /** When the current player last became ready and meant to play, without leaving that state since; else null. */
    protected var readyAtMs: Long? = null

    private var soundWanted = false
    private var silentJob: Job? = null

    final override fun setSound(on: Boolean) {
        if (soundWanted == on) return
        soundWanted = on
        player0?.let(::applySound)
    }

    final override fun setMaxVideo(width: Int, height: Int) {
        player0?.setMaxVideo(width, height)
    }

    /** Takes [p] as this picture's player, in the sound state and with the video limit the picture is in. */
    protected fun attach(p: TilePlayer) {
        p.listener = this
        player0 = p
        hooks.maxVideo()?.let { (w, h) -> p.setMaxVideo(w, h) }
        opened = true
        applySound(p)
        // A view draws the player of the moment: a reconnect brings a new one.
        hooks.changed(this)
    }

    private fun applySound(p: TilePlayer) {
        p.setSound(soundWanted && !audioFailed)
        if (audioFailed) p.disableAudio()
    }

    protected fun setStatus(next: TileStatus) {
        if (status == next) return
        status = next
        hooks.changed(this)
    }

    /** Runs [block] on a later turn of the main loop, unless the picture was reopened or released meanwhile. */
    protected fun later(mine: Int, block: () -> Unit) {
        scope.launch {
            yield()
            if (mine != generation || released) return@launch
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                onUnexpected()
            }
        }
    }

    /** Something this picture's own code did not expect failed. */
    protected abstract fun onUnexpected()

    /** The picture is ready and has drawn nothing for [NO_FRAME_MS] while another one draws: a decoder failure. */
    protected abstract fun silentFailure()

    /** Notes that the player became ready, and starts the clock of the first frame. */
    protected fun noteReady() {
        if (readyAtMs == null) readyAtMs = clockMs()
        if (silentJob != null) return
        val mine = generation
        silentJob = scope.launch {
            // The time counts only while a frame is due: a player that re-buffers starts its eight seconds again.
            while (true) {
                delay(SILENT_POLL_MS)
                if (mine != generation) return@launch
                val p = player0 ?: return@launch
                if (!p.isRenderingReady()) {
                    readyAtMs = null
                } else {
                    val since = readyAtMs ?: clockMs().also { readyAtMs = it }
                    if (clockMs() - since >= NO_FRAME_MS) checkSilent()
                }
            }
        }
    }

    /** The message for a picture that is ready and draws nothing, once [isSilent] said so. */
    protected fun silentReason(): Int {
        val p = player0
        // Nothing the renderers can show was selected: the format is the problem, not how many decoders there are.
        return if (p != null && p.hasVideoTrack() && !p.hasSupportedVideoTrack()) {
            hooks.formatUnsupported(this, p.videoMimeType())
        } else {
            hooks.decoderFailed(this, noDecoder = false)
        }
    }

    override fun checkSilent() {
        later(generation) { if (isSilent()) silentFailure() }
    }

    private fun isSilent(): Boolean {
        val ready = readyAtMs ?: return false
        val p = player0 ?: return false
        return opened && status == TileStatus.Playing && !hasRenderedFirstFrame && p.isRenderingReady() &&
            clockMs() - ready >= NO_FRAME_MS && p.hasVideoTrack() && hooks.anotherRendered(this)
    }

    /** Releases the player, if any; a player that fails to release leaves nothing the picture can still use. */
    protected fun dropPlayer() {
        silentJob?.cancel()
        silentJob = null
        readyAtMs = null
        val old = player0 ?: return
        player0 = null
        old.listener = null
        try {
            old.release()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Nothing more can be done for it.
        }
    }

    companion object {
        /** How long a picture may be ready without drawing a frame, while another one draws, before it counts as failed. */
        const val NO_FRAME_MS = 8_000L

        /** How often the time a picture has been ready without a frame is looked at. */
        private const val SILENT_POLL_MS = 1_000L
    }
}
