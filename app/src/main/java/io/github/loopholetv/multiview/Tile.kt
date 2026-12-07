@file:OptIn(UnstableApi::class)

package io.github.loopholetv.multiview

import androidx.annotation.OptIn
import androidx.annotation.StringRes
import androidx.core.net.toUri
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.source.UnrecognizedInputFormatException
import io.github.loopholetv.R
import io.github.loopholetv.data.db.ChannelEntity
import io.github.loopholetv.data.db.displayName
import io.github.loopholetv.data.stalker.StalkerAuthException
import io.github.loopholetv.data.stalker.StalkerLinkException
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.player.ResolvedStream
import io.github.loopholetv.player.StreamResolver
import io.github.loopholetv.player.errorReason
import io.github.loopholetv.player.hasCause
import io.github.loopholetv.player.httpCode
import io.github.loopholetv.player.isHlsUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What a picture's player tells the picture. Called on the main thread. */
interface TilePlayerListener {
    fun onReady()
    fun onRenderedFirstFrame()
    fun onError(error: PlaybackException)

    /** The player reached the end of what it was given. */
    fun onEnded() = Unit
}

/** The player of one picture. One open provider connection at most, and none once [release] returned. */
interface TilePlayer {
    var listener: TilePlayerListener?

    /** The player a view draws; null when there is none to attach. */
    val player: Player?

    /** Opens [stream] on this player, which has opened nothing before. */
    fun open(stream: ResolvedStream, mediaId: String, asHls: Boolean)

    /** Plays the local file at [url] from [startMs]; this player has opened nothing before. */
    fun openRecording(url: String, startMs: Long)

    /** Gives this player the sound ([on]) or takes it away, including its audio focus; a new player has none. */
    fun setSound(on: Boolean)

    /** Switches the audio track off for good, whatever [setSound] says. */
    fun disableAudio()

    /**
     * Limits the video this player selects to [width] x [height] and sizes its viewport to match, so an adaptive
     * stream picks a variant that fits a cell. Takes effect on the next track selection; may be called before
     * the player opens anything.
     */
    fun setMaxVideo(width: Int, height: Int)

    /** Pauses or resumes a recording's playback. */
    fun setPaused(paused: Boolean)

    /** Where playback is, in milliseconds. */
    fun positionMs(): Long

    /** Whether the stream has a video track. */
    fun hasVideoTrack(): Boolean

    /** Whether the stream has a video track that this player's renderers can show. */
    fun hasSupportedVideoTrack(): Boolean

    /** The MIME type of the stream's video track, when known. */
    fun videoMimeType(): String?

    /** Whether the player is meant to be playing (not paused, by anyone). */
    fun wantsToPlay(): Boolean

    /** Whether the player is in the ready state and meant to be playing: the state in which a frame is due. */
    fun isRenderingReady(): Boolean

    /**
     * Closes the connection and frees the decoder, returning only once the player's own thread has let go of both;
     * the player is not used again.
     */
    fun release()
}

fun interface TilePlayerFactory {
    fun create(): TilePlayer
}

/** What a picture reports to the grid that owns it. */
interface TileHooks {
    /** The picture's status or name changed. */
    fun changed(tile: Picture)

    /** The picture let go of its provider connection and its decoder (its claimed slot is free). */
    fun freed(tile: Picture)

    /** The provider refused a connection the count allowed; the tile has already let go. */
    suspend fun providerRefused(tile: Tile)

    /**
     * A decoder failed on [tile], which still holds its player. Learns what the failure shows about the device and
     * returns the message for the tile; [noDecoder] when no decoder was available for the format at all.
     */
    @StringRes
    fun decoderFailed(tile: Picture, noDecoder: Boolean): Int

    /** No decoder can show [tile]'s format ([mime] when known); returns the message for the tile. */
    @StringRes
    fun formatUnsupported(tile: Picture, mime: String?): Int

