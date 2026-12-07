package io.github.loopholetv.record

import android.app.Application
import android.content.Context
import androidx.media3.common.Player
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.loopholetv.R
import io.github.loopholetv.cast.CastControls
import io.github.loopholetv.cast.CastState
import io.github.loopholetv.cast.StopReason
import io.github.loopholetv.data.db.AppDatabase
import io.github.loopholetv.data.db.ChannelEntity
import io.github.loopholetv.data.db.PlaylistEntity
import io.github.loopholetv.data.db.PlaylistType
import io.github.loopholetv.data.db.RecordingEntity
import io.github.loopholetv.data.db.RecordingReason
import io.github.loopholetv.data.db.RecordingState
import io.github.loopholetv.data.db.channel
import io.github.loopholetv.data.db.insertChannels
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.multiview.ControllerHooks
import io.github.loopholetv.multiview.CoordinatorClaims
import io.github.loopholetv.multiview.CountingProvider
import io.github.loopholetv.multiview.DecoderBudget
import io.github.loopholetv.multiview.DecoderEnv
import io.github.loopholetv.multiview.FakeRecordingSource
import io.github.loopholetv.multiview.FakeResolver
import io.github.loopholetv.multiview.FakeTilePlayerFactory
import io.github.loopholetv.multiview.MultiviewController
import io.github.loopholetv.multiview.TileSource
import io.github.loopholetv.multiview.TileStatus
import io.github.loopholetv.multiview.recordingInfo
import io.github.loopholetv.player.Playback
import io.github.loopholetv.player.PlaybackState
import io.github.loopholetv.player.PreviewHold
import io.github.loopholetv.ui.nav.Routes
import io.github.loopholetv.ui.nav.holdsAutoJoin
import io.github.loopholetv.ui.nav.invitesShowOn
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.time.Instant

/** The real grid on the real coordinator and the real count, with a provider that counts what it is asked. */
@OptIn(ExperimentalCoroutinesApi::class)
@Config(application = Application::class)
@RunWith(RobolectricTestRunner::class)
class MultiviewInterplayTest {
    private val base = Instant.parse("2026-12-07T20:00:00Z")

