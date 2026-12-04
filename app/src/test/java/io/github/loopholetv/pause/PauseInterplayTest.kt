package io.github.loopholetv.pause

import android.content.Context
import android.os.Looper
import androidx.media3.test.utils.TestExoPlayerBuilder
import androidx.test.core.app.ApplicationProvider
import io.github.loopholetv.cast.CastControls
import io.github.loopholetv.cast.CastState
import io.github.loopholetv.cast.StopReason
import io.github.loopholetv.data.db.ChannelEntity
import io.github.loopholetv.data.settings.PlaybackSettings
import io.github.loopholetv.data.vod.VodKind
import io.github.loopholetv.data.vod.VodPlayable
import io.github.loopholetv.data.vod.VodRef
import io.github.loopholetv.player.FakeHub
import io.github.loopholetv.player.PausePlayer
import io.github.loopholetv.player.PlaybackManager
import io.github.loopholetv.player.ResolvedStream
import io.github.loopholetv.player.StreamResolver
import io.github.loopholetv.player.catchup.ArchiveRequest
import io.github.loopholetv.player.catchup.PlayMode
import io.github.loopholetv.record.ActiveRecording
import io.github.loopholetv.record.RecordingRuns
import io.github.loopholetv.record.StreamUse
import io.github.loopholetv.record.StreamUses
import io.github.loopholetv.record.Use
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.LooperMode

/**
 * The real player and hub logic with a fake provider: while a channel is kept for pausing, a recording or a
 * cast may need the provider's one connection, and none of them may read it before the buffer's read has ended.
 */
@RunWith(RobolectricTestRunner::class)
@LooperMode(LooperMode.Mode.PAUSED)
class PauseInterplayTest {
    /** Opens like the cast relay: the provider is read when this TV casts, and not otherwise. */
    private inner class RelayResolver : StreamResolver {
        /** Times the relay read the provider while the buffer's read was still open. */
        var overlaps = 0

        private fun read(channelUrl: String): ResolvedStream {
            if (casting) {
                events += "relay-open"
                if (hub.opens - hub.releasesDone > 0) overlaps++
            } else {
                events += "resolve"
            }
            return ResolvedStream(channelUrl, "UA-R", emptyMap())
        }

        override suspend fun resolve(channel: ChannelEntity) = read(channel.streamUrl)
        override suspend fun resolveArchive(channel: ChannelEntity, request: ArchiveRequest, now: Instant) = read(channel.streamUrl)
        override suspend fun resolveVod(item: VodPlayable) = read(item.streamUrl)
    }

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val events = mutableListOf<String>()
    private val seam = PausePlayer(TestExoPlayerBuilder(context).build(), events)
    private val fixtures = mutableListOf<SessionFixture>()
    private val jobs = mutableListOf<Job>()
    private val settings = MutableStateFlow(PlaybackSettings(pauseLive = true))
    private var casting = false
    private var factoryCalls = 0
    private var sweeps = 0
    private val fixture = SessionFixture().also { fixtures += it; it.fill(10) }
    private val hub = FakeHub(events) { fixture.session }
    private val resolver = RelayResolver()
    private lateinit var manager: PlaybackManager

