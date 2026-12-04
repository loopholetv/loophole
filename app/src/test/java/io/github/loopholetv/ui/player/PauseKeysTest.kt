package io.github.loopholetv.ui.player

import android.view.KeyEvent
import androidx.media3.common.Player
import io.github.loopholetv.R
import io.github.loopholetv.data.db.ChannelEntity
import io.github.loopholetv.data.settings.RemoteSettings
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.pause.SessionFixture
import io.github.loopholetv.player.Playback
import io.github.loopholetv.player.PlaybackState
import io.github.loopholetv.player.StreamTags
import io.github.loopholetv.player.catchup.COMMIT_DELAY_MS
import io.github.loopholetv.player.catchup.PlayMode
import io.github.loopholetv.ui.guide.GuideFormat
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PauseKeysTest {
    private val minute = 60_000L
    private val scheduler = TestCoroutineScheduler()
    private val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(scheduler))
    private val fixture = SessionFixture().also { it.fill(30) }
    private var elapsed = 0L

    private class Messages : CatchupHost {
        val shown = mutableListOf<UiText>()
        var barRequests = 0
        var gone = 0
        override fun showOverlayOnBar() { barRequests++ }
        override fun onBarGone() { gone++ }
        override fun showMessage(text: UiText) { shown += text }
        override fun onUserInput() {}
        override fun openLive(channel: ChannelEntity) {}
    }

    private class BufferedPlayback(session: io.github.loopholetv.pause.PauseSession) : Playback {
        override val player: Player get() = error("not used")
        override val state: StateFlow<PlaybackState> = MutableStateFlow(PlaybackState.Playing(1, StreamTags.NONE))
        private val _mode = MutableStateFlow<PlayMode>(PlayMode.Buffered(session))
        override val mode: StateFlow<PlayMode> = _mode
        private val _paused = MutableStateFlow(false)
        override val paused: StateFlow<Boolean> = _paused
        var behind = 0L
        val seeks = mutableListOf<Long>()
        override fun play(channel: ChannelEntity) {}
        override fun stop() {}
        override fun pause() { _paused.value = true }
        override fun resume() { _paused.value = false }
        override fun behindLiveMs() = behind
        override fun seekBuffered(msBehindLive: Long) {
            seeks += msBehindLive
            behind = msBehindLive
        }
        fun live() { _mode.value = PlayMode.Live }
    }

    private val playback = BufferedPlayback(fixture.session)
    private val host = Messages()
    private val catchup = PlayerCatchup(
        playback, { _, _ -> null }, { Instant.EPOCH }, { elapsed }, GuideFormat(true, ZoneId.of("UTC")), scope, host,
    )

    private val plain = ChannelEntity(
        id = 1, playlistId = 1, key = "k1", number = 1, name = "Channel 1", streamUrl = "http://x/1", logo = null,
        groupTitle = "G", groupOrder = 0, sortOrder = 0, tvgId = null, tvgName = null, userAgent = null, referrer = null,
        catchupType = null, catchupDays = null, catchupSource = null, epgChannelId = null,
    )
    private val left = KeyEvent.KEYCODE_DPAD_LEFT
    private val right = KeyEvent.KEYCODE_DPAD_RIGHT

    @After fun tearDown() {
        scope.cancel()
        fixture.close()
    }

    private fun state(buffered: Boolean = true, active: Boolean = true) = PlayerKeyState(
        overlayVisible = false, bannerVisible = false, numberEntry = false, error = false,
        hasCatchup = false, catchupActive = active, archiveFailed = false, buffered = buffered,
    )

    private fun route(s: PlayerKeyState, code: Int, remote: RemoteSettings = RemoteSettings()) = routePlayerKey(s, code, remote)

    private fun commit() {
        elapsed += COMMIT_DELAY_MS + 1
        scheduler.advanceTimeBy(COMMIT_DELAY_MS + 1)
    }

    @Test fun leftRightFollowSeekSettings() {
        val on = RemoteSettings(leftRightSeek = true, leftRewindsLive = true)
        val off = RemoteSettings(leftRightSeek = false, leftRewindsLive = false)
        // Behind live: the keys seek when the setting says so.
        assertEquals(PlayerKeyRoute.Seek(-1), route(state(), left, on))
        assertEquals(PlayerKeyRoute.Seek(1), route(state(), right, on))
        assertEquals(PlayerKeyRoute.Pass, route(state(), left, off))
        // At the live edge Left starts the rewind only when it is allowed to.
        assertEquals(PlayerKeyRoute.RewindLive, route(state(active = false), left, on))
        assertEquals(PlayerKeyRoute.Pass, route(state(active = false), left, off))
        // A seek key press steps like the catch-up bar: 10 s back, 30 s forward, from where the bar is.
        playback.behind = 100_000
        catchup.perform(PlayerKeyRoute.Seek(-1), plain, left, 0)
        catchup.onKeyUp(left)
        commit()
        catchup.perform(PlayerKeyRoute.Seek(1), plain, right, 0)
        catchup.onKeyUp(right)
        commit()
        assertEquals(listOf(110_000L, 80_000L), playback.seeks)
    }

    @Test fun rwFfFollowSeekSettings() {
        val rw = KeyEvent.KEYCODE_MEDIA_REWIND
        val ff = KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
        val on = RemoteSettings(mediaKeysSeek = true, rwRewindsLive = true)
        val off = RemoteSettings(mediaKeysSeek = false, rwRewindsLive = false)
        assertEquals(PlayerKeyRoute.Seek(-1), route(state(), rw, on))
        assertEquals(PlayerKeyRoute.Seek(1), route(state(), ff, on))
        assertEquals(PlayerKeyRoute.Pass, route(state(), rw, off))
        assertEquals(PlayerKeyRoute.Pass, route(state(), ff, off))
        // From live, Rewind starts the rewind on a buffered channel, and says nothing about catch-up.
        assertEquals(PlayerKeyRoute.RewindLive, route(state(active = false), rw, on))
        assertEquals(PlayerKeyRoute.Pass, route(state(active = false), rw, off))
        // Without a buffer or catch-up it is still the old message.
        assertEquals(PlayerKeyRoute.NoCatchup, route(state(buffered = false, active = false), rw, on))
        // From live, one press goes back 10 s, once, however long the key is held.
        assertTrue(catchup.perform(PlayerKeyRoute.RewindLive, plain, rw, 0))
        assertTrue(catchup.perform(PlayerKeyRoute.RewindLive, plain, rw, 1))
        assertEquals(listOf(10_000L), playback.seeks)
    }

    @Test fun pauseKeyOpensTheBar() {
        assertFalse(catchup.active)
        assertTrue(catchup.perform(PlayerKeyRoute.TogglePause, plain, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 0))
        assertTrue(playback.paused.value)
        assertTrue(catchup.active)
        assertTrue(catchup.barVisible.value)
        val bar = catchup.bar.value!!
        assertTrue(bar.paused)
        assertTrue(bar.buffered)
        // The bar stays up while paused, however long no key comes.
        scheduler.advanceTimeBy(OVERLAY_TIMEOUT_MS * 3)
        assertTrue(catchup.barVisible.value)
        // Pressing it again plays, and live with nothing behind it needs no bar.
        catchup.perform(PlayerKeyRoute.TogglePause, plain, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 0)
        assertFalse(playback.paused.value)
        assertFalse(catchup.active)
    }

    @Test fun okOnLiveReturnsToLive() {
        playback.behind = 5 * minute
        catchup.perform(PlayerKeyRoute.TogglePause, plain, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 0)
        assertTrue(catchup.active)
        catchup.transport(plain, TransportButton.LIVE)
        assertEquals(listOf(0L), playback.seeks)
        assertFalse(playback.paused.value)
        assertFalse(catchup.active)
        assertNull(catchup.bar.value)
        assertFalse(catchup.barVisible.value)
        assertEquals(1, host.gone)
    }

    @Test fun theBarGoesWhenTheBufferStops() {
        catchup.perform(PlayerKeyRoute.TogglePause, plain, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 0)
        assertTrue(catchup.active)
        playback.live()
        assertFalse(catchup.active)
        assertNull(catchup.bar.value)
        // The pause key is the plain live one again: nothing to pause.
        catchup.perform(PlayerKeyRoute.TogglePause, plain, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 0)
        assertFalse(catchup.active)
    }

    @Test fun backClosesTheBarNotThePlayer() {
        playback.behind = 5 * minute
        catchup.perform(PlayerKeyRoute.TogglePause, plain, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 0)
        assertTrue(catchup.barVisible.value)
        catchup.hideBar()
        assertFalse(catchup.barVisible.value)
        // Still paused and still buffered: only the bar went away.
        assertTrue(playback.paused.value)
        assertTrue(catchup.active)
        assertTrue(playback.mode.value is PlayMode.Buffered)
    }

    @Test fun catchupChannelsKeepTheirOwnKeys() {
        val withCatchup = plain.copy(catchupType = "append", catchupSource = "?start={Y}{m}{d}{H}{M}")
        // A catch-up channel is never buffered, so its keys route as they always did.
        val s = state(buffered = false, active = false).copy(hasCatchup = true)
        assertEquals(PlayerKeyRoute.RewindLive, route(s, left, RemoteSettings(leftRewindsLive = true)))
        assertEquals(PlayerKeyRoute.RewindLive, route(s, KeyEvent.KEYCODE_MEDIA_REWIND, RemoteSettings(rwRewindsLive = true)))
        // And nothing here touches the buffer when the player is not playing one.
        playback.live()
        catchup.perform(PlayerKeyRoute.TogglePause, withCatchup, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 0)
        catchup.perform(PlayerKeyRoute.Seek(-1), withCatchup, left, 0)
        assertFalse(playback.paused.value)
        assertEquals(emptyList<Long>(), playback.seeks)
        catchup.perform(PlayerKeyRoute.NoCatchup, plain, KeyEvent.KEYCODE_MEDIA_REWIND, 0)
        assertEquals(listOf(NO_CATCHUP), host.shown)
        assertEquals(UiText.Res(R.string.player_no_catchup), NO_CATCHUP)
    }
}