    @Before fun setUp() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        ShadowAlarmManager.setAutoSchedule(false)
    }

    /** A player that reads the provider, and a live buffer behind it that lets go only when asked. */
    private class BufferedPlayback(private val provider: CountingProvider, private val host: String) : Playback {
        override val player: Player get() = error("not used")
        private val s = MutableStateFlow<PlaybackState>(PlaybackState.Idle)
        override val state: StateFlow<PlaybackState> = s
        var buffering = false
        var plays = 0
        private var held = false

        override fun play(channel: ChannelEntity) {
            plays++
            if (!held && provider.open(host)) held = true
            s.value = PlaybackState.Buffering(channel.id)
        }

        override fun stop() {
            s.value = PlaybackState.Idle
            // Without a buffer the connection goes with the player; a buffer keeps reading until it ends.
            if (!buffering) letGo()
        }

        override suspend fun endBuffer() {
            yield()
            letGo()
        }

        private fun letGo() {
            if (held) provider.close(host)
            held = false
        }
    }

    private class IdleCast : CastControls {
        override val state: StateFlow<CastState> = MutableStateFlow(CastState.Off)
        override fun startCasting() = Unit
        override fun stopCasting(reason: StopReason) = Unit
    }

    private class Runner(
        private val db: AppDatabase,
        private val provider: CountingProvider,
        private val recordings: FakeRecordingSource,
        private val clock: () -> Instant,
    ) : RecordingRuns {
        private val running = MutableStateFlow<Map<Long, ActiveRecording>>(emptyMap())
        override val active: StateFlow<Map<Long, ActiveRecording>> = running.asStateFlow()
        override var runGate: suspend (id: Long, fromArchive: Boolean) -> Unit = { id, a -> begin(id, a) }

        override suspend fun begin(id: Long, fromArchive: Boolean) {
            if (running.value.containsKey(id)) return
            val r = db.recordDao().recording(id) ?: return
            val channel = db.channelDao().byKey(r.playlistId, r.channelKey) ?: return
            val host = providerHost(db.playlistDao().byId(r.playlistId)!!)
            provider.open(host)
            db.recordDao().updateRecording(r.copy(state = RecordingState.RECORDING, startedAt = clock()))
            running.update { it + (id to ActiveRecording(id, channel.id, channel.id, host, "f.ts", "s", true)) }
            recordings.row(id).value = recordingInfo(inProgress = true)
        }

        override suspend fun stop(id: Long, reason: RecordingReason) {
            running.value[id]?.let { provider.close(it.host) }
            running.update { it - id }
        }

        override suspend fun recover() = Unit
    }

    private class Platform : RecordingServiceControl, StartWakeLock {
        override fun started(id: Long, title: String, locked: Boolean) = Unit
        override fun ended(id: Long) = Unit
        override fun hold(id: Long, timeoutMs: Long) = Unit
        override fun release(id: Long) = Unit
    }

    private class Env(val test: TestScope, val limit: Int) {
        val context: Context = ApplicationProvider.getApplicationContext()
        val db: AppDatabase = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .setQueryCoroutineContext(StandardTestDispatcher(test.testScheduler))
            .build()
        val provider = CountingProvider()
        val resolver = FakeResolver()
        val host = resolver.hostOf(1)
        val recordings = FakeRecordingSource()
        val clock: () -> Instant = { Instant.parse("2026-12-07T20:00:00Z").plusMillis(test.testScheduler.currentTime) }
        val playback = BufferedPlayback(provider, host)
        val runner = Runner(db, provider, recordings, clock)
        lateinit var channels: List<ChannelEntity>
        lateinit var coordinator: RecordingCoordinator
        lateinit var controller: MultiviewController
        lateinit var factory: FakeTilePlayerFactory

        suspend fun setUp() {
            val playlist = db.playlistDao().insert(
                PlaylistEntity(
                    name = "p", type = PlaylistType.M3U, url = "http://$host/list.m3u", xtreamServer = null,
                    xtreamUser = null, xtreamPass = null, epgUrlsFromSource = "", manualEpgUrl = null,
                    lastRefreshedAt = null, lastError = null, connectionsAllowed = limit,
                ),
            )
            check(playlist == 1L)
            channels = db.insertChannels(
                channel(playlist, "a", 1, name = "A"), channel(playlist, "b", 2, name = "B"),
                channel(playlist, "c", 3, name = "C"), channel(playlist, "d", 4, name = "D"),
            ).values.sortedBy { it.number }
            val uses = StreamUses(
                playback, IdleCast(), runner,
                hostOfChannel = { id -> channels.firstOrNull { it.id == id }?.let { resolver.hostOf(it.playlistId) } },
                tiles = { controller.uses() },
            )
            val platform = Platform()
            coordinator = RecordingCoordinator(
                runner, db, uses, playback, PreviewHold(), IdleCast(),
                evictIdle = {}, clock = clock, scope = test.backgroundScope,
                service = platform, startLock = platform, noPin = { true },
                multiview = ControllerHooks { controller },
            )
            runner.runGate = { id, fromArchive -> coordinator.startBudgeted(id, fromArchive) }
            factory = FakeTilePlayerFactory(provider, test.backgroundScope)
            controller = MultiviewController(
                scope = test.backgroundScope,
                claims = CoordinatorClaims(coordinator),
                resolver = resolver,
                tileFactory = factory,
                decoderBudget = DecoderBudget(DecoderEnv(4, false, 256, 28, null)),
                playback = playback,
                channelOf = { id -> channels.firstOrNull { it.id == id } },
                hostOf = { resolver.hostOf(it.playlistId) },
                evictPlayerIdle = { yield() },
                evictTileIdle = { yield() },
                clockMs = { test.testScheduler.currentTime },
                recordings = recordings,
            )
        }

        fun live(i: Int) = TileSource.Live(channels[i].id, channels[i].playlistId)

        suspend fun book(channel: ChannelEntity): Long {
            val start = clock().plusMillis(90_000)
            return db.recordDao().insertRecording(
                RecordingEntity(
                    playlistId = channel.playlistId, channelKey = channel.key, channelName = channel.name,
                    epgChannelId = null, title = "The Thing", subTitle = null, episodeKey = null, description = null,
                    start = start, stop = start.plusSeconds(1800), padBeforeMin = 1, padAfterMin = 5,
                    state = RecordingState.SCHEDULED, createdAt = clock(),
                ),
            )
        }

        suspend fun row(id: Long) = db.recordDao().recording(id)!!

        /** PREPARE now, START at the padded start. */
        suspend fun alarms(id: Long) {
            coordinator.onAlarm(AlarmAction.PREPARE, id)
            test.backgroundScope.launch {
                delay((row(id).window().from.toEpochMilli() - clock().toEpochMilli()).coerceAtLeast(0))
                coordinator.onAlarm(AlarmAction.START, id)
            }
        }

        suspend fun enter(count: Int) {
            controller.open(channels[0])
            for (i in 1 until count) controller.add(live(i))
            test.runCurrent()
        }

        val statuses: List<TileStatus> get() = controller.ui.value.tiles.map { it.status }
    }

    private fun test(limit: Int, body: suspend TestScope.(Env) -> Unit) = runTest {
        val e = Env(this, limit)
        try {
            e.setUp()
            body(e)
            assertTrue("max ${e.provider.maxOf(e.host)} over $limit", e.provider.maxOf(e.host) <= limit)
            assertEquals(0, e.provider.refused[e.host] ?: 0)
        } finally {
            e.db.close()
        }
    }

    private val closedForRecording = TileStatus.Closed(UiText.Res(R.string.multiview_closed_for_recording))

    // Recordings

    @Test fun recordingOnATilesChannelNeverOpensASecondConnectionAtLimitOne() = test(limit = 1) { e ->
        e.enter(1)
        val id = e.book(e.channels[0])
        e.alarms(id)
        advanceTimeBy(40_000)
        runCurrent()
        assertEquals(RecordingState.RECORDING, e.row(id).state)
        assertEquals(1, e.provider.maxOf(e.host))
        assertEquals(1, e.provider.openNow(e.host))
        val tile = e.controller.ui.value.tiles.single()
        assertEquals(TileSource.Recording(id), tile.source)
        assertTrue(tile.inProgress)
        assertEquals(0, e.controller.uses().size)
        assertNull(e.coordinator.handover.value)
    }

    @Test fun recordingOnATilesChannelNeverOpensAThirdConnectionAtLimitTwo() = test(limit = 2) { e ->
        e.enter(2)
        val id = e.book(e.channels[1])
        e.alarms(id)
        advanceTimeBy(40_000)
        runCurrent()
        assertEquals(RecordingState.RECORDING, e.row(id).state)
        assertEquals(2, e.provider.maxOf(e.host))
        assertEquals(listOf(TileStatus.Playing, TileStatus.Playing), e.statuses)
        assertEquals(TileSource.Recording(id), e.controller.ui.value.tiles[1].source)
        assertEquals(1, e.controller.uses().size)
    }

    @Test fun onTakeTheLastAddedTileWithoutSoundCloses() = test(limit = 2) { e ->
        e.enter(2)
        val id = e.book(e.channels[2])
        e.alarms(id)
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(RecordingState.RECORDING, e.row(id).state)
        assertEquals(listOf(TileStatus.Playing, closedForRecording), e.statuses)
        assertEquals(2, e.provider.maxOf(e.host))
        assertEquals(1, e.controller.uses().size)
        assertNull(e.coordinator.handover.value)
    }

    @Test fun ifAllHaveSoundTheSoundTileCloses() = test(limit = 1) { e ->
        e.enter(1)
        val id = e.book(e.channels[1])
        e.alarms(id)
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(RecordingState.RECORDING, e.row(id).state)
        assertEquals(listOf<TileStatus>(closedForRecording), e.statuses)
        assertEquals(1, e.provider.maxOf(e.host))
    }

    @Test fun tileClosedForARecordingShowsItsMessageAndOffersThePicker() = test(limit = 1) { e ->
        e.enter(1)
        val id = e.book(e.channels[1])
        e.alarms(id)
        advanceTimeBy(60_000)
        runCurrent()
        val tile = e.controller.ui.value.tiles.single()
        assertEquals(closedForRecording, tile.status)
        // A closed picture is one the picker is offered for (never a message that removes it).
        assertTrue(tile.status is TileStatus.Closed)
        // The grid keeps running: it can take another picture once the recording lets go.
        assertEquals(1, e.controller.ui.value.tiles.size)
    }

    @Test fun keepWatchingClosesNothing() = test(limit = 1) { e ->
        e.enter(1)
        val id = e.book(e.channels[1])
        e.alarms(id)
        advanceTimeBy(2_000)
        e.coordinator.answer(id, PromptChoice.KEEP_WATCHING)
        advanceTimeBy(120_000)
        runCurrent()
        assertEquals(RecordingState.SKIPPED, e.row(id).state)
        assertEquals(listOf(TileStatus.Playing), e.statuses)
        assertEquals(1, e.provider.opensOf(e.host))
    }

    // Plays from anywhere

    @Test fun aReminderSwitchReleasesTilesFirst() = test(limit = 2) { e ->
        e.enter(2)
        assertEquals(2, e.provider.openNow(e.host))
        assertTrue(e.coordinator.beforeUserPlay(e.channels[3]))
        assertEquals(0, e.provider.openNow(e.host))
        assertTrue(e.controller.ui.value.tiles.isEmpty())
        // The player then opens its one stream.
        e.playback.play(e.channels[3])
        assertEquals(1, e.provider.openNow(e.host))
    }

    @Test fun aPlayWithNoPicturesChangesNothing() = test(limit = 1) { e ->
        // No pictures: nothing to release, nothing changes for a play.
        assertTrue(e.coordinator.beforeUserPlay(e.channels[0]))
        assertEquals(0, e.provider.opensOf(e.host))
    }

    // Pause live TV

    @Test fun pauseLiveIsGoneOnEntryAndNewOnReturn() = test(limit = 1) { e ->
        e.playback.buffering = true
        e.playback.play(e.channels[0])
        assertEquals(1, e.provider.openNow(e.host))
        e.controller.open(e.channels[0])
        runCurrent()
        // The buffer ended before the first picture asked for the provider.
        assertEquals(1, e.provider.maxOf(e.host))
        assertEquals(listOf(TileStatus.Playing), e.statuses)
        e.controller.releaseAll()
        assertEquals(0, e.provider.openNow(e.host))
        // Back in the player a new buffer starts, with the pictures gone first.
        e.playback.play(e.channels[0])
        assertEquals(1, e.provider.openNow(e.host))
        assertEquals(1, e.provider.maxOf(e.host))
    }

    @Test fun pauseLiveOffChangesNothing() = test(limit = 1) { e ->
        e.playback.buffering = false
        e.playback.play(e.channels[0])
        e.controller.open(e.channels[0])
        runCurrent()
        assertEquals(listOf(TileStatus.Playing), e.statuses)
        assertEquals(1, e.provider.maxOf(e.host))
    }

    @Test fun tilesNeverUseTheHubOrTheRelay() = test(limit = 2) { e ->
        val plays = e.playback.plays
        e.enter(2)
        // Only the grid's own resolver opened the streams; the player was never asked to play.
        assertEquals(plays, e.playback.plays)
        assertEquals(2, e.resolver.resolves)
        assertEquals(2, e.factory.players.size)
    }

    // Casting

    @Test fun castInviteWhileTheGridIsUpDoesNotPullTheTvOut() {
        assertTrue(holdsAutoJoin(Routes.MULTIVIEW))
        // An invite that was already showing is neither shown nor answered on the grid.
        assertFalse(invitesShowOn(Routes.MULTIVIEW))
        assertTrue(invitesShowOn(Routes.PLAYER))
        assertTrue(invitesShowOn(null))
    }

    @Test fun aPlayAfterAGridWasLeftStillDoesNotSuspend() = test(limit = 1) { e ->
        e.enter(1)
        e.controller.releaseAll()
        val allowed = async(start = CoroutineStart.UNDISPATCHED) {
            e.coordinator.beforeUserPlay(e.channels[1])
        }
        assertTrue(allowed.isCompleted)
    }

    @Test fun aQueuedTileClosedForARecordingNeverOpensBesideIt() = test(limit = 2) { e ->
        e.factory.script.add(io.github.loopholetv.multiview.Outcome.Hang)
        e.controller.open(e.channels[0])
        e.controller.add(e.live(1))
        runCurrent()
        val id = e.book(e.channels[2])
        e.alarms(id)
        advanceTimeBy(1_000)
        // Answered while the second picture still waits behind the first.
        e.coordinator.answer(id, PromptChoice.SWITCH_NOW)
        advanceTimeBy(120_000)
        runCurrent()
        assertEquals(RecordingState.RECORDING, e.row(id).state)
        assertFalse(e.channels[1].id in e.resolver.resolvedChannels)
        assertTrue(e.provider.maxOf(e.host) <= 2)
    }
}
