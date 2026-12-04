package io.github.loopholetv.player

import android.content.Context
import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.test.utils.FakeMediaSource
import androidx.media3.test.utils.FakeTimeline
import androidx.media3.test.utils.TestExoPlayerBuilder
import androidx.test.core.app.ApplicationProvider
import io.github.loopholetv.R
import io.github.loopholetv.cast.relay.TsRelay
import io.github.loopholetv.data.db.ChannelEntity
import io.github.loopholetv.data.settings.PlaybackSettings
import io.github.loopholetv.data.vod.VodPlayable
import io.github.loopholetv.data.vod.VodKind
import io.github.loopholetv.data.vod.VodRef
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.pause.HubOpen
import io.github.loopholetv.pause.NotBufferedReason
import io.github.loopholetv.pause.PauseHub
import io.github.loopholetv.pause.PauseSession
import io.github.loopholetv.pause.SessionFixture
import io.github.loopholetv.player.catchup.ArchiveRequest
import io.github.loopholetv.player.catchup.PlayMode
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.LooperMode

/** The real player with a seam: records every address loaded and an ordered log of stops and prepares. */
internal class PausePlayer(private val real: ExoPlayer, val events: MutableList<String>) : ExoPlayer by real {
    val loaded = mutableListOf<String>()
    val listeners = mutableListOf<Player.Listener>()
    var fakeState: Int? = null
    var fakePosition: Long? = null
    var fakeError: ExoPlaybackException? = null
    var prepares = 0

    private fun note(source: MediaSource) {
        loaded += source.mediaItem.localConfiguration!!.uri.toString()
    }

    override fun setMediaSource(mediaSource: MediaSource) {
        note(mediaSource)
        real.setMediaSource(FakeMediaSource(FakeTimeline()))
    }

    override fun setMediaSource(mediaSource: MediaSource, startPositionMs: Long) {
        note(mediaSource)
        real.setMediaSource(FakeMediaSource(FakeTimeline()), startPositionMs)
    }

    override fun prepare() {
        prepares++
        events += "prepare"
        fakeState = null
        real.prepare()
    }

    override fun stop() {
        events += "stop"
        real.stop()
    }

    override fun getCurrentPosition(): Long = fakePosition ?: real.currentPosition
    override fun getPlaybackState(): Int = fakeState ?: real.playbackState
    override fun getPlayerError(): ExoPlaybackException? = fakeError ?: real.playerError

    override fun addListener(listener: Player.Listener) {
        listeners += listener
        real.addListener(listener)
    }
}

internal class PauseResolver(private val events: MutableList<String>) : StreamResolver {
    override suspend fun resolve(channel: ChannelEntity): ResolvedStream {
        events += "resolve"
        return ResolvedStream(channel.streamUrl, "UA-R", emptyMap())
    }

    override suspend fun resolveArchive(channel: ChannelEntity, request: ArchiveRequest, now: Instant): ResolvedStream {
        events += "resolve"
        return ResolvedStream(channel.streamUrl, "UA-R", emptyMap())
    }

    override suspend fun resolveVod(item: VodPlayable): ResolvedStream {
        events += "resolve"
        return ResolvedStream(item.streamUrl, "UA-R", emptyMap())
    }
}

/** Answers each open with the next prepared result (a playing session by default) and logs opens and releases. */
internal class FakeHub(private val events: MutableList<String>, private val sessionFor: () -> PauseSession) : PauseHub {
    val results = ArrayDeque<HubOpen>()
    var opens = 0
    var releases = 0
    var onOpen: () -> Unit = {}
    var releaseFailure: Exception? = null

    /** While set, a release has started but does not finish until it completes. */
    var releaseGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    var releasesDone = 0

    override suspend fun open(stream: ResolvedStream): HubOpen {
        events += "open"
        opens++
        onOpen()
        return results.removeFirstOrNull() ?: sessionFor().let { HubOpen.Playing(it.liveUrl(), it) }
    }

    override suspend fun release() {
        events += "release"
        releases++
        releaseGate?.await()
        releasesDone++
        releaseFailure?.let { throw it }
    }
}

