package io.github.loopholetv.ui.player

import io.github.loopholetv.player.Playback
import io.github.loopholetv.player.catchup.COMMIT_DELAY_MS
import io.github.loopholetv.player.catchup.PlayMode
import io.github.loopholetv.player.catchup.SeekBatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** One press of Rewind from live goes this far back. */
private const val REWIND_FROM_LIVE_MS = 10_000L

/**
 * [PlayerCatchup]'s side for a channel kept for pausing: the same bar, buttons and seek steps as a
 * replayed programme, over [Playback.seekBuffered]. [ui] is null at the live edge while playing, and
 * otherwise (paused, behind live, a seek being keyed in) the bar's content. Main thread only.
 */
internal class BufferedBar(
    private val playback: Playback,
    elapsedMs: () -> Long,
    private val scope: CoroutineScope,
) {
    private val _ui = MutableStateFlow<CatchupBarUi?>(null)
    val ui: StateFlow<CatchupBarUi?> = _ui.asStateFlow()

    private val batcher = SeekBatcher(elapsedMs)

    /** Where the held keys started from (ms behind live), while a batch is being keyed in. */
    private var seekBase: Long? = null
    private var commitJob: Job? = null

    /** The player holds a channel kept for pausing. */
    val available: Boolean get() = playback.mode.value is PlayMode.Buffered

    val active: Boolean get() = _ui.value != null

    /** The bar was dropped on purpose by [clear] (not because playback went back to live); reset when it shows again. */
    var purposelyCleared = false
        private set

    val paused: Boolean get() = _ui.value?.paused == true

    private fun session() = (playback.mode.value as? PlayMode.Buffered)?.session

    private fun bufferedMs() = session()?.state?.value?.bufferedMs ?: 0L

    /** Adds one seek key press; the seek itself happens after [seekKeyUp]. */
    fun seekKey(direction: Int, repeatCount: Int) {
        if (!available) return
        commitJob?.cancel()
        val base = seekBase ?: playback.behindLiveMs().also { seekBase = it }
        val offset = batcher.press(direction, repeatCount)
        refresh(pendingBehindMs = (base - offset).coerceIn(0L, bufferedMs()))
    }

    /** The seek key was released: commits the summed seek once no key follows within [COMMIT_DELAY_MS]. */
    fun seekKeyUp() {
        if (batcher.pending == null) return
        batcher.release()
        commitJob?.cancel()
        commitJob = scope.launch {
            delay(COMMIT_DELAY_MS)
            val offset = batcher.due() ?: return@launch
            val base = seekBase ?: return@launch
            seekBase = null
            playback.seekBuffered((base - offset).coerceIn(0L, bufferedMs()))
            refresh()
        }
    }

    /** One step back from the live edge, however long the key is held. */
    fun rewindFromLive() {
        if (!available) return
        playback.seekBuffered(playback.behindLiveMs() + REWIND_FROM_LIVE_MS)
        refresh()
    }

    /** Pauses the picture, or plays it again; the buffer keeps filling either way. */
    fun togglePause() {
        if (!available) return
        if (playback.paused.value) playback.resume() else playback.pause()
        refresh()
    }

    /** Back to the live edge, playing. */
    fun goLive() {
        cancelSeek()
        if (available) {
            playback.seekBuffered(0L)
            playback.resume()
        }
        _ui.value = null
    }

    /** Follows the player; called every second while the bar shows, and after each change made here. */
    fun refresh(pendingBehindMs: Long? = null) {
        val session = session()
        if (session == null) {
            _ui.value = null
            return
        }
        val bar = pauseBarUi(session.state.value.bufferedMs, playback.behindLiveMs())
        val paused = playback.paused.value
        // At the live edge with nothing paused or being keyed in there is no bar to show.
        _ui.value = if (paused || bar.liveEnabled || pendingBehindMs != null || batcher.pending != null) {
            purposelyCleared = false
            bar.toCatchupBar(paused, pendingBehindMs ?: pendingTarget())
        } else {
            null
        }
    }

    private fun pendingTarget(): Long? {
        val base = seekBase ?: return null
        val offset = batcher.pending ?: return null
        return (base - offset).coerceIn(0L, bufferedMs())
    }

    /** Drops a seek still being keyed in, without touching playback. */
    fun cancelSeek() {
        batcher.cancel()
        commitJob?.cancel()
        seekBase = null
    }

    /** Forgets the bar (a channel change, or leaving the player) without touching playback. */
    fun clear(purposely: Boolean = false) {
        cancelSeek()
        if (_ui.value != null) purposelyCleared = purposely
        _ui.value = null
    }
}
