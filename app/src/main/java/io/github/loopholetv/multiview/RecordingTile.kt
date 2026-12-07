package io.github.loopholetv.multiview

import androidx.media3.common.PlaybackException
import io.github.loopholetv.R
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.ui.recordings.MAX_REPLAYS_WITHOUT_PROGRESS
import io.github.loopholetv.ui.recordings.REPLAY_DELAY_MS
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

/**
 * One recording picture: plays this TV's recording file through the loopback route, with no provider connection
 * and no slot. It starts where the recording was left (the beginning when that is within [NEAR_END_MS] of the end),
 * never seeks, and never writes a position. A recording that is still being written is read again from where
 * the read ended; one that is finished stops on its last frame. A recording that disappears turns into a message.
 *
 * Used on the main thread; [release] is idempotent and final.
 */
class RecordingTile(
    id: Int,
    override val source: TileSource.Recording,
    scope: CoroutineScope,
    private val recordings: RecordingTileSource,
    private val playerFactory: TilePlayerFactory,
    clockMs: () -> Long,
    hooks: TileHooks,
) : PlayerPicture(id, scope, clockMs, hooks) {

    private var info: RecordingInfo? = null
    private var watchJob: Job? = null
    private var replayJob: Job? = null
    private var paused = false

    /** Where playback was last seen; what a new player starts from after a reopen. */
    private var lastPositionMs = 0L
    private var replays = 0
    private var started = false

    /** Whether the recording was asked to start only now: it has no file to play until it writes its first bytes. */
    private var startsLater = false
    private var startJob: Job? = null

    override val holdsDecoder: Boolean
        get() = !released && (status == TileStatus.Connecting || status == TileStatus.Playing || status is TileStatus.Ended)

    override val inProgress: Boolean get() = info?.inProgress == true

    /**
     * Starts reading the recording's row and playing it. Called once. With [startsLater] the recording has just been
     * asked to start: the picture waits, up to [START_WAIT_MS], for something playable, and is closed if nothing comes.
     */
    fun begin(startsLater: Boolean = false) {
        if (released || watchJob != null) return
        this.startsLater = startsLater
        if (startsLater) {
            startJob = scope.launch {
                delay(START_WAIT_MS)
                if (!released && !started) closeUnstarted()
            }
        }
        watchJob = scope.launch {
            try {
                recordings.observe(source.id)
                    .catch { cause -> if (cause is CancellationException) throw cause else onRow(null, failed = true) }
                    .collect { onRow(it, failed = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (!released) fail(R.string.multiview_error_cant_open)
            }
        }
    }

    /** The channel the recording was made from; null until the row is read. */
    val lock: RecordingLock? get() = info?.lock

    /** Where the picture is now, for the one that goes full screen. */
    fun positionMs(): Long = player0?.positionMs() ?: lastPositionMs

    /** Pauses or resumes this recording; only a picture that plays can be paused. */
    fun togglePause() {
        val p = player0 ?: return
        if (status != TileStatus.Playing) return
        paused = !paused
        p.setPaused(paused)
    }

    override fun release() {
        if (released) return
        released = true
        generation++
        stopWork()
        dropPlayer()
        settled.complete(Unit)
    }

    override fun toString(): String = "RecordingTile(id=$id, status=${status.kind()})"

    // The row

    private suspend fun onRow(row: RecordingInfo?, failed: Boolean) {
        if (released) return
        if (row == null) {
            when {
                failed -> fail(R.string.multiview_error_cant_open)
                // Not playable yet: the wait above ends it if nothing comes.
                startsLater && !started -> Unit
                else -> gone()
            }
            return
        }
        val first = info == null
        // The first row decides: a recording of a locked channel is neither played nor named.
        if (first && !hooks.recordingAllowed(this, row)) return
        if (released) return
        info = row
        if (first && !started) {
            started = true
            name = UiText.Raw(row.title)
            val url = row.url
            if (url == null) {
                fail(R.string.player_error_cast)
            } else {
                open(url, startMs(row))
            }
        }
        hooks.changed(this)
    }

    private fun startMs(row: RecordingInfo): Long {
        val length = row.finishedLengthMs
        return if (!row.inProgress && length != null && length - row.positionMs < NEAR_END_MS) 0L else row.positionMs
    }

    /** The recording was deleted, or can no longer be played. */
    private fun gone() {
        generation++
        stopWork()
        dropPlayer()
        setStatus(TileStatus.Message(UiText.Res(R.string.multiview_recording_gone), offersPicker = false))
        settled.complete(Unit)
    }

    // Playing

    private fun open(url: String, startMs: Long) {
        val mine = ++generation
        opened = false
        hasRenderedFirstFrame = false
        lastPositionMs = startMs
        dropPlayer()
        paused = false
        setStatus(TileStatus.Connecting)
        try {
            val p = playerFactory.create()
            attach(p)
            p.openRecording(url, startMs)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (mine == generation) fail(R.string.multiview_error_cant_open)
        }
    }

    override fun onReady() {
        if (!opened || (status != TileStatus.Connecting && status != TileStatus.Playing)) return
        noteReady()
        setStatus(TileStatus.Playing)
        settled.complete(Unit)
    }

    override fun onRenderedFirstFrame() {
        if (!opened) return
        hasRenderedFirstFrame = true
        hooks.firstFrame(this)
    }

    override fun onEnded() {
        if (!opened) return
        later(generation) { handleEnded() }
    }

    override fun onError(error: PlaybackException) {
        if (!opened) return
        later(generation) { handleError(error) }
    }

    override fun onUnexpected() {
        fail(R.string.multiview_error_cant_open)
    }

    override fun silentFailure() {
        fail(silentReason())
    }

    private fun handleEnded() {
        val position = player0?.positionMs() ?: lastPositionMs
        if (info?.inProgress == true && replays < MAX_REPLAYS_WITHOUT_PROGRESS) {
            readAgainFrom(position)
        } else {
            finish()
        }
    }

    private fun handleError(error: PlaybackException) {
        val position = player0?.positionMs() ?: lastPositionMs
        when (classifyTileFailure(error)) {
            TileFailure.DecoderFailure -> fail(hooks.decoderFailed(this, hasNoDecoder(error)))
            TileFailure.FormatUnsupported -> fail(hooks.formatUnsupported(this, rendererMimeType(error)))
            TileFailure.AudioFailure -> if (audioFailed) {
                fail(R.string.player_error_cast)
            } else {
                audioFailed = true
                reopenAt(position)
            }
            else -> if (info?.inProgress == true && replays < MAX_REPLAYS_WITHOUT_PROGRESS) {
                readAgainFrom(position)
            } else {
                fail(R.string.player_error_cast)
            }
        }
    }

    /** The file being written ended where the read ended: read it again from there after a short wait. */
    private fun readAgainFrom(position: Long) {
        if (position > lastPositionMs) replays = 0
        replays++
        lastPositionMs = position
        val mine = generation
        replayJob?.cancel()
        replayJob = scope.launch {
            delay(REPLAY_DELAY_MS)
            if (mine != generation || released) return@launch
            try {
                reopenAt(position)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                fail(R.string.multiview_error_cant_open)
            }
        }
    }

    private fun reopenAt(position: Long) {
        val url = info?.url
        if (url == null) fail(R.string.player_error_cast) else open(url, position)
    }

    /** A finished recording stopped on its last frame: the player stays, so the frame does too. */
    private fun finish() {
        setStatus(TileStatus.Ended(UiText.Res(R.string.multiview_recording_finished)))
        settled.complete(Unit)
    }

    private fun fail(@androidx.annotation.StringRes reason: Int) {
        generation++
        stopWork()
        dropPlayer()
        setStatus(TileStatus.Message(UiText.Res(reason)))
        settled.complete(Unit)
    }

    /** The recording never became playable: this picture is closed like one that gave way to it, and offers the picker. */
    private fun closeUnstarted() {
        generation++
        stopWork()
        dropPlayer()
        setStatus(TileStatus.Closed(UiText.Res(R.string.multiview_closed_for_recording)))
        settled.complete(Unit)
    }

    private fun stopWork() {
        watchJob?.cancel()
        replayJob?.cancel()
        startJob?.cancel()
    }

    companion object {
        /** A recording left within this long of its end starts from its beginning. */
        const val NEAR_END_MS = 30_000L

        /** How long a picture waits for a recording that was just asked to start to have something to play. */
        const val START_WAIT_MS = 20_000L
    }
}