    private fun start() {
        manager = PlaybackManager(
            context, OkHttpClient(), seam, resolver = resolver,
            settings = settings, awaitSettings = { settings.value },
            retryDelay = { },
            evictIdleConnections = { },
            pauseHub = { factoryCalls++; hub },
            isCasting = { casting },
            sweepPauseBuffers = { sweeps++ },
        )
        manager.setFullScreenSurface(true)
        manager.setLivePlayerShown(true)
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

    private val recordingFile = VodPlayable(VodRef(VodKind.RECORDING, -1, "rec:1"), "A Recording", "http://192.0.2.20:8000/rec.ts", null, null)

    private fun hubEvents() = events.filter { it == "open" || it == "release" }

    private val noCast = object : CastControls {
        override val state: StateFlow<CastState> = MutableStateFlow(CastState.Off)
        override fun startCasting() = Unit
        override fun stopCasting(reason: StopReason) = Unit
    }

    private val noRuns = object : RecordingRuns {
        override val active = MutableStateFlow<Map<Long, ActiveRecording>>(emptyMap())
        override var runGate: suspend (id: Long, fromArchive: Boolean) -> Unit = { _, _ -> }
        override suspend fun begin(id: Long, fromArchive: Boolean) = Unit
        override suspend fun stop(id: Long, reason: io.github.loopholetv.data.db.RecordingReason) = Unit
        override suspend fun recover() = Unit
    }

    /** Runs [block] on the main looper as a caller of the player would (a coordinator's coroutine, say). */
    private fun onMain(block: suspend () -> Unit): Job =
        CoroutineScope(Dispatchers.Main).launch(start = CoroutineStart.UNDISPATCHED) { block() }.also { jobs += it }

    @Test fun bufferedPlayerCountsAsOnePlayerUse() {
        start()
        manager.play(channel(1))
        idle()
        assertTrue(manager.mode.value is PlayMode.Buffered)
        val uses = StreamUses(manager, noCast, noRuns, hostOfChannel = { "provider.example.test" })
        assertEquals(listOf(StreamUse("provider.example.test", Use.PLAYER, 1)), runBlocking { uses.current() })
    }

    @Test fun afterStopTheNewChannelPlaysBuffered() {
        start()
        manager.play(channel(1))
        idle()
        manager.stop()
        idle()
        manager.play(channel(2))
        idle()
        assertEquals(listOf("open", "release", "open"), hubEvents())
        assertTrue(manager.mode.value is PlayMode.Buffered)
    }

    @Test fun watchingTheRecordingFileUsesNoBuffer() {
        start()
        manager.play(channel(1))
        idle()
        manager.playVod(recordingFile, 0)
        idle()
        assertEquals(listOf("open", "release"), hubEvents())
        assertTrue(manager.mode.value is PlayMode.Vod)
        assertEquals(recordingFile.streamUrl, seam.loaded.last())
        val uses = StreamUses(manager, noCast, noRuns, hostOfChannel = { "provider.example.test" })
        assertEquals(emptyList<StreamUse>(), runBlocking { uses.current() })
    }

    @Test fun afterTheRecordingThePlayerReturnsToLiveWithAFreshBuffer() {
        start()
        manager.play(channel(1))
        idle()
        manager.playVod(recordingFile, 0)
        idle()
        manager.play(channel(1))
        idle()
        assertEquals(listOf("open", "release", "open"), hubEvents())
        assertTrue(manager.mode.value is PlayMode.Buffered)
    }

    @Test fun endBufferReturnsOnlyOnceTheHubHasLetGo() {
        start()
        manager.play(channel(1))
        idle()
        hub.releaseGate = CompletableDeferred()
        val seenDone = mutableListOf<Int>()
        onMain {
            manager.stop()
            manager.endBuffer()
            // What a recorder does next: open the provider.
            events += "recorder-open"
            seenDone += hub.releasesDone
        }
        idle()
        assertEquals("the release started", 1, hub.releases)
        assertFalse("the recorder waits", "recorder-open" in events)
        hub.releaseGate!!.complete(Unit)
        idle()
        assertEquals(listOf(1), seenDone)
        assertTrue(events.indexOf("release") < events.indexOf("recorder-open"))
    }

    @Test fun endBufferAfterTheBufferWasReleasedReturnsAtOnceAndReleasesNothingMore() {
        start()
        manager.play(channel(1))
        idle()
        manager.stop()
        idle()
        var returned = false
        onMain {
            manager.endBuffer()
            returned = true
        }
        idle()
        assertTrue(returned)
        // Only stop's own release: endBuffer found nothing kept and asked the hub for nothing.
        assertEquals(1, hub.releases)
    }

    @Test fun castStartEndsTheBufferBeforeTheRelayOpens() {
        start()
        manager.play(channel(1))
        idle()
        hub.releaseGate = CompletableDeferred()
        // What starting a cast does: the relay is up, then the channel is opened again through it.
        casting = true
        manager.reopen()
        idle()
        assertEquals("the buffer is letting go", 1, hub.releases)
        assertFalse("the relay waits for it", "relay-open" in events)
        hub.releaseGate!!.complete(Unit)
        idle()
        assertTrue("relay-open" in events)
        assertEquals(listOf("open", "release"), hubEvents())
        assertTrue(events.indexOf("release") < events.indexOf("relay-open"))
        assertEquals("one provider request at a time", 0, resolver.overlaps)
        assertEquals(PlayMode.Live, manager.mode.value)
    }

    @Test fun pauseIsNotOfferedWhileCasting() {
        start()
        manager.play(channel(1))
        idle()
        casting = true
        manager.reopen()
        idle()
        assertFalse(manager.mode.value is PlayMode.Buffered)
        manager.seekBuffered(60_000)
        idle()
        assertEquals(0L, manager.behindLiveMs())
        assertEquals(1, hub.opens)
    }

    @Test fun followerNeverBuffers() {
        start()
        manager.play(channel(1))
        idle()
        manager.playCast("http://192.0.2.20:8000/relay", hls = false)
        idle()
        assertEquals(PlayMode.Cast, manager.mode.value)
        assertEquals(listOf("open", "release"), hubEvents())
        val uses = StreamUses(manager, noCast, noRuns, hostOfChannel = { "provider.example.test" })
        assertEquals(emptyList<StreamUse>(), runBlocking { uses.current() })
    }

    /** The most provider connections open at once, read off the log: the hub's read and the relay's. */
    private fun mostConnections(): Int {
        var now = 0
        var most = 0
        for (e in events) {
            when (e) {
                "open", "relay-open" -> now++
                "release", "relay closed" -> now--
            }
            most = maxOf(most, now)
        }
        return most
    }

    @Test fun castStopWithThePlayerShownStartsAFreshBufferAfterTheRelayClosed() {
        start()
        manager.play(channel(1))
        idle()
        casting = true
        manager.reopen()
        idle()
        // The cast host closes the relay completely, then the channel is opened again.
        events += "relay closed"
        casting = false
        manager.reopen()
        idle()
        assertEquals(2, hub.opens)
        assertTrue(manager.mode.value is PlayMode.Buffered)
        assertTrue(events.indexOf("relay closed") < events.lastIndexOf("open"))
        assertEquals(1, mostConnections())
        assertEquals(0, resolver.overlaps)
    }

    @Test fun castStopWithThePlayerNotShownStartsNoBuffer() {
        start()
        manager.play(channel(1))
        idle()
        casting = true
        manager.reopen()
        idle()
        manager.setLivePlayerShown(false)
        idle()
        casting = false
        manager.reopen()
        idle()
        assertEquals(1, hub.opens)
        assertEquals(PlayMode.Live, manager.mode.value)
    }

    @Test fun pauseAfterACastEndsIsOfferedAgain() {
        start()
        manager.play(channel(1))
        idle()
        casting = true
        manager.reopen()
        idle()
        casting = false
        manager.reopen()
        idle()
        // Pause is offered exactly when the channel plays buffered.
        assertTrue(manager.mode.value is PlayMode.Buffered)
        manager.pause()
        assertTrue(manager.paused.value)
        manager.seekBuffered(60_000)
        idle()
        assertTrue(manager.mode.value is PlayMode.Buffered)
    }

    @Test fun leavingTheCastedChannelAndComingBackBuffersAgain() {
        start()
        manager.play(channel(1))
        idle()
        casting = true
        manager.reopen()
        idle()
        casting = false
        manager.stop()
        idle()
        manager.play(channel(1))
        idle()
        assertEquals(2, hub.opens)
        assertTrue(manager.mode.value is PlayMode.Buffered)
    }

    @Test fun turningPauseOffNeverSweepsWhileTheCastHostHoldsASession() {
        start()
        manager.play(channel(1))
        idle()
        casting = true
        manager.reopen()
        idle()
        settings.value = PlaybackSettings(pauseLive = false)
        idle()
        assertEquals(0, sweeps)
    }

    @Test fun turningPauseOffSweepsWhenNothingIsCasting() {
        start()
        manager.play(channel(1))
        idle()
        settings.value = PlaybackSettings(pauseLive = false)
        idle()
        assertEquals(1, sweeps)
    }
}
