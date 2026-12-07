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
import io.github.loopholetv.multiview.GateResult
import io.github.loopholetv.player.Playback
import io.github.loopholetv.player.PlaybackState
import io.github.loopholetv.player.PreviewHold
import kotlinx.coroutines.CoroutineScope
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.time.Instant
import kotlin.random.Random

@OptIn(ExperimentalCoroutinesApi::class)
@Config(application = Application::class)
@RunWith(RobolectricTestRunner::class)
class RecordingCoordinatorClaimTileTest {
    private val base = Instant.parse("2026-12-07T20:00:00Z")

    @Before fun setUp() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        ShadowAlarmManager.setAutoSchedule(false)
    }

    /** What a provider sees: connections open per host and the most ever open at once on each. */
    private class Provider {
        val open = mutableMapOf<String, Int>()
        val max = mutableMapOf<String, Int>()
        fun open(host: String) {
            val n = (open[host] ?: 0) + 1
            open[host] = n
            max[host] = maxOf(max[host] ?: 0, n)
        }
        fun close(host: String) {
            open[host] = ((open[host] ?: 0) - 1).coerceAtLeast(0)
        }
    }

    /** The grid's side of the contract: a picture is counted from its registration until it is released. */
    private class Tiles(private val provider: Provider) {
        private val list = mutableListOf<StreamUse>()
        fun current(): List<StreamUse> = list.toList()
        fun register(host: String, channelId: Long) {
            list += StreamUse(host, Use.MULTIVIEW, channelId)
            provider.open(host)
        }
        fun release(host: String, channelId: Long) {
            if (list.remove(StreamUse(host, Use.MULTIVIEW, channelId))) provider.close(host)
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
        private val scope: CoroutineScope,
    ) : RecordingRuns {
        private val running = MutableStateFlow<Map<Long, ActiveRecording>>(emptyMap())
        override val active: StateFlow<Map<Long, ActiveRecording>> = running.asStateFlow()
        override var runGate: suspend (id: Long, fromArchive: Boolean) -> Unit = { id, a -> begin(id, a) }
        val stopped = mutableListOf<Long>()
        var listingDelayMs = 0L

        override suspend fun begin(id: Long, fromArchive: Boolean) {
            if (running.value.containsKey(id)) return
            val r = db.recordDao().recording(id) ?: return
            val channel = db.channelDao().byKey(r.playlistId, r.channelKey) ?: return
            val host = providerHost(db.playlistDao().byId(r.playlistId)!!)
            provider.open(host)
            db.recordDao().updateRecording(r.copy(state = RecordingState.RECORDING, startedAt = clock()))
            val listed = ActiveRecording(id, channel.id, channel.id, host, "f.ts", "s", true)
            if (listingDelayMs > 0) {
                scope.launch {
                    delay(listingDelayMs)
                    running.update { it + (id to listed) }
                }
            } else {
                running.update { it + (id to listed) }
            }
        }

        override suspend fun stop(id: Long, reason: RecordingReason) {
            stopped += id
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

    private inner class Env(val test: TestScope, limitOne: Int, limitTwo: Int) {
        val context: Context = ApplicationProvider.getApplicationContext()
        val db: AppDatabase = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .setQueryCoroutineContext(StandardTestDispatcher(test.testScheduler))
            .build()
        val provider = Provider()
        val tiles = Tiles(provider)
        val clock: () -> Instant = { base.plusMillis(test.testScheduler.currentTime) }
        val playback = IdlePlayback()
        val runner = Runner(db, provider, clock, test.backgroundScope)
        val hostOf = mutableMapOf<Long, String>()
        val uses = StreamUses(playback, IdleCast(), runner, hostOfChannel = { hostOf[it] }, tiles = tiles::current)
        val hostOne = "h1.example.test"
        val hostTwo = "h2.example.test"
        var playlistOne = 0L
        var playlistTwo = 0L
        lateinit var a: ChannelEntity
        lateinit var b: ChannelEntity
        lateinit var c: ChannelEntity
        lateinit var other: ChannelEntity
        lateinit var coordinator: RecordingCoordinator
        var unlocked = false

        /** How long a picture takes to register: another decision may look meanwhile unless the lock is held. */
        var registerDelayMs = 0L
        private val limits = limitOne to limitTwo

        suspend fun setUp() {
            playlistOne = addPlaylist("http://$hostOne/list.m3u", limits.first)
            playlistTwo = addPlaylist("http://$hostTwo/list.m3u", limits.second)
            val one = db.insertChannels(channel(playlistOne, "a", 1, name = "A"), channel(playlistOne, "b", 2, name = "B"), channel(playlistOne, "c", 3, name = "C"))
            a = one.getValue("a")
            b = one.getValue("b")
            c = one.getValue("c")
            other = db.insertChannels(channel(playlistTwo, "o", 4, name = "O")).getValue("o")
            for (ch in listOf(a, b, c)) hostOf[ch.id] = hostOne
            hostOf[other.id] = hostTwo
            val platform = Platform()
            coordinator = RecordingCoordinator(
                runner, db, uses, playback, PreviewHold(), IdleCast(),
                evictIdle = {},
                clock = clock,
                scope = test.backgroundScope,
                service = platform,
                startLock = platform,
                isUnlocked = { unlocked },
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

        suspend fun claim(channel: ChannelEntity): TileClaim =
            coordinator.claimTile(channel) {
                if (registerDelayMs > 0) delay(registerDelayMs)
                tiles.register(hostOf.getValue(channel.id), channel.id)
            }

        suspend fun lock(channel: ChannelEntity) =
            db.channelPrefsDao().upsert(ChannelPrefsEntity(channel.playlistId, channel.key, locked = true))

        suspend fun startAlarm(id: Long) {
            val wait = row(id).window().from.toEpochMilli() - clock().toEpochMilli()
            test.backgroundScope.launch {
                delay(wait.coerceAtLeast(0))
                coordinator.onAlarm(AlarmAction.START, id)
            }
        }
    }

    private fun test(limitOne: Int = 1, limitTwo: Int = 1, body: suspend TestScope.(Env) -> Unit) = runTest {
        val e = Env(this, limitOne, limitTwo)
        try {
            e.setUp()
            body(e)
        } finally {
            e.db.close()
        }
    }

    @Test fun grantedUnderTheLimit() = test(limitOne = 2) { e ->
        assertEquals(TileClaim.Granted, e.claim(e.a))
        assertEquals(TileClaim.Granted, e.claim(e.b))
        assertEquals(2, e.provider.open.getValue(e.hostOne))
    }

    @Test fun refusedAtTheLimitWithTheMessageFacts() = test(limitOne = 1) { e ->
        assertEquals(TileClaim.Granted, e.claim(e.a))
        val refused = e.claim(e.b) as TileClaim.Refused
        assertEquals(GateResult.AtLimit(limit = 1, byRecordings = 0, byTiles = 1, learned = false, limitIsDefault = false), refused.reason)
        assertEquals(1, e.provider.open.getValue(e.hostOne))
    }

    @Test fun aRunningRecordingCountsAgainstATile() = test(limitOne = 1) { e ->
        val id = e.book(e.a)
        e.startAlarm(id)
        advanceTimeBy(30_000)
        runCurrent()
        val refused = e.claim(e.b) as TileClaim.Refused
        assertEquals(1, refused.reason.byRecordings)
        assertEquals(0, refused.reason.byTiles)
        assertTrue(e.provider.open.getValue(e.hostOne) <= 1)
    }

    @Test fun aReservedRecordingCountsAgainstATile() = test(limitOne = 1) { e ->
        e.runner.listingDelayMs = 60_000
        val id = e.book(e.a)
        e.startAlarm(id)
        advanceTimeBy(30_000)
        runCurrent()
        assertTrue(e.runner.active.value.isEmpty())
        val refused = e.claim(e.b) as TileClaim.Refused
        assertEquals(1, refused.reason.byRecordings)
    }

    @Test fun aRecordingHeldByAWarningCountsAgainstATile() = test(limitOne = 1) { e ->
        // The viewer's stream is what the warned recording will take: it holds the room already.
        e.playback.play(e.b)
        val id = e.book(e.a)
        e.coordinator.onAlarm(AlarmAction.PREPARE, id)
        runCurrent()
        assertTrue(e.coordinator.prompt.value is RecordPrompt.Warning)
        val refused = e.claim(e.c) as TileClaim.Refused
        assertEquals(1, refused.reason.byRecordings)
    }

    @Test fun claimNeverStopsOrPromptsAboutARecording() = test(limitOne = 1) { e ->
        val id = e.book(e.a)
        e.startAlarm(id)
        advanceTimeBy(30_000)
        runCurrent()
        assertTrue(e.claim(e.b) is TileClaim.Refused)
        assertNull(e.coordinator.prompt.value)
        assertTrue(e.runner.stopped.isEmpty())
        assertEquals(RecordingState.RECORDING, e.row(id).state)
    }

    @Test fun twoClaimsRacingForTheLastSlotGrantOne() = test(limitOne = 1) { e ->
        e.registerDelayMs = 50
        val first = async { e.claim(e.a) }
        val second = async { e.claim(e.b) }
        val results = listOf(first.await(), second.await())
        assertEquals(1, results.count { it == TileClaim.Granted })
        assertEquals(1, results.count { it is TileClaim.Refused })
        assertEquals(1, e.provider.max.getValue(e.hostOne))
    }

    @Test fun registerRunsInsideTheLockSoARecordingStartingNextSeesTheTile() = test(limitOne = 1) { e ->
        e.registerDelayMs = 5_000
        val claimed = async { e.claim(e.a) }
        runCurrent()
        val id = e.book(e.b, fromInMs = 0)
        e.coordinator.onAlarm(AlarmAction.START, id)
        advanceTimeBy(1_000)
        // The picture is still registering: the recording's decision waits for it.
        assertEquals(0, e.provider.max[e.hostOne] ?: 0)
        advanceTimeBy(10_000)
        assertEquals(TileClaim.Granted, claimed.await())
        runCurrent()
        // The decision came after the grant and counted the picture: it warns instead of opening a second connection.
        val prompt = e.coordinator.prompt.value
        assertTrue(prompt is RecordPrompt.Warning && prompt.stops == Use.MULTIVIEW)
        assertEquals(1, e.provider.max.getValue(e.hostOne))
    }

    @Test fun aLockedChannelIsNeverRegistered() = test(limitOne = 2) { e ->
        e.lock(e.a)
        assertEquals(TileClaim.Locked, e.claim(e.a))
        assertTrue(e.tiles.current().isEmpty())
        assertEquals(TileClaim.Granted, e.claim(e.b))
        assertEquals(1, e.tiles.current().size)
    }

    @Test fun anUnlockedSessionOpensALockedChannel() = test(limitOne = 2) { e ->
        e.lock(e.a)
        e.unlocked = true
        assertEquals(TileClaim.Granted, e.claim(e.a))
    }

    @Test fun aChannelLockedAfterTheEntityWasReadIsRefused() = test(limitOne = 2) { e ->
        val stale = e.a
        assertEquals(TileClaim.Granted, e.claim(e.b))
        e.lock(e.a)
        var registered = false
        assertEquals(TileClaim.Locked, e.coordinator.claimTile(stale) { registered = true })
        assertTrue(!registered)
    }

    @Test fun aStillHeldPlayerCountsAgainstTheLimit() = test(limitOne = 1) { e ->
        e.playback.play(e.b)
        val refused = e.claim(e.a) as TileClaim.Refused
        assertEquals(1, refused.reason.byOthers)
        assertTrue(e.tiles.current().isEmpty())
    }

    @Test fun aStillHeldPlayerAndATileFillTwoConnections() = test(limitOne = 2) { e ->
        e.playback.play(e.b)
        assertEquals(TileClaim.Granted, e.claim(e.a))
        assertTrue(e.claim(e.c) is TileClaim.Refused)
    }

    @Test fun aRefusedClaimLeavesThePendingPlayIntact() = test(limitOne = 1, limitTwo = 1) { e ->
        assertTrue(e.coordinator.beforeUserPlay(e.a))
        assertEquals(TileClaim.Granted, e.claim(e.other))
        // The grant forgot the play; play again, then a refused claim must keep it.
        assertTrue(e.coordinator.beforeUserPlay(e.a))
        assertTrue(e.claim(e.other) is TileClaim.Refused)
        val id = e.book(e.b, fromInMs = 0)
        e.coordinator.onAlarm(AlarmAction.START, id)
        runCurrent()
        val prompt = e.coordinator.prompt.value
        assertTrue(prompt is RecordPrompt.Warning && prompt.stops == Use.PLAYER)
    }

    @Test fun aStalePendingPlayDoesNotCountAsAPlayer() = test(limitOne = 1, limitTwo = 1) { e ->
        // A play the gate allowed a moment ago, on the first provider; the grid then replaces the player.
        assertTrue(e.coordinator.beforeUserPlay(e.a))
        assertEquals(TileClaim.Granted, e.claim(e.other))
        val id = e.book(e.b, fromInMs = 0)
        e.coordinator.onAlarm(AlarmAction.START, id)
        runCurrent()
        // No player holds the first provider any more, so the recording just starts.
        assertNull(e.coordinator.prompt.value)
        assertEquals(RecordingState.RECORDING, e.row(id).state)
        assertEquals(1, e.provider.max.getValue(e.hostOne))
    }

    @Test fun learnRefusalLowersTheHostsLimit() = test(limitOne = 3) { e ->
        assertEquals(TileClaim.Granted, e.claim(e.a))
        e.coordinator.learnRefusal(e.b)
        val refused = e.claim(e.b) as TileClaim.Refused
        assertEquals(1, refused.reason.limit)
        assertTrue(refused.reason.learned)
        // Another provider keeps its own limit.
        assertEquals(TileClaim.Granted, e.claim(e.other))
    }

    @Test fun learnedLimitIsTheNumberOfConnectionsThatWorked() = test(limitOne = 4) { e ->
        // The refused picture is claimed and registered first; the provider then refuses its connection.
        assertEquals(TileClaim.Granted, e.claim(e.a))
        assertEquals(TileClaim.Granted, e.claim(e.b))
        assertEquals(TileClaim.Granted, e.claim(e.c))
        e.coordinator.learnRefusal(e.c)
        e.tiles.release(e.hostOne, e.c.id)
        val refused = e.claim(e.c) as TileClaim.Refused
        assertEquals(2, refused.reason.limit)
    }

    @Test fun learningAfterTheReleaseGivesTheSameLimit() = test(limitOne = 4) { e ->
        assertEquals(TileClaim.Granted, e.claim(e.a))
        assertEquals(TileClaim.Granted, e.claim(e.b))
        assertEquals(TileClaim.Granted, e.claim(e.c))
        e.tiles.release(e.hostOne, e.c.id)
        e.coordinator.learnRefusal(e.c)
        assertEquals(2, (e.claim(e.c) as TileClaim.Refused).reason.limit)
    }

    @Test fun learnedLimitIsClearedWhenTheConnectionsAllowedChanges() = test(limitOne = 3) { e ->
        assertEquals(TileClaim.Granted, e.claim(e.a))
        e.coordinator.learnRefusal(e.b)
        assertTrue(e.claim(e.b) is TileClaim.Refused)
        e.db.playlistDao().setConnectionsAllowed(e.playlistOne, 4)
        assertEquals(TileClaim.Granted, e.claim(e.b))
    }

    @Test fun learnedLimitDoesNotSurviveALimitChangedAndChangedBack() = test(limitOne = 3) { e ->
        assertEquals(TileClaim.Granted, e.claim(e.a))
        runCurrent()
        e.coordinator.learnRefusal(e.b)
        e.db.playlistDao().setConnectionsAllowed(e.playlistOne, 4)
        runCurrent()
        e.db.playlistDao().setConnectionsAllowed(e.playlistOne, 3)
        runCurrent()
        assertEquals(TileClaim.Granted, e.claim(e.b))
    }

    @Test fun neverMoreThanTheLimitOpenAtOnce() = test(limitOne = 2, limitTwo = 1) { e ->
        // A recording already holds one of host one's two connections.
        val id = e.book(e.c)
        e.startAlarm(id)
        advanceTimeBy(30_000)
        runCurrent()
        val random = Random(7)
        val channels = listOf(e.a, e.b, e.other)
        repeat(300) {
            val ch = channels.random(random)
            val host = e.hostOf.getValue(ch.id)
            if (random.nextBoolean()) e.claim(ch) else e.tiles.release(host, ch.id)
            assertTrue(e.provider.max.getValue(e.hostOne) <= 2)
            assertTrue((e.provider.max[e.hostTwo] ?: 0) <= 1)
        }
        assertTrue("host one saw a picture", e.provider.max.getValue(e.hostOne) == 2)
    }

    @Test fun anUnknownPlaylistIsUnknownProvider() = test { e ->
        var registered = false
        val orphan = e.a.copy(playlistId = 9_999)
        assertEquals(TileClaim.UnknownProvider, e.coordinator.claimTile(orphan) { registered = true })
        assertTrue(!registered)
    }
}
