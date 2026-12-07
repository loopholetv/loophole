package io.github.loopholetv.multiview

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
import io.github.loopholetv.data.db.RecordingReason
import io.github.loopholetv.data.db.channel
import io.github.loopholetv.data.db.insertChannels
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.player.Playback
import io.github.loopholetv.player.PlaybackState
import io.github.loopholetv.player.PreviewHold
import io.github.loopholetv.record.ActiveRecording
import io.github.loopholetv.record.RecordingCoordinator
import io.github.loopholetv.record.RecordingRuns
import io.github.loopholetv.record.StreamUses
import io.github.loopholetv.record.providerHost
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

/** The grid on the real recording coordinator and the real stream count: what a provider sees never passes the limit. */
@OptIn(ExperimentalCoroutinesApi::class)
@Config(application = Application::class)
@RunWith(RobolectricTestRunner::class)
class MultiviewWithCoordinatorTest {

    private class IdlePlayback : Playback {
        override val player: Player get() = error("not used")
        override val state: StateFlow<PlaybackState> = MutableStateFlow(PlaybackState.Idle)
        override fun play(channel: ChannelEntity) = Unit
        override fun stop() = Unit
        override suspend fun endBuffer() {
            kotlinx.coroutines.yield()
        }
    }

    private class IdleCast : CastControls {
        override val state: StateFlow<CastState> = MutableStateFlow(CastState.Off)
        override fun startCasting() = Unit
        override fun stopCasting(reason: StopReason) = Unit
    }

    private class NoRuns : RecordingRuns {
        override val active: StateFlow<Map<Long, ActiveRecording>> = MutableStateFlow(emptyMap())
        override var runGate: suspend (id: Long, fromArchive: Boolean) -> Unit = { _, _ -> }
        override suspend fun begin(id: Long, fromArchive: Boolean) = Unit
        override suspend fun stop(id: Long, reason: RecordingReason) = Unit
        override suspend fun recover() = Unit
    }

    private fun run(limit: Int, body: suspend TestScope.(Setup) -> Unit) = runTest {
        val context: Context = ApplicationProvider.getApplicationContext()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .setQueryCoroutineContext(StandardTestDispatcher(testScheduler))
            .build()
        try {
            val playlist = db.playlistDao().insert(
                PlaylistEntity(
                    name = "p", type = PlaylistType.M3U, url = "http://p1.example.test/list.m3u", xtreamServer = null,
                    xtreamUser = null, xtreamPass = null, epgUrlsFromSource = "", manualEpgUrl = null,
                    lastRefreshedAt = null, lastError = null, connectionsAllowed = limit,
                ),
            )
            check(playlist == 1L) { "the fake resolver names the host of playlist 1" }
            val stored = db.insertChannels(
                channel(playlist, "a", 1, name = "A"), channel(playlist, "b", 2, name = "B"),
                channel(playlist, "c", 3, name = "C"), channel(playlist, "d", 4, name = "D"),
            )
            body(Setup(this, db, playlist, stored.values.sortedBy { it.number }, context))
        } finally {
            db.close()
        }
    }

    private class Setup(
        val test: TestScope,
        val db: AppDatabase,
        val playlist: Long,
        val channels: List<ChannelEntity>,
        context: Context,
    ) {
        val provider = CountingProvider()
        val resolver = FakeResolver()
        val host = resolver.hostOf(playlist)
        val controller: MultiviewController
        val coordinator: RecordingCoordinator
        val factory: FakeTilePlayerFactory

        init {
            lateinit var grid: MultiviewController
            val uses = StreamUses(
                IdlePlayback(), IdleCast(), NoRuns(),
                hostOfChannel = { channels.firstOrNull { c -> c.id == it }?.let { resolver.hostOf(it.playlistId) } },
                tiles = { grid.uses() },
            )
            coordinator = RecordingCoordinator(
                NoRuns(), db, uses, IdlePlayback(), PreviewHold(), IdleCast(),
                evictIdle = {}, clock = { Instant.parse("2026-12-07T20:00:00Z").plusMillis(test.testScheduler.currentTime) },
                scope = test.backgroundScope,
            )
            factory = FakeTilePlayerFactory(provider, test.backgroundScope)
            grid = MultiviewController(
                scope = test.backgroundScope,
                claims = CoordinatorClaims(coordinator),
                resolver = resolver,
                tileFactory = factory,
                decoderBudget = DecoderBudget(DecoderEnv(4, false, 256, 28, null)),
                playback = IdlePlayback(),
                channelOf = { id -> channels.firstOrNull { it.id == id } },
                hostOf = { resolver.hostOf(it.playlistId) },
                evictPlayerIdle = { kotlinx.coroutines.yield() },
                evictTileIdle = { kotlinx.coroutines.yield() },
                clockMs = { test.testScheduler.currentTime },
            )
            controller = grid
        }

        fun live(i: Int) = TileSource.Live(channels[i].id, playlist)
    }

