package io.github.loopholetv.record

import android.app.Application
import android.content.Context
import androidx.media3.common.Player
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.loopholetv.cast.CastControls
import io.github.loopholetv.cast.CastState
import io.github.loopholetv.cast.StopReason
import io.github.loopholetv.data.db.AppDatabase
import io.github.loopholetv.data.db.ChannelEntity
import io.github.loopholetv.data.db.ChannelPrefsEntity
import io.github.loopholetv.data.db.PlaylistEntity
import io.github.loopholetv.data.db.PlaylistType
import io.github.loopholetv.data.db.RecordingEntity
import io.github.loopholetv.data.db.RecordingReason
import io.github.loopholetv.data.db.RecordingState
import io.github.loopholetv.data.db.channel
import io.github.loopholetv.data.db.insertChannels
import io.github.loopholetv.data.vod.VodKind
import io.github.loopholetv.data.vod.VodRef
import io.github.loopholetv.multiview.MultiviewHooks
import io.github.loopholetv.player.Playback
import io.github.loopholetv.player.PlaybackState
import io.github.loopholetv.player.PreviewHold
import kotlinx.coroutines.CoroutineScope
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

/** What the recording coordinator does with a grid of live pictures, on a fake grid and a counting provider. */
@OptIn(ExperimentalCoroutinesApi::class)
@Config(application = Application::class)
@RunWith(RobolectricTestRunner::class)
class RecordingCoordinatorMultiviewTest {
    private val base = Instant.parse("2026-12-07T20:00:00Z")