    /** [tile] drew its first frame. */
    fun firstFrame(tile: Picture)

    /** The largest video, width and height, a picture asks for in the grid as it is now; null for no limit. */
    fun maxVideo(): Pair<Int, Int>? = null

    /** Whether a picture other than [tile] has drawn a frame. */
    fun anotherRendered(tile: Picture): Boolean

    /**
     * Whether the recording picture [tile] may play [info]. When not, the grid has dropped it and the picture
     * does nothing more.
     */
    suspend fun recordingAllowed(tile: Picture, info: RecordingInfo): Boolean = true
}

/**
 * One live picture: opens a channel through the resolver on a player of its own, and handles what goes wrong
 * with it: a provider that is busy, a link that expired, a stream that is not the shape it looked like, a
 * connection that failed as it started, and one that never delivers a byte. It keeps the slot it was given
 * for its whole life: every reconnect closes its own connection before opening the next, so a tile never
 * holds two. Results of work that was superseded, or that ended after the tile was released, are dropped.
 *
 * Messages are fixed texts; nothing here puts an address, a name or an exception message in a status.
 * Used on the main thread; [release] is idempotent and final.
 */
class Tile(
    id: Int,
    override val source: TileSource.Live,
    scope: CoroutineScope,
    private val resolver: StreamResolver,
    private val playerFactory: TilePlayerFactory,
    private val evictIdle: suspend () -> Unit,
    clockMs: () -> Long,
    hooks: TileHooks,
) : PlayerPicture(id, scope, clockMs, hooks) {

    /** Whether this tile holds, or is about to hold, a decoder. */
    override val holdsDecoder: Boolean get() = !released && (status == TileStatus.Connecting || status == TileStatus.Playing)

    /** The channel being opened; null until [begin]. */
    var channel: ChannelEntity? = null
        private set

    private var stream: ResolvedStream? = null
    private var asHls = false
    private var canRemint = false

    private var openJob: Job? = null
    private var stallJob: Job? = null
    private var keepAliveJob: Job? = null
    private var settleJob: Job? = null
    private var freezeJob: Job? = null

    private var busyRetries = 0
    private var reminted = false
    private var startRetries = 0
    private var freezes = 0
    private var hlsFallbackTried = false
    private var firstReadyAtMs: Long? = null
    private var healthyJob: Job? = null

    /** Whether the grid was told this tile let go of its slot; it is told once. */
    private var slotFreed = false

    /**
     * Ends this tile as [shown], a status that holds nothing, with [shownName] in the strip (null for a locked
     * channel). No player is made for it.
     */
    fun refuse(shown: TileStatus, shownName: UiText?) {
        if (released) return
        name = shownName
        freeSlot()
        setStatus(shown)
        settled.complete(Unit)
        hooks.changed(this)
    }

    /**
     * Ends this tile as [shown] after it was playing or opening: its player, connection and slot are let go of
     * before this returns, and the name stays for the strip. Nothing opens again.
     */
    fun close(shown: TileStatus) {
        if (released) return
        closed = true
        releaseResources()
        setStatus(shown)
        settled.complete(Unit)
    }

    /** Set once [close] ended this tile: it never claims or opens again, even if it was still waiting to. */
    @Volatile var closed = false
        private set

    /** Starts opening [channel]. Called once, after the slot was claimed. */
    fun begin(channel: ChannelEntity) {
        if (released || closed || this.channel != null) return
        this.channel = channel
        name = UiText.Raw(channel.displayName)
        settleJob = scope.launch {
            delay(SETTLE_AFTER_MS)
            settled.complete(Unit)
        }
        reopen(waitMs = 0, resolve = true, keepHls = false)
    }

    /** Lets go of everything and never opens again. */
    override fun release() {
        if (released) return
        released = true
        releaseResources()
        settled.complete(Unit)
    }

    override fun toString(): String = "Tile(id=$id, status=${status.kind()})"

    // The open sequence

    /**
     * Releases this tile's player (and so its connection), waits [waitMs], clears the tile client's idle connections, resolves again when
     * [resolve] (or when nothing is resolved yet) and opens. The status stays Connecting throughout.
     */
    private fun reopen(waitMs: Long, resolve: Boolean, keepHls: Boolean) {
        val toOpen = channel ?: return
        val mine = ++generation
        openJob?.cancel()
        stallJob?.cancel()
        healthyJob?.cancel()
        freezeJob?.cancel()
        freezeJob = null
        opened = false
        hasRenderedFirstFrame = false
        // The old player is released, not stopped: release returns once its thread has closed the connection,
        // so the next open starts on a player of its own with nothing of the last one still held.
        dropPlayer()
        setStatus(TileStatus.Connecting)
        openJob = scope.launch {
            try {
                openAfter(waitMs, resolve, keepHls, toOpen, mine)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (mine == generation) fail(R.string.multiview_error_cant_open)
            }
        }
    }

    private suspend fun openAfter(waitMs: Long, resolve: Boolean, keepHls: Boolean, toOpen: ChannelEntity, mine: Int) {
        if (waitMs > 0) delay(waitMs)
        if (mine != generation) return
        evictIdle()
        if (mine != generation) return
        if (resolve || stream == null) {
            val fresh = try {
                resolver.resolve(toOpen)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (mine == generation) fail(resolveFailureReason(e))
                return
            }
            val remintable = try {
                resolver.canRemint(toOpen)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            // A tile released, or reopened, while the resolver worked takes nothing from what it returns.
            if (mine != generation) return
            stream = fresh
            canRemint = remintable
            asHls = keepHls || isHlsUrl(fresh.url.toUri())
        }
        startKeepAlive(toOpen)
        open(toOpen, mine)
    }

    private fun open(channel: ChannelEntity, mine: Int) {
        val ready = stream ?: return
        val p = playerFactory.create()
        attach(p)
        p.open(ready, channel.id.toString(), asHls)
        stallJob = scope.launch {
            delay(STALL_AFTER_MS)
            if (mine != generation || firstReadyAtMs != null) return@launch
            try {
                if (startRetries < START_RETRY_DELAYS_MS.size) {
                    reopen(START_RETRY_DELAYS_MS[startRetries++], resolve = true, keepHls = asHls)
                } else {
                    // Nothing came and nothing is left to try: a picture that only holds a slot is let go.
                    fail(R.string.multiview_picture_not_started)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                fail(R.string.multiview_error_cant_open)
            }
        }
    }

    private fun startKeepAlive(channel: ChannelEntity) {
        if (keepAliveJob != null) return
        keepAliveJob = scope.launch {
            try {
                resolver.keepAlive(channel)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // A failed keep-alive never stops the stream; the stream fails on its own if it must.
            }
        }
    }

    // What the player reports

    override fun onReady() {
        if (!opened || (status != TileStatus.Connecting && status != TileStatus.Playing)) return
        stallJob?.cancel()
        if (firstReadyAtMs == null) firstReadyAtMs = clockMs()
        noteReady()
        setStatus(TileStatus.Playing)
        settled.complete(Unit)
        val mine = generation
        startFreezeWatch(mine)
        healthyJob?.cancel()
        healthyJob = scope.launch {
            delay(HEALTHY_AFTER_MS)
            if (mine != generation) return@launch
            // A stream that ran this long has earned a fresh set of tries.
            busyRetries = 0
            reminted = false
            startRetries = 0
            freezes = 0
            hlsFallbackTried = false
            firstReadyAtMs = null
        }
    }

    override fun onRenderedFirstFrame() {
        if (!opened) return
        hasRenderedFirstFrame = true
        hooks.firstFrame(this)
    }

    override fun onError(error: PlaybackException) {
        if (!opened) return
        // The player is still inside its own callback: what follows may release it, so it waits a turn.
        later(generation) { handleError(error) }
    }

    override fun onUnexpected() {
        fail(R.string.multiview_error_cant_open)
    }

    override fun silentFailure() {
        fail(silentReason())
    }

    private fun handleError(error: PlaybackException) {
        val failure = classifyTileFailure(error)
        val code = error.httpCode()
        when {
            failure is TileFailure.ProviderRefused -> onBusy(failure.code)
            code in REMINT_CODES && canRemint && !reminted -> {
                reminted = true
                reopen(waitMs = 0, resolve = true, keepHls = asHls)
            }
            !asHls && !hlsFallbackTried && error.hasCause<UnrecognizedInputFormatException>() -> {
                // Extension-less HLS that progressive extractors can't recognise: the same address, once, as HLS.
                hlsFallbackTried = true
                asHls = true
                reopen(waitMs = 0, resolve = false, keepHls = true)
            }
            failure == TileFailure.DecoderFailure -> fail(hooks.decoderFailed(this, hasNoDecoder(error)))
            failure == TileFailure.FormatUnsupported -> fail(hooks.formatUnsupported(this, rendererMimeType(error)))
            failure == TileFailure.AudioFailure && !audioFailed -> {
                // The picture is worth more than its sound: it opens again on a fresh player with the audio track off.
                audioFailed = true
                reopen(waitMs = 0, resolve = false, keepHls = asHls)
            }
            canRetryStart(error) -> reopen(START_RETRY_DELAYS_MS[startRetries++], resolve = true, keepHls = asHls)
            else -> fail(tileReason(errorReason(error)))
        }
    }

    // A picture that played and then stopped moving

    /**
     * Watches a picture that has been ready: with no progress for [FREEZE_AFTER_MS] and no error, it is
     * reconnected once; a second freeze before a healthy minute has passed ends it.
     */
    private fun startFreezeWatch(mine: Int) {
        if (freezeJob != null) return
        freezeJob = scope.launch {
            var lastPosition = player0?.positionMs() ?: return@launch
            var lastProgressAt = clockMs()
            while (true) {
                delay(FREEZE_POLL_MS)
                if (mine != generation) return@launch
                val p = player0 ?: return@launch
                val position = p.positionMs()
                val now = clockMs()
                if (!p.wantsToPlay()) {
                    // Paused by the system (audio focus lost, say): not a freeze, and the clock starts again on resume.
                    lastPosition = position
                    lastProgressAt = now
                } else if (position != lastPosition) {
                    lastPosition = position
                    lastProgressAt = now
                } else if (now - lastProgressAt >= FREEZE_AFTER_MS) {
                    onFrozen()
                    return@launch
                }
            }
        }
    }

    private fun onFrozen() {
        try {
            if (freezes == 0) {
                freezes++
                // The deadline for a first connect applies again to the new connection.
                firstReadyAtMs = null
                reopen(waitMs = 0, resolve = true, keepHls = asHls)
            } else {
                fail(R.string.multiview_picture_not_started)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            fail(R.string.multiview_error_cant_open)
        }
    }

    /** A refusal in the busy family: wait and open the same address again, then re-mint once, then give up. */
    private fun onBusy(code: Int) {
        if (busyRetries < TileHttp.BUSY_RETRY_MS.size) {
            reopen(TileHttp.BUSY_RETRY_MS[busyRetries++], resolve = false, keepHls = asHls)
        } else if (code in REMINT_CODES && canRemint && !reminted) {
            reminted = true
            reopen(waitMs = 0, resolve = true, keepHls = asHls)
        } else {
            providerRefused()
        }
    }

    /** Whether a failure of an open that has not played for [START_GRACE_MS] is one a new connection may fix. */
    private fun canRetryStart(error: PlaybackException): Boolean {
        if (startRetries >= START_RETRY_DELAYS_MS.size) return false
        val readyAt = firstReadyAtMs
        if (readyAt != null && clockMs() - readyAt >= START_GRACE_MS) return false
        return mayHealOnReconnect(error)
    }

    // Ending

    private fun providerRefused() {
        releaseResources()
        setStatus(TileStatus.Message(UiText.Res(R.string.multiview_provider_refused)))
        settled.complete(Unit)
        scope.launch {
            try {
                hooks.providerRefused(this@Tile)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Not learning a limit only costs one more refused try later.
            }
        }
    }

    private fun fail(@StringRes reason: Int) {
        releaseResources()
        setStatus(TileStatus.Message(UiText.Res(reason)))
        settled.complete(Unit)
    }

    /** Drops every job and lets go of the player, the connection and the claimed slot. */
    private fun releaseResources() {
        generation++
        opened = false
        openJob?.cancel()
        stallJob?.cancel()
        keepAliveJob?.cancel()
        settleJob?.cancel()
        healthyJob?.cancel()
        freezeJob?.cancel()
        openJob = null
        stallJob = null
        keepAliveJob = null
        settleJob = null
        healthyJob = null
        freezeJob = null
        dropPlayer()
        freeSlot()
    }

    private fun freeSlot() {
        if (slotFreed) return
        slotFreed = true
        hooks.freed(this)
    }

    companion object {
        /** How long after a tile began to open the next one may start, whatever this one is doing. */
        const val SETTLE_AFTER_MS = 8_000L

        /**
         * How long an open may go without ever becoming ready before it is reconnected, and, with no tries left,
         * given up. It applies only before the first ready: a picture that played and then buffers is never
         * reconnected for it.
         */
        const val STALL_AFTER_MS = 15_000L

        /** How long a picture plays before its retries are given back. */
        const val HEALTHY_AFTER_MS = 60_000L

        /** How long a picture that was ready may show no progress and no error before it is reconnected. */
        const val FREEZE_AFTER_MS = 15_000L

        /** How often a ready picture's progress is looked at. */
        const val FREEZE_POLL_MS = 1_000L

        /** How long after it first played a stream's failure still counts as a failed start. */
        const val START_GRACE_MS = 5_000L

        /** Waits before each reopen of an open that failed as it started. */
        val START_RETRY_DELAYS_MS: List<Long> = listOf(1_000L, 2_500L)

        private val REMINT_CODES = setOf(403, 404, 410)

        private val HEALABLE_ERROR_CODES = setOf(
            PlaybackException.ERROR_CODE_UNSPECIFIED,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
        )

        /**
         * Failures a fresh connection may fix: an empty, cut-off or garbled body, a dropped or timed-out connection,
         * or a server error. Refusals with their own message and decoder failures are left as they are.
         */
        private fun mayHealOnReconnect(error: PlaybackException): Boolean {
            val code = error.httpCode()
            if (code != null) return code in 500..599 && code != 509
            if (error is ExoPlaybackException && error.type == ExoPlaybackException.TYPE_RENDERER) return false
            return error.errorCode in HEALABLE_ERROR_CODES
        }

        private fun resolveFailureReason(e: Exception): Int = when {
            e is StalkerLinkException && e.code == "limit" -> R.string.multiview_error_portal_limit
            e is StalkerAuthException -> R.string.multiview_error_portal_login
            else -> R.string.multiview_error_cant_open
        }

        /** The sentence for a tile that goes with the playback error [reason], which is a fragment for a channel line. */
        @StringRes
        private fun tileReason(@StringRes reason: Int): Int = when (reason) {
            R.string.player_error_denied -> R.string.multiview_error_denied
            R.string.player_error_not_found -> R.string.multiview_error_not_found
            R.string.player_error_limit -> R.string.multiview_provider_refused
            R.string.player_error_unreachable -> R.string.multiview_error_unreachable
            else -> R.string.player_error_cast
        }
    }
}