    @Test fun theRealCountNeverLetsMoreThanTheLimitConnect() = run(limit = 2) { s ->
        s.provider.realLimit[s.host] = 2
        s.controller.open(s.channels[0])
        for (i in 1..3) s.controller.add(s.live(i))
        runCurrent()
        testScheduler.advanceTimeBy(60_000)
        runCurrent()
        assertEquals(2, s.controller.uses().size)
        assertTrue(s.provider.maxOf(s.host) <= 2)
        assertEquals(0, s.provider.refused[s.host] ?: 0)
        val statuses = s.controller.ui.value.tiles.map { it.status }
        assertEquals(listOf(TileStatus.Playing, TileStatus.Playing), statuses.take(2))
        for (refused in statuses.drop(2)) {
            assertEquals(TileStatus.Message(UiText.Plural(R.plurals.multiview_limit_reached, 2)), refused)
        }
        s.controller.releaseAll()
        assertEquals(0, s.provider.openNow(s.host))
    }

    @Test fun aRemovedPictureLeavesRoomForTheNextOneAtOnce() = run(limit = 1) { s ->
        s.provider.realLimit[s.host] = 1
        s.controller.open(s.channels[0])
        s.controller.add(s.live(1))
        runCurrent()
        assertTrue(s.controller.ui.value.tiles[1].status is TileStatus.Message)
        s.controller.replace(1, s.live(2))
        runCurrent()
        assertTrue(s.controller.ui.value.tiles[1].status is TileStatus.Message)
        s.controller.remove(0)
        s.controller.replace(0, s.live(3))
        runCurrent()
        assertEquals(TileStatus.Playing, s.controller.ui.value.tiles[0].status)
        assertEquals(1, s.provider.maxOf(s.host))
        assertEquals(0, s.provider.refused[s.host] ?: 0)
    }

    @Test fun twoAddsAtOnceOnAOneConnectionAccountOpenOne() = run(limit = 1) { s ->
        s.provider.realLimit[s.host] = 1
        s.controller.open(s.channels[0])
        runCurrent()
        s.controller.remove(0)
        s.controller.open(s.channels[1])
        s.controller.add(s.live(2))
        s.controller.add(s.live(3))
        runCurrent()
        assertEquals(1, s.controller.uses().size)
        assertEquals(1, s.provider.maxOf(s.host))
        assertEquals(0, s.provider.refused[s.host] ?: 0)
        assertEquals(s.host, providerHost(s.db.playlistDao().byId(s.playlist)!!))
    }

    @Test fun aRefusalLearnsOnlyWhatWorkedNotWhatWasQueued() = run(limit = 3) { s ->
        s.provider.realLimit[s.host] = 1
        s.controller.open(s.channels[0])
        s.controller.add(s.live(1))
        s.controller.add(s.live(2))
        runCurrent()
        testScheduler.advanceTimeBy(60_000)
        runCurrent()
        s.controller.add(s.live(3))
        runCurrent()
        // The next add is told the real limit of one at once.
        assertEquals(
            TileStatus.Message(UiText.Plural(R.plurals.multiview_limit_reached, 1)),
            s.controller.ui.value.tiles[3].status,
        )
    }
}