    @Before fun setUp() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        ShadowAlarmManager.setAutoSchedule(false)
    }

    /** What a provider sees, with the order of what was opened and closed. */
    private class Provider(val order: MutableList<String>) {
        val open = mutableMapOf<String, Int>()
        val max = mutableMapOf<String, Int>()
        fun open(host: String, who: String) {
            val n = (open[host] ?: 0) + 1
            open[host] = n
            max[host] = maxOf(max[host] ?: 0, n)
            order += "$who open"
        }
        fun close(host: String, who: String) {
            open[host] = ((open[host] ?: 0) - 1).coerceAtLeast(0)
            order += "$who closed"
        }
    }

    /** A grid that holds one picture per channel it was given, each a use of its host. */
    private class FakeGrid(
        private val provider: Provider,
        private val hostOf: (Long) -> String,
    ) : MultiviewHooks {
        val events = mutableListOf<String>()
        private val tiles = mutableListOf<Long>()
        var soundChannel: Long? = null
        var releaseDelayMs = 100L
        var closedHost: String? = null

        fun current(): List<StreamUse> = tiles.toList().map { StreamUse(hostOf(it), Use.MULTIVIEW, it) }

        fun add(channelId: Long) {
            tiles += channelId
            provider.open(hostOf(channelId), "tile")
        }

        private fun drop(channelId: Long) {
            if (tiles.remove(channelId)) provider.close(hostOf(channelId), "tile")
        }

        override suspend fun releaseAll() {
            events += "releaseAll"
            delay(releaseDelayMs)
            tiles.toList().forEach(::drop)
            events += "released"
        }

        override fun liveTileOn(channelId: Long): Boolean = channelId in tiles

        override suspend fun closeOneLiveTileOn(host: String): Boolean {
            closedHost = host
            events += "close"
            delay(releaseDelayMs)
            val pick = tiles.lastOrNull { hostOf(it) == host && it != soundChannel }
                ?: tiles.lastOrNull { hostOf(it) == host }
                ?: return false
            drop(pick)
            events += "closed $pick"
            return true
        }

        override suspend fun convertToRecording(channelId: Long, recordingId: Long) {
            events += "convert $recordingId"
            delay(releaseDelayMs)
            drop(channelId)
            events += "converted"
        }
    }

    private class IdlePlayback : Playback {
        override val player: Player get() = error("not used")
        private val s = MutableStateFlow<PlaybackState>(PlaybackState.Idle)
        override val state: StateFlow<PlaybackState> = s
        override fun play(channel: ChannelEntity) { s.value = PlaybackState.Buffering(channel.id) }
        override fun stop() { s.value = PlaybackState.Idle }
    }

    private class IdleCast : CastControls {
        override val state: StateFlow<CastState> = MutableStateFlow(CastState.Off)
        override fun startCasting() = Unit
        override fun stopCasting(reason: StopReason) = Unit
    }

    private class Runner(
        private val db: AppDatabase,
        private val provider: Provider,
        private val clock: () -> Instant,
    ) : RecordingRuns {
        private val running = MutableStateFlow<Map<Long, ActiveRecording>>(emptyMap())
        override val active: StateFlow<Map<Long, ActiveRecording>> = running.asStateFlow()
        override var runGate: suspend (id: Long, fromArchive: Boolean) -> Unit = { id, a -> begin(id, a) }
        val stopped = mutableListOf<Long>()

        override suspend fun begin(id: Long, fromArchive: Boolean) {
            if (running.value.containsKey(id)) return
            val r = db.recordDao().recording(id) ?: return
            val channel = db.channelDao().byKey(r.playlistId, r.channelKey) ?: return
            val host = providerHost(db.playlistDao().byId(r.playlistId)!!)
            provider.open(host, "recorder")
            db.recordDao().updateRecording(r.copy(state = RecordingState.RECORDING, startedAt = clock()))
            running.update { it + (id to ActiveRecording(id, channel.id, channel.id, host, "f.ts", "s", true)) }
        }

        override suspend fun stop(id: Long, reason: RecordingReason) {
            stopped += id
            running.value[id]?.let { provider.close(it.host, "recorder") }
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

    private inner class Env(val test: TestScope, val limit: Int, withHooks: Boolean = true) {
        val context: Context = ApplicationProvider.getApplicationContext()
        val db: AppDatabase = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .setQueryCoroutineContext(StandardTestDispatcher(test.testScheduler))
            .build()
        val order = mutableListOf<String>()
        val provider = Provider(order)
        val clock: () -> Instant = { base.plusMillis(test.testScheduler.currentTime) }
        val playback = IdlePlayback()
        val runner = Runner(db, provider, clock)
        val hostOne = "h1.example.test"
        val hostTwo = "h2.example.test"
        val hostOf = mutableMapOf<Long, String>()
        val grid = FakeGrid(provider) { hostOf.getValue(it) }
        val uses = StreamUses(playback, IdleCast(), runner, hostOfChannel = { hostOf[it] }, tiles = grid::current)
        lateinit var a: ChannelEntity
        lateinit var b: ChannelEntity
        lateinit var c: ChannelEntity
        lateinit var other: ChannelEntity
        lateinit var coordinator: RecordingCoordinator
        private val hooks = if (withHooks) grid else MultiviewHooks.NONE

        suspend fun setUp(noPin: Boolean = false) {
            val one = addPlaylist("http://$hostOne/list.m3u", limit)
            val two = addPlaylist("http://$hostTwo/list.m3u", limit)
            val ch = db.insertChannels(channel(one, "a", 1, name = "A"), channel(one, "b", 2, name = "B"), channel(one, "c", 3, name = "C"))
            a = ch.getValue("a")
            b = ch.getValue("b")
            c = ch.getValue("c")
            other = db.insertChannels(channel(two, "o", 4, name = "O")).getValue("o")
            for (x in listOf(a, b, c)) hostOf[x.id] = hostOne
            hostOf[other.id] = hostTwo
            val platform = Platform()
            coordinator = RecordingCoordinator(
                runner, db, uses, playback, PreviewHold(), IdleCast(),
                evictIdle = {}, clock = clock, scope = test.backgroundScope,
                service = platform, startLock = platform, noPin = { noPin }, multiview = hooks,
            )
            runner.runGate = { id, fromArchive -> coordinator.startBudgeted(id, fromArchive) }
        }

        private suspend fun addPlaylist(url: String, limit: Int): Long = db.playlistDao().insert(
            PlaylistEntity(
                name = url, type = PlaylistType.M3U, url = url, xtreamServer = null, xtreamUser = null,
                xtreamPass = null, epgUrlsFromSource = "", manualEpgUrl = null, lastRefreshedAt = null, lastError = null,
                connectionsAllowed = limit,
            ),
        )

        suspend fun book(channel: ChannelEntity, fromInMs: Long = 30_000): Long {
            val start = clock().plusMillis(fromInMs + 60_000)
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

        fun startAlarm(id: Long) {
            test.backgroundScope.launch {
                delay((row(id).window().from.toEpochMilli() - clock().toEpochMilli()).coerceAtLeast(0))
                coordinator.onAlarm(AlarmAction.START, id)
            }
        }

        /** Fires PREPARE now and START at the padded start. */
        suspend fun alarms(id: Long) {
            coordinator.onAlarm(AlarmAction.PREPARE, id)
            startAlarm(id)
        }
    }

    private fun test(limit: Int = 1, withHooks: Boolean = true, body: suspend TestScope.(Env) -> Unit) = runTest {
        val e = Env(this, limit, withHooks)
        try {
            e.setUp(noPin = !withHooks)
            body(e)
            e.provider.max.forEach { (host, max) -> assertTrue("$host max $max over $limit", max <= limit) }
        } finally {
            e.db.close()
        }
    }

    // User plays

    @Test fun beforeUserPlayReleasesTilesFirst() = test(limit = 2) { e ->
        e.grid.add(e.a.id)
        e.grid.add(e.b.id)
        val allowed = async { e.coordinator.beforeUserPlay(e.c) }
        runCurrent()
        assertFalse("waits for the grid", allowed.isCompleted)
        assertEquals(listOf("releaseAll"), e.grid.events)
        advanceTimeBy(100)
        runCurrent()
        assertTrue(allowed.await())
        assertEquals(listOf("releaseAll", "released"), e.grid.events)
        assertEquals(0, e.provider.open[e.hostOne] ?: 0)
    }

    @Test fun beforeUserPlayVodReleasesTilesFirst() = test(limit = 2) { e ->
        e.grid.add(e.a.id)
        val ref = VodRef(VodKind.MOVIE, e.a.playlistId, "film")
        val allowed = async { e.coordinator.beforeUserPlayVod(ref) }
        runCurrent()
        assertFalse(allowed.isCompleted)
        advanceTimeBy(100)
        runCurrent()
        assertTrue(allowed.await())
        assertEquals(listOf("releaseAll", "released"), e.grid.events)
        assertEquals(0, e.provider.open[e.hostOne] ?: 0)
    }

    @Test fun releaseComesBeforeTheGateQuestion() = test(limit = 1) { e ->
        // A recording holds the only connection; the play asks, and only after the grid let go.
        val id = e.book(e.b, fromInMs = 0)
        e.runner.begin(id)
        val allowed = async { e.coordinator.beforeUserPlay(e.c) }
        runCurrent()
        advanceTimeBy(100)
        runCurrent()
        assertEquals(listOf("releaseAll", "released"), e.grid.events)
        assertTrue(e.coordinator.prompt.value is RecordPrompt.HoldsStream)
        e.coordinator.answer(id, PromptChoice.CANCEL)
        runCurrent()
        assertFalse(allowed.await())
    }

    @Test fun aLockedChannelIsRefusedWithoutTouchingTheGrid() = test(limit = 2) { e ->
        e.grid.add(e.a.id)
        e.db.channelPrefsDao().upsert(ChannelPrefsEntity(e.c.playlistId, e.c.key, locked = true))
        assertFalse(e.coordinator.beforeUserPlay(e.c))
        assertTrue(e.grid.events.isEmpty())
    }

    @Test fun withNoHooksBeforeUserPlayDoesNotSuspend() = test(withHooks = false) { e ->
        val allowed = async(start = CoroutineStart.UNDISPATCHED) { e.coordinator.beforeUserPlay(e.a) }
        assertTrue("answered without suspending", allowed.isCompleted)
        assertTrue(allowed.await())
        val vod = async(start = CoroutineStart.UNDISPATCHED) {
            e.coordinator.beforeUserPlayVod(VodRef(VodKind.MOVIE, e.a.playlistId, "film"))
        }
        assertTrue(vod.isCompleted)
    }

    // Recordings that must start

    @Test fun recordingOnATilesChannelTakesItOver() = test(limit = 1) { e ->
        e.grid.add(e.a.id)
        val id = e.book(e.a)
        e.startAlarm(id)
        advanceTimeBy(31_000)
        runCurrent()
        assertEquals(RecordingState.RECORDING, e.row(id).state)
        assertEquals(listOf("convert $id", "converted"), e.grid.events)
        assertNull(e.coordinator.prompt.value)
    }

    @Test fun recordingOnATilesChannelNeverOpensASecondConnection() = test(limit = 1) { e ->
        e.grid.add(e.a.id)
        val id = e.book(e.a)
        e.startAlarm(id)
        advanceTimeBy(31_000)
        runCurrent()
        assertEquals(listOf("tile open", "tile closed", "recorder open"), e.order)
        assertEquals(1, e.provider.max.getValue(e.hostOne))
    }

    @Test fun atLimitTwoTheTakeOverNeverOpensAThirdConnection() = test(limit = 2) { e ->
        e.grid.add(e.a.id)
        e.grid.add(e.b.id)
        val id = e.book(e.b)
        e.startAlarm(id)
        advanceTimeBy(31_000)
        runCurrent()
        assertEquals(listOf("tile open", "tile open", "tile closed", "recorder open"), e.order)
        assertEquals(2, e.provider.max.getValue(e.hostOne))
        assertEquals(listOf(e.a.id), e.grid.current().map { it.channelId })
    }

    @Test fun noHandoverSignalIsSetForATileTakeOver() = test(limit = 1) { e ->
        e.grid.add(e.a.id)
        val id = e.book(e.a)
        e.startAlarm(id)
        advanceTimeBy(31_000)
        runCurrent()
        assertEquals(RecordingState.RECORDING, e.row(id).state)
        advanceTimeBy(120_000)
        runCurrent()
        assertNull(e.coordinator.handover.value)
        assertNull(e.coordinator.takeFailed.value)
    }

    @Test fun recordingStartingUnderTheLimitLeavesTheGridAlone() = test(limit = 2) { e ->
        e.grid.add(e.a.id)
        val id = e.book(e.c)
        e.startAlarm(id)
        advanceTimeBy(31_000)
        runCurrent()
        assertEquals(RecordingState.RECORDING, e.row(id).state)
        assertTrue(e.grid.events.isEmpty())
        assertEquals(listOf(e.a.id), e.grid.current().map { it.channelId })
        assertEquals(2, e.provider.max.getValue(e.hostOne))
    }

    @Test fun atTheLimitWithTilesTheWarningShowsThirtySecondsWithTheMultiviewLine() = test(limit = 1) { e ->
        e.grid.add(e.b.id)
        val id = e.book(e.a)
        e.alarms(id)
        runCurrent()
        assertEquals(RecordPrompt.Warning(id, "A", "The Thing", Use.MULTIVIEW, 30), e.coordinator.prompt.value)
        // Nothing closes before the answer or the timeout.
        assertTrue(e.grid.events.isEmpty())
        assertEquals(1, e.provider.open[e.hostOne])
    }

    @Test fun keepWatchingSkipsTheRecordingAndClosesNothing() = test(limit = 1) { e ->
        e.grid.add(e.b.id)
        val id = e.book(e.a)
        e.alarms(id)
        advanceTimeBy(3_000)
        e.coordinator.answer(id, PromptChoice.KEEP_WATCHING)
        runCurrent()
        assertEquals(RecordingState.SKIPPED, e.row(id).state)
        advanceTimeBy(120_000)
        runCurrent()
        assertTrue(e.grid.events.isEmpty())
        assertEquals(listOf(e.b.id), e.grid.current().map { it.channelId })
        assertEquals(0, e.runner.active.value.size)
    }

    @Test fun onTimeoutAWaitedForCloseHappensBeforeTheRecorderOpens() = test(limit = 1) { e ->
        e.grid.add(e.b.id)
        val id = e.book(e.a)
        e.alarms(id)
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(RecordingState.RECORDING, e.row(id).state)
        assertEquals(listOf("close", "closed ${e.b.id}"), e.grid.events)
        assertEquals(listOf("tile open", "tile closed", "recorder open"), e.order)
        assertEquals(1, e.provider.max.getValue(e.hostOne))
        assertNull(e.coordinator.handover.value)
    }

    @Test fun switchNowClosesAtOnceAndOnlyOnTheRecordingsHost() = test(limit = 1) { e ->
        e.grid.add(e.b.id)
        e.grid.add(e.other.id)
        val id = e.book(e.a)
        e.alarms(id)
        advanceTimeBy(3_000)
        e.coordinator.answer(id, PromptChoice.SWITCH_NOW)
        advanceTimeBy(200)
        runCurrent()
        assertEquals(e.hostOne, e.grid.closedHost)
        assertEquals(listOf(e.other.id), e.grid.current().map { it.channelId })
        assertEquals(RecordingState.RECORDING, e.row(id).state)
    }

    @Test fun overLimitWithOnlyRecordingsAndTilesIsMissedByClash() = test(limit = 1) { e ->
        val first = e.book(e.b, fromInMs = 0)
        e.runner.begin(first)
        val id = e.book(e.a)
        e.alarms(id)
        advanceTimeBy(30_000)
        runCurrent()
        assertEquals(RecordingState.MISSED, e.row(id).state)
        assertEquals(RecordingReason.CLASH, e.row(id).reason)
        assertTrue(e.grid.events.isEmpty())
        assertEquals(RecordingState.RECORDING, e.row(first).state)
    }

    @Test fun warningNamesNothingForALockedChannel() = test(limit = 1) { e ->
        e.grid.add(e.b.id)
        val id = e.book(e.a)
        e.db.channelPrefsDao().upsert(ChannelPrefsEntity(e.a.playlistId, e.a.key, locked = true))
        e.alarms(id)
        runCurrent()
        val warning = e.coordinator.prompt.value as RecordPrompt.Warning
        assertEquals(RecordPrompt.Warning(id, "", "", Use.MULTIVIEW, 30, locked = true), warning)
        assertFalse("The Thing" in warning.toString() + warning.channel)
    }

    @Test fun aTileAddAtTheLimitBecauseOfARecordingOnlyShowsTheMessage() = test(limit = 1) { e ->
        val id = e.book(e.b, fromInMs = 0)
        e.runner.begin(id)
        val claim = e.coordinator.claimTile(e.a) { e.grid.add(e.a.id) }
        assertTrue(claim is TileClaim.Refused)
        assertEquals(1, (claim as TileClaim.Refused).reason.byRecordings)
        assertNull(e.coordinator.prompt.value)
        assertEquals(0, e.runner.stopped.size)
        assertTrue(e.grid.events.isEmpty())
    }

    @Test fun twoRecordingsTogetherWithAGridAtTheLimitOpenOnlyOne() = test(limit = 1) { e ->
        e.grid.add(e.c.id)
        val first = e.book(e.a)
        val second = e.book(e.b)
        e.alarms(first)
        e.alarms(second)
        advanceTimeBy(70_000)
        runCurrent()
        val recording = listOf(first, second).count { e.row(it).state == RecordingState.RECORDING }
        assertEquals(1, recording)
        assertEquals(1, e.provider.max.getValue(e.hostOne))
    }

    @Test fun aClaimBetweenTheCloseAndTheRecorderWaitsOrIsRefused() = test(limit = 1) { e ->
        e.grid.add(e.b.id)
        val id = e.book(e.a)
        e.alarms(id)
        advanceTimeBy(30_050)
        runCurrent()
        // The grid is part way through closing its picture for the recording when another picture asks.
        val claim = async { e.coordinator.claimTile(e.c) { e.grid.add(e.c.id) } }
        advanceTimeBy(60_000)
        runCurrent()
        assertTrue(claim.await() is TileClaim.Refused)
        assertEquals(RecordingState.RECORDING, e.row(id).state)
        assertEquals(1, e.provider.max.getValue(e.hostOne))
    }
}