@RunWith(RobolectricTestRunner::class)
@LooperMode(LooperMode.Mode.PAUSED)
class PlaybackManagerPauseTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val events = mutableListOf<String>()
    private val seam = PausePlayer(TestExoPlayerBuilder(context).build(), events)
    private val fixtures = mutableListOf<SessionFixture>()
    private val jobs = mutableListOf<Job>()
    private val settings = MutableStateFlow(PlaybackSettings(pauseLive = true))
    private var nowMs = 1_000_000L
    private var casting = false
    private var factoryCalls = 0
    private var sweeps = 0
    private var sweepGate = kotlinx.coroutines.CompletableDeferred<Unit>().also { it.complete(Unit) }
    private var current = newFixture(minutes = 10)
    private val hub = FakeHub(events) { current.session }
    private val notices = mutableListOf<UiText>()
    private lateinit var manager: PlaybackManager

    private fun newFixture(minutes: Int = 0, windowMs: Long = 3_600_000L, chunkBytes: Int = 188 * 100): SessionFixture {
        val f = SessionFixture(windowMs, chunkBytes)
        fixtures += f
        if (minutes > 0) f.fill(minutes)
        return f
    }

    private fun start(pause: Boolean = true, fullScreen: Boolean = true) {
        settings.value = PlaybackSettings(pauseLive = pause)
        manager = PlaybackManager(
            context, OkHttpClient(), seam, clock = { nowMs }, resolver = PauseResolver(events),
            settings = settings, awaitSettings = { settings.value },
            retryDelay = { },
            evictIdleConnections = { },
            pauseHub = { factoryCalls++; hub },
            isCasting = { casting },
            sweepPauseBuffers = { events += "sweep-start"; sweepGate.await(); events += "sweep"; sweeps++ },
        )
        jobs += CoroutineScope(Dispatchers.Main).launch(start = CoroutineStart.UNDISPATCHED) {
            manager.notices.collect { notices += it }
        }
        if (fullScreen) {
            manager.setFullScreenSurface(true)
            manager.setLivePlayerShown(true)
        }
        idle()
    }

    @After fun tearDown() {
        jobs.forEach { it.cancel() }
        if (::manager.isInitialized) manager.release()
        fixtures.forEach { it.close() }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun channel(id: Long) = ChannelEntity(
        id = id, playlistId = 1, key = "k$id", number = id.toInt(), name = "Channel $id",
        streamUrl = "http://provider.example.test/live/$id.ts", logo = null, groupTitle = "G", groupOrder = 0, sortOrder = 0,
        tvgId = null, tvgName = null, userAgent = null, referrer = null,
        catchupType = null, catchupDays = null, catchupSource = null, epgChannelId = null,
    )

    private fun report(state: Int) {
        seam.fakeState = state
        seam.listeners.forEach { it.onPlaybackStateChanged(state) }
        idle()
    }

    private fun hubEvents() = events.filter { it == "open" || it == "release" }

    private val spaceNotice = UiText.Res(R.string.pause_not_enough_space)

    @Test fun offUsesTheOldPathExactly() {
        start(pause = false)
        manager.play(channel(1))
        report(Player.STATE_READY)
        manager.setFullScreenSurface(false)
        manager.setFullScreenSurface(true)
        manager.reopen()
        manager.stop()
        idle()
        assertEquals(0, factoryCalls)
        assertEquals(0, hub.opens + hub.releases)
        assertEquals(0, sweeps)
        assertEquals(listOf(channel(1).streamUrl, channel(1).streamUrl), seam.loaded)
        assertEquals(PlayMode.Live, manager.mode.value)
        assertEquals(emptyList<UiText>(), notices)
    }

    @Test fun catchupChannelNeverBuffers() {
        start()
        val withCatchup = channel(1).copy(catchupType = "append", catchupSource = "?start={Y}{m}{d}{H}{M}")
        manager.play(withCatchup)
        idle()
        assertEquals(0, factoryCalls)
        assertEquals(listOf(withCatchup.streamUrl), seam.loaded)
    }

    @Test fun previewNeverBuffers() {
        start(fullScreen = false)
        manager.play(channel(1))
        idle()
        assertEquals(0, factoryCalls)
        assertEquals(listOf(channel(1).streamUrl), seam.loaded)
    }

    @Test fun filmAndEpisodeNeverBuffer() {
        start()
        manager.playVod(VodPlayable(VodRef(VodKind.MOVIE, 1, "film"), "A Film", "http://provider.example.test/film.mp4", null, null), 0)
        idle()
        assertEquals(0, factoryCalls)
        assertTrue(manager.mode.value is PlayMode.Vod)
    }

    @Test fun castingNeverBuffers() {
        start()
        casting = true
        manager.play(channel(1))
        manager.playCast("http://192.0.2.20:8000/relay", hls = false)
        idle()
        assertEquals(0, factoryCalls)
        assertEquals(PlayMode.Cast, manager.mode.value)
    }

    @Test fun pauseAppliesOnlyToPlainLiveFullScreen() {
        val on = PlaybackSettings(pauseLive = true)
        val plain = channel(1)
        val catchup = plain.copy(catchupType = "append", catchupSource = "?start={Y}")
        assertTrue(pauseApplies(on, plain, fullScreen = true, casting = false, mode = PlayMode.Live))
        assertFalse(pauseApplies(PlaybackSettings(pauseLive = false), plain, true, false, PlayMode.Live))
        assertFalse(pauseApplies(on, catchup, true, false, PlayMode.Live))
        assertFalse(pauseApplies(on, plain, fullScreen = false, casting = false, mode = PlayMode.Live))
        assertFalse(pauseApplies(on, plain, true, casting = true, mode = PlayMode.Live))
        assertFalse(pauseApplies(on, plain, true, false, PlayMode.Cast))
        assertFalse(pauseApplies(on, plain, true, false, PlayMode.Vod(VodRef(VodKind.MOVIE, 1, "f"), null, false)))
    }

    @Test fun bufferedChannelPlaysFromTheHub() {
        start()
        manager.play(channel(1))
        idle()
        assertEquals(1, factoryCalls)
        assertEquals(listOf("open"), hubEvents())
        assertEquals(listOf(current.session.liveUrl()), seam.loaded)
        val mode = manager.mode.value as PlayMode.Buffered
        assertSame(current.session, mode.session)
    }

    @Test fun fullScreenAfterPreviewStartsABufferAndLeavingEndsIt() {
        start(fullScreen = false)
        manager.play(channel(1))
        idle()
        assertEquals(0, factoryCalls)
        manager.setFullScreenSurface(true)
        manager.setLivePlayerShown(true)
        idle()
        assertTrue(manager.mode.value is PlayMode.Buffered)
        assertEquals(listOf("open"), hubEvents())
        manager.setLivePlayerShown(false)
        idle()
        assertEquals(PlayMode.Live, manager.mode.value)
        assertEquals(listOf("open", "release"), hubEvents())
        assertEquals(channel(1).streamUrl, seam.loaded.last())
        // The provider is asked again only after the buffer let go.
        assertTrue(events.indexOf("release") < events.lastIndexOf("prepare"))
    }

    @Test fun pauseKeepsTheBufferFilling() {
        start()
        manager.play(channel(1))
        idle()
        manager.pause()
        nowMs += 120_000
        idle()
        assertTrue(manager.paused.value)
        assertEquals(listOf("open"), hubEvents())
        assertTrue(manager.mode.value is PlayMode.Buffered)
        assertEquals(1, seam.prepares)
    }

    @Test fun playAfterPauseIsNMinutesBehind() {
        start()
        manager.play(channel(1))
        idle()
        manager.pause()
        nowMs += 300_000
        manager.resume()
        assertEquals(300_000L, manager.behindLiveMs())
        // Playing on keeps the distance: position and time move together.
        nowMs += 60_000
        seam.fakePosition = 60_000
        assertEquals(300_000L, manager.behindLiveMs())
    }

    @Test fun seekBackReopensAtTheByte() {
        start()
        manager.play(channel(1))
        idle()
        manager.seekBuffered(120_000)
        idle()
        assertEquals(current.session.seekToMsBehindLive(120_000), seam.loaded.last())
        assertTrue(seam.loaded.last().contains("?from="))
        assertEquals(2, seam.prepares)
        assertEquals(120_000L, manager.behindLiveMs())
        // The same provider read throughout: nothing was opened or released for the seek.
        assertEquals(listOf("open"), hubEvents())
    }

    @Test fun seekToLiveReturnsToTheLiveEdge() {
        start()
        manager.play(channel(1))
        idle()
        manager.seekBuffered(120_000)
        manager.seekBuffered(0)
        idle()
        assertEquals(current.session.liveUrl(), seam.loaded.last())
        assertEquals(0L, manager.behindLiveMs())
    }

    @Test fun pausedLongerThanTheWindowResumesFromOldestWithMessage() {
        current = newFixture(windowMs = 1_000, chunkBytes = 188 * 10)
        current.append(30)
        start()
        manager.play(channel(1))
        idle()
        manager.pause()
        current.clock.set(5_000)
        current.append(10)
        // The read the paused player held was given up; asking for it again names the oldest byte kept.
        current.session.openReader(0)
        current.session.refresh()
        val oldest = current.session.state.value.limitReachedAt!!
        idle()
        assertEquals(current.session.urlAtByte(oldest), seam.loaded.last())
        assertEquals(listOf(UiText.Res(R.string.pause_limit_reached)), notices)
        assertNull(current.session.state.value.limitReachedAt)
        assertFalse(manager.paused.value)
    }

    @Test fun channelChangeReleasesBeforeOpening() {
        start()
        manager.play(channel(1))
        idle()
        val second = newFixture(minutes = 0)
        hub.results += HubOpen.Playing(second.session.liveUrl(), second.session)
        manager.play(channel(2))
        idle()
        assertEquals(listOf("open", "release", "open"), hubEvents())
        assertSame(second.session, (manager.mode.value as PlayMode.Buffered).session)
    }

    @Test fun leavingThePlayerDeletesTheBuffer() {
        start()
        manager.play(channel(1))
        idle()
        manager.setLivePlayerShown(false)
        idle()
        assertEquals(listOf("open", "release"), hubEvents())
        assertEquals(PlayMode.Live, manager.mode.value)
    }

    @Test fun leavingWhileTheHubOpensLeavesNoBufferedPreview() {
        start()
        hub.onOpen = { manager.setLivePlayerShown(false) }
        manager.play(channel(1))
        idle()
        assertEquals(listOf("open", "release"), hubEvents())
        assertEquals(PlayMode.Live, manager.mode.value)
        assertEquals(listOf(channel(1).streamUrl), seam.loaded)
        assertTrue(events.indexOf("release") < events.indexOf("prepare"))
    }

    @Test fun surfaceChangeKeepsTheSessionPausedAtTheSamePlace() {
        start()
        manager.play(channel(1))
        idle()
        manager.seekBuffered(120_000)
        manager.pause()
        nowMs += 30_000
        // Picture-in-picture: the surface goes, and comes back.
        manager.setFullScreenSurface(false)
        idle()
        assertTrue(manager.paused.value)
        assertTrue(manager.mode.value is PlayMode.Buffered)
        assertEquals(listOf("open"), hubEvents())
        assertEquals(current.session.seekToMsBehindLive(150_000), seam.loaded.last())
        assertEquals(150_000L, manager.behindLiveMs())
        manager.setFullScreenSurface(true)
        idle()
        assertEquals(listOf("open"), hubEvents())
        manager.resume()
        assertFalse(manager.paused.value)
        assertTrue(seam.loaded.none { it.startsWith("http://provider.example.test") })
    }

    @Test fun otherScreensDoNotRestartALeftoverLiveChannel() {
        start(fullScreen = false)
        manager.play(channel(1))
        idle()
        // A film, recording or cast screen attaches its surface before it plays anything.
        manager.setFullScreenSurface(true)
        idle()
        assertEquals(0, factoryCalls)
        assertEquals(listOf(channel(1).streamUrl), seam.loaded)
    }

    @Test fun archiveVodCastAndHandOffWaitForTheRelease() {
        val order = listOf<Pair<String, () -> Unit>>(
            "archive" to { manager.playArchive(channel(2), ArchiveRequest(Instant.EPOCH, Instant.EPOCH.plusSeconds(60))) },
            "vod" to { manager.playVod(VodPlayable(VodRef(VodKind.MOVIE, 1, "f"), "F", "http://provider.example.test/f.mp4", null, null), 0) },
            "cast" to { manager.playCast("http://192.0.2.20:8000/relay", hls = false) },
            "handOff" to { CoroutineScope(Dispatchers.Main).launch { manager.handOff(channel(2)) }.also { jobs += it } },
        )
        for ((name, action) in order) {
            events.clear()
            start()
            manager.play(channel(1))
            idle()
            events.clear()
            action()
            idle()
            val release = events.indexOf("release")
            assertTrue("$name releases", release >= 0)
            val next = events.indexOfFirst { it == "resolve" || it == "prepare" }
            assertTrue("$name opens", next >= 0)
            assertTrue("$name opens after the release", release < next)
            manager.release()
            jobs.forEach { it.cancel() }
            jobs.clear()
        }
    }

    @Test fun aHubThatFailsToReleaseNeverCrashes() {
        start()
        hub.releaseFailure = IllegalStateException("gone")
        manager.play(channel(1))
        idle()
        hub.results += HubOpen.NotBuffered(NotBufferedReason.NOT_TS)
        manager.play(channel(2))
        idle()
        assertEquals(listOf(channel(1).streamUrl.replace("/1.", "/2.")), seam.loaded.drop(1))
    }

    @Test fun offOpensSynchronouslyWithAHubPresent() {
        start(pause = false)
        manager.play(channel(1))
        // No idle: the open and load are undispatched, exactly as with no hub at all.
        assertEquals(listOf(channel(1).streamUrl), seam.loaded)
        assertEquals(PlaybackState.Buffering(1), manager.state.value)
        assertEquals(0, factoryCalls)
    }

    @Test fun directOpenAfterTheHubProbeGetsTheSwitchBackoff() {
        start()
        hub.results += HubOpen.NotBuffered(NotBufferedReason.NOT_TS)
        hub.results += HubOpen.NotBuffered(NotBufferedReason.NOT_TS)
        manager.play(channel(1))
        idle()
        assertEquals(1, seam.loaded.size)
        // The provider still counts the probe's connection and refuses: the usual backoff opens again.
        seam.fakeError = ExoPlaybackException.createForSource(
            androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException(
                429, null, null, emptyMap(), androidx.media3.datasource.DataSpec(android.net.Uri.EMPTY), ByteArray(0),
            ),
            androidx.media3.common.PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
        )
        seam.listeners.forEach { it.onPlayerError(seam.fakeError!!) }
        idle()
        seam.fakeError = null
        idle()
        // Without the backoff the first refusal would have been the error card, with a single load.
        assertTrue(seam.loaded.size >= 2)
    }

    @Test fun quickOffThenOnNeverSweepsANewBuffer() {
        start()
        manager.play(channel(1))
        idle()
        sweepGate = kotlinx.coroutines.CompletableDeferred()
        settings.value = PlaybackSettings(pauseLive = false)
        idle()
        // The sweep is under way (held here) when Pause live TV is turned on again and another channel plays.
        settings.value = PlaybackSettings(pauseLive = true)
        idle()
        manager.play(channel(2))
        idle()
        assertEquals("the sweep started", 1, events.count { it == "sweep-start" })
        assertEquals("no buffer opens while the sweep runs", 1, events.count { it == "open" })
        sweepGate.complete(Unit)
        idle()
        assertEquals(1, sweeps)
        assertEquals(2, events.count { it == "open" })
        assertTrue(events.indexOf("sweep") in 0 until events.lastIndexOf("open"))
    }

    @Test fun pausedWhenTheDiskStopsPlaysOnAsPlainLive() {
        start()
        manager.play(channel(1))
        report(Player.STATE_READY)
        manager.pause()
        assertTrue(manager.paused.value)
        current.storage.failWrites = true
        assertFalse(current.append(10))
        current.session.refresh()
        idle()
        assertEquals(PlayMode.Live, manager.mode.value)
        assertFalse(manager.paused.value)
        assertEquals(current.session.liveUrl(), seam.loaded.last())
        // The pause key is the ordinary live one afterwards.
        manager.pause()
        assertTrue(manager.paused.value)
        manager.resume()
        assertFalse(manager.paused.value)
    }

    @Test fun sleepEndsTheBuffer() {
        start()
        manager.play(channel(1))
        idle()
        manager.stop()
        idle()
        assertEquals(listOf("open", "release"), hubEvents())
        assertEquals(PlaybackState.Idle, manager.state.value)
    }

    @Test fun returningStartsAnEmptyBuffer() {
        start()
        manager.play(channel(1))
        idle()
        manager.stop()
        val again = newFixture(minutes = 0)
        hub.results += HubOpen.Playing(again.session.liveUrl(), again.session)
        manager.play(channel(1))
        idle()
        assertEquals(listOf("open", "release", "open"), hubEvents())
        assertSame(again.session, (manager.mode.value as PlayMode.Buffered).session)
        assertEquals(0L, manager.behindLiveMs())
    }

    @Test fun unbufferableStreamPlaysAsBefore() {
        start()
        hub.results += HubOpen.NotBuffered(NotBufferedReason.NOT_TS)
        manager.play(channel(1))
        idle()
        assertEquals(listOf(channel(1).streamUrl), seam.loaded)
        assertEquals(PlayMode.Live, manager.mode.value)
        assertEquals(emptyList<UiText>(), notices)
        // The hub already let go of its probe: nothing more to release before the direct open.
        assertEquals(listOf("open"), hubEvents())
    }

    @Test fun notEnoughSpaceMessageOncePerVisit() {
        start()
        repeat(3) { hub.results += HubOpen.NotBuffered(NotBufferedReason.NOT_ENOUGH_SPACE) }
        manager.play(channel(1))
        idle()
        assertEquals(listOf(spaceNotice), notices)
        assertEquals(listOf(channel(1).streamUrl), seam.loaded)
        manager.reopen()
        idle()
        assertEquals(listOf(spaceNotice), notices)
        manager.play(channel(2))
        idle()
        assertEquals(listOf(spaceNotice, spaceNotice), notices)
    }

    @Test fun diskFullKeepsPlaying() {
        start()
        manager.play(channel(1))
        report(Player.STATE_READY)
        assertTrue(manager.state.value is PlaybackState.Playing)
        current.session.memory = TsRelay(1 shl 20, { 0L })
        current.session.refresh()
        idle()
        current.session.refresh()
        idle()
        assertEquals(listOf(UiText.Res(R.string.pause_off_for_now)), notices)
        // Live from memory: the player was moved to the live address, and the channel never failed.
        assertEquals(current.session.liveUrl(), seam.loaded.last())
        assertTrue(manager.state.value is PlaybackState.Playing)
        assertEquals(listOf("open"), hubEvents())
        // Plain live from here: no kept channel, no seek, no pause offer.
        assertEquals(PlayMode.Live, manager.mode.value)
        assertTrue(manager.pauseOffForNow.value)
        val loads = seam.loaded.size
        manager.seekBuffered(60_000)
        assertEquals(loads, seam.loaded.size)
        assertEquals(0L, manager.behindLiveMs())
    }

    @Test fun usbPulledKeepsPlaying() {
        start()
        manager.play(channel(1))
        report(Player.STATE_READY)
        current.storage.failWrites = true
        assertFalse(current.append(10))
        current.session.refresh()
        idle()
        assertEquals(listOf(UiText.Res(R.string.pause_off_for_now)), notices)
        assertTrue(manager.state.value is PlaybackState.Playing)
        assertEquals(PlayMode.Live, manager.mode.value)
    }

    @Test fun turningOffDeletesTheFolder() {
        start()
        manager.play(channel(1))
        idle()
        settings.value = PlaybackSettings(pauseLive = false)
        idle()
        assertEquals(listOf("open", "release"), hubEvents())
        assertEquals(1, sweeps)
        assertTrue(events.indexOf("release") < events.indexOf("sweep"))
        assertEquals(PlayMode.Live, manager.mode.value)
        assertEquals(channel(1).streamUrl, seam.loaded.last())
    }

    @Test fun providerLostFollowsTheOldFailurePath() {
        start()
        manager.play(channel(1))
        report(Player.STATE_READY)
        val second = newFixture(minutes = 0)
        hub.results += HubOpen.Playing(second.session.liveUrl(), second.session)
        runBlocking {
            // The hub already asked the provider again before giving up.
            current.session.lostForTest()
            current.session.shutdownForTest()
        }
        idle()
        // The read ended: the player says so, and the usual start retry opens the channel again, after the release.
        report(Player.STATE_ENDED)
        idle()
        assertEquals(listOf("open", "release", "open"), hubEvents())
        assertSame(second.session, (manager.mode.value as PlayMode.Buffered).session)
    }

    @Test fun busyRefusalUsesTheRetryLogicWithoutADirectRequest() {
        start()
        val second = newFixture(minutes = 0)
        hub.results += HubOpen.Busy(503)
        hub.results += HubOpen.Playing(second.session.liveUrl(), second.session)
        manager.play(channel(1))
        idle()
        idle()
        assertEquals(listOf("open", "release", "open"), hubEvents())
        assertFalse(seam.loaded.any { it.startsWith("http://provider.example.test") })
        assertSame(second.session, (manager.mode.value as PlayMode.Buffered).session)
    }

    @Test fun busyRefusalThatCannotBeRetriedShowsTheUsualError() {
        start()
        hub.results += HubOpen.Busy(404)
        manager.play(channel(1))
        idle()
        assertTrue(manager.state.value is PlaybackState.Error)
        assertEquals(emptyList<String>(), seam.loaded)
    }

    @Test fun bufferedPlaybackNeverOpensTheProviderDirectly() {
        start()
        manager.play(channel(1))
        idle()
        assertFalse(seam.loaded.any { it.startsWith("http://provider.example.test") })
    }

    private fun rendererError() = ExoPlaybackException.createForRenderer(
        RuntimeException("decoder"), "video", 0, null, androidx.media3.common.C.FORMAT_HANDLED,
        false, androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FAILED,
    )

    @Test fun bufferedErrorReleasesTheHubBeforeTheCardShows() {
        start()
        manager.play(channel(1))
        report(Player.STATE_READY)
        nowMs += 60_000
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        hub.releaseGate = gate
        seam.fakeError = rendererError()
        seam.listeners.forEach { it.onPlayerError(seam.fakeError!!) }
        idle()
        // The hub is letting go; the card waits for it so no connection is read behind the card.
        assertEquals(listOf("open", "release"), hubEvents())
        assertFalse(manager.state.value is PlaybackState.Error)
        gate.complete(Unit)
        idle()
        assertTrue(manager.state.value is PlaybackState.Error)
        assertEquals(1, hub.releasesDone)
        assertEquals(PlayMode.Live, manager.mode.value)
    }

    @Test fun tryAgainAfterABufferedErrorOpensTheNormalPath() {
        start()
        manager.play(channel(1))
        report(Player.STATE_READY)
        nowMs += 60_000
        seam.fakeError = rendererError()
        seam.listeners.forEach { it.onPlayerError(seam.fakeError!!) }
        idle()
        assertTrue(manager.state.value is PlaybackState.Error)
        seam.fakeError = null
        val again = newFixture(minutes = 0)
        hub.results += HubOpen.Playing(again.session.liveUrl(), again.session)
        manager.play(channel(1))
        idle()
        assertEquals(listOf("open", "release", "open"), hubEvents())
        assertSame(again.session, (manager.mode.value as PlayMode.Buffered).session)
    }

    @Test fun declinedChannelIsNotReloadedWhenThePictureComesBack() {
        start()
        hub.results += HubOpen.NotBuffered(NotBufferedReason.NOT_TS)
        manager.play(channel(1))
        idle()
        val loads = seam.loaded.size
        // Picture-in-picture out and back, and the player screen leaving and returning.
        manager.setFullScreenSurface(false)
        idle()
        manager.setFullScreenSurface(true)
        idle()
        manager.setLivePlayerShown(false)
        idle()
        manager.setLivePlayerShown(true)
        idle()
        assertEquals(loads, seam.loaded.size)
        assertEquals(listOf("open"), hubEvents())
        assertEquals(1, hub.opens)
    }

    @Test fun zappingAfterADeclinedChannelAsksTheHubAgain() {
        start()
        hub.results += HubOpen.NotBuffered(NotBufferedReason.NOT_TS)
        manager.play(channel(1))
        idle()
        manager.play(channel(2))
        idle()
        assertEquals(2, hub.opens)
        assertTrue(manager.mode.value is PlayMode.Buffered)
        // The new channel is kept, so it is no longer declined; leaving and coming back ends and restarts it.
        manager.setLivePlayerShown(false)
        idle()
        assertEquals(PlayMode.Live, manager.mode.value)
    }
}

/** Marks the session's provider as gone, the way the hub does before it ends it. */
private fun PauseSession.lostForTest() {
    lost = true
}

private suspend fun PauseSession.shutdownForTest() = shutdown()
