package io.github.loopholetv.multiview

import android.app.Application
import androidx.media3.common.Player
import io.github.loopholetv.R
import io.github.loopholetv.data.db.ChannelEntity
import io.github.loopholetv.data.db.channel
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.player.Playback
import io.github.loopholetv.player.PlaybackState
import io.github.loopholetv.record.TileClaim
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.yield
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Moves virtual time on and runs everything due by then, including what is due exactly at its end. */
private suspend fun TestScope.tick(ms: Long) {
    testScheduler.advanceTimeBy(ms)
    testScheduler.runCurrent()
}

@OptIn(ExperimentalCoroutinesApi::class)
@Config(application = Application::class)
@RunWith(RobolectricTestRunner::class)
class MultiviewControllerTest {

    private class RecordingPlayback(private val events: MutableList<String>) : Playback {
        override val player: Player get() = error("not used")
        override val state: StateFlow<PlaybackState> = MutableStateFlow(PlaybackState.Idle)
        var plays = 0
        override fun play(channel: ChannelEntity) {
            plays++
        }

        override fun stop() {
            events += "stop"
        }

        override suspend fun endBuffer() {
            yield()
            events += "endBuffer"
        }
    }

    private fun ch(id: Long, playlist: Long = 1): ChannelEntity = channel(playlist, "k$id", id.toInt(), name = "Name $id").copy(id = id)

    private inner class Rig(val test: TestScope, cap: Int = 4) {
        val events = mutableListOf<String>()
        val provider = CountingProvider()
        val resolver = FakeResolver()
        val factory = FakeTilePlayerFactory(provider, test.backgroundScope, events = events)
        val claims = TestClaims(hostOf = { resolver.hostOf(it.playlistId) }, events = events)
        val playback = RecordingPlayback(events)
        val channels = (1L..8L).associateWith { ch(it, if (it > 4) 2 else 1) }
        val decoders = DecoderBudget(DecoderEnv(maxInstancesForMime = cap, lowRam = false, heapClassMb = 256, api = 28, coversFullHd30 = null))
        val host1 = resolver.hostOf(1)
        val host2 = resolver.hostOf(2)
        val controller = MultiviewController(
            scope = test.backgroundScope,
            claims = claims,
            resolver = resolver,
            tileFactory = factory,
            decoderBudget = decoders,
            playback = playback,
            channelOf = { channels[it] },
            hostOf = { resolver.hostOf(it.playlistId) },
            evictPlayerIdle = {
                yield()
                events += "evictPlayer"
            },
            evictTileIdle = {
                yield()
                events += "evictTile"
            },
            clockMs = { test.testScheduler.currentTime },
        ).also { claims.uses = it::uses }

        init {
            claims.limit[host1] = 1
            claims.limit[host2] = 1
        }

        fun live(id: Long) = TileSource.Live(id, channels.getValue(id).playlistId)

        val statuses: List<TileStatus> get() = controller.ui.value.tiles.map { it.status }
    }

    private fun rig(cap: Int = 4, body: suspend TestScope.(Rig) -> Unit) = runTest { body(Rig(this, cap)) }

    @Test fun openStopsThePlayerBeforeTheFirstTile() = rig { r ->
        r.controller.open(r.channels.getValue(1))
        runCurrent()
        val order = r.events.filter { it in setOf("stop", "endBuffer", "evictPlayer", "claim", "open") }
        assertEquals(listOf("stop", "endBuffer", "evictPlayer", "claim", "open"), order)
    }

    @Test fun theFirstGridIsOnePictureAndAnAddTile() = rig { r ->
        r.controller.open(r.channels.getValue(1))
        runCurrent()
        val ui = r.controller.ui.value
        assertEquals(1, ui.tiles.size)
        assertEquals(r.live(1), ui.tiles.single().source)
        assertEquals(TileStatus.Playing, ui.tiles.single().status)
        // Room for another picture, which is when the add tile shows.
        assertTrue(ui.tiles.size < ui.maxPictures)
        assertTrue(r.controller.playing.value)
        assertEquals(0, r.playback.plays)
    }

    @Test fun tilesOpenOneAtATime() = rig { r ->
        r.claims.limit[r.host1] = 2
        r.factory.default = Outcome.Hang
        r.controller.open(r.channels.getValue(1))
        r.controller.add(r.live(2))
        runCurrent()
        assertEquals(1, r.factory.players.size)
        tick(Tile.SETTLE_AFTER_MS - 1)
        assertEquals(1, r.factory.players.size)
        tick(1)
        assertEquals(2, r.factory.players.size)
    }

    @Test fun theNextTileOpensAtOnceWhenThePreviousIsReady() = rig { r ->
        r.claims.limit[r.host1] = 2
        r.controller.open(r.channels.getValue(1))
        r.controller.add(r.live(2))
        runCurrent()
        assertEquals(2, r.factory.players.size)
        assertEquals(listOf(TileStatus.Playing, TileStatus.Playing), r.statuses)
    }

    @Test fun theNextTileOpensWhenThePreviousFailed() = rig { r ->
        r.claims.limit[r.host1] = 2
        r.factory.script += Outcome.Fail(refusalError(404))
        r.controller.open(r.channels.getValue(1))
        r.controller.add(r.live(2))
        runCurrent()
        assertEquals(2, r.factory.players.size)
        assertTrue(r.statuses[0] is TileStatus.Message)
        assertEquals(TileStatus.Playing, r.statuses[1])
    }

    @Test fun neverMoreThanTheLimitOpenAtOnce() = rig { r ->
        for (limit in 1..2) {
            val one = Rig(this)
            one.claims.limit[one.host1] = limit
            one.provider.realLimit[one.host1] = limit
            one.controller.open(one.channels.getValue(1))
            for (id in 2L..4L) one.controller.add(one.live(id))
            tick(60_000)
            assertTrue("limit $limit", one.provider.maxOf(one.host1) <= limit)
            assertEquals(limit, one.controller.uses().size)
            assertEquals(0, one.provider.refused[one.host1] ?: 0)
            one.controller.releaseAll()
            assertEquals(0, one.provider.openNow(one.host1))
        }
    }

    @Test fun aTileThatWouldPassTheLimitIsNotOpenedAndSaysSo() = rig { r ->
        r.controller.open(r.channels.getValue(1))
        r.controller.add(r.live(2))
        runCurrent()
        val refused = r.controller.ui.value.tiles[1]
        assertEquals(
            TileStatus.Message(UiText.Plural(R.plurals.multiview_limit_reached, 1)),
            refused.status,
        )
        assertEquals(1, r.provider.totalOpens)
        assertEquals(1, r.factory.players.size)
    }

    @Test fun aRefusedTileHoldsNoConnectionAndNoDecoder() = rig { r ->
        r.controller.open(r.channels.getValue(1))
        r.controller.add(r.live(2))
        runCurrent()
        assertEquals(1, r.controller.uses().size)
        assertEquals(1, r.provider.openNow(r.host1))
        assertEquals(1, r.factory.live.size)
        assertEquals(r.channels.getValue(1).id, r.controller.uses().single().channelId)
    }

    @Test fun defaultLimitShowsTheSettingsHint() = rig { r ->
        r.claims.limitIsDefault = true
        r.controller.open(r.channels.getValue(1))
        r.controller.add(r.live(2))
        runCurrent()
        val message = r.controller.ui.value.tiles[1].status as TileStatus.Message
        assertEquals(listOf<UiText>(UiText.Res(R.string.multiview_limit_default_hint)), message.details)
    }

    @Test fun anOwnLimitHasNoHint() = rig { r ->
        r.claims.limitIsDefault = false
        r.controller.open(r.channels.getValue(1))
        r.controller.add(r.live(2))
        runCurrent()
        assertTrue((r.controller.ui.value.tiles[1].status as TileStatus.Message).details.isEmpty())
    }

    @Test fun recordingsHoldingPartShowTheRecordingLine() = rig { r ->
        r.claims.limit[r.host1] = 2
        r.claims.recordings[r.host1] = 1
        r.controller.open(r.channels.getValue(1))
        r.controller.add(r.live(2))
        runCurrent()
        val message = r.controller.ui.value.tiles[1].status as TileStatus.Message
        assertEquals(UiText.Plural(R.plurals.multiview_limit_reached, 2), message.text)
        assertEquals(listOf<UiText>(UiText.Plural(R.plurals.multiview_limit_recordings, 1)), message.details)
    }

    @Test fun aProviderRefusalLearnsTheHostsLimitAndTheNextAddSaysItAtOnce() = rig { r ->
        r.claims.limit[r.host1] = 2
        r.provider.realLimit[r.host1] = 1
        r.controller.open(r.channels.getValue(1))
        r.controller.add(r.live(2))
        tick(60_000)
        assertEquals(TileStatus.Message(UiText.Res(R.string.multiview_provider_refused)), r.statuses[1])
        assertEquals(1, r.claims.learnCalls)
        assertEquals(1, r.claims.learned.getValue(r.host1))
        val opensBefore = r.provider.opensOf(r.host1)
        r.controller.add(r.live(3))
        tick(60_000)
        assertEquals(TileStatus.Message(UiText.Plural(R.plurals.multiview_limit_reached, 1)), r.statuses[2])
        assertEquals(opensBefore, r.provider.opensOf(r.host1))
        assertEquals(1, r.provider.maxOf(r.host1))
    }

    @Test fun severalHostsHaveSeparateCounts() = rig { r ->
        r.provider.realLimit[r.host1] = 1
        r.provider.realLimit[r.host2] = 1
        r.controller.open(r.channels.getValue(1))
        r.controller.add(r.live(5))
        runCurrent()
        assertEquals(listOf(TileStatus.Playing, TileStatus.Playing), r.statuses)
        assertEquals(1, r.provider.maxOf(r.host1))
        assertEquals(1, r.provider.maxOf(r.host2))
    }

    @Test fun removeFreesTheConnectionAtOnce() = rig { r ->
        r.controller.open(r.channels.getValue(1))
        r.controller.add(r.live(5))
        runCurrent()
        r.controller.remove(0)
        // Before anything else runs: the host's room is free for the next claim.
        assertEquals(0, r.provider.openNow(r.host1))
        assertTrue(r.controller.uses().none { it.channelId == 1L })
        assertEquals(TileClaim.Granted, r.claims.claimTile(r.channels.getValue(2)) {})
    }

    @Test fun replaceReleasesTheOldFirstAndKeepsTheCell() = rig { r ->
        r.controller.open(r.channels.getValue(1))
        r.controller.add(r.live(5))
        runCurrent()
        r.controller.replace(0, r.live(2))
        runCurrent()
        // One connection on that host: the new picture could only be granted after the old one let go.
        assertEquals(r.live(2), r.controller.ui.value.tiles[0].source)
        assertEquals(r.live(5), r.controller.ui.value.tiles[1].source)
        assertEquals(TileStatus.Playing, r.statuses[0])
        assertEquals(1, r.provider.maxOf(r.host1))
        assertEquals(2, r.provider.opensOf(r.host1))
        assertEquals(1, r.provider.closes.getValue(r.host1))
    }

    @Test fun theSameChannelCannotBeAddedTwice() = rig { r ->
        r.claims.limit[r.host1] = 2
        r.controller.open(r.channels.getValue(1))
        r.controller.add(r.live(1))
        r.controller.add(r.live(2))
        r.controller.add(r.live(2))
        runCurrent()
        assertEquals(2, r.controller.ui.value.tiles.size)
        assertEquals(2, r.claims.claims)
        r.controller.replace(0, r.live(2))
        assertEquals(r.live(1), r.controller.ui.value.tiles[0].source)
    }

    @Test fun neverMoreThanFourPictures() = rig { r ->
        r.claims.limit[r.host1] = 8
        r.controller.open(r.channels.getValue(1))
        for (id in 2L..8L) r.controller.add(r.live(id))
        runCurrent()
        assertEquals(4, r.controller.ui.value.tiles.size)
    }

    @Test fun theDecoderCapStopsAdding() = rig(cap = 2) { r ->
        r.claims.limit[r.host1] = 8
        r.controller.open(r.channels.getValue(1))
        r.controller.add(r.live(2))
        r.controller.add(r.live(3))
        runCurrent()
        assertEquals(2, r.controller.ui.value.tiles.size)
        assertEquals(2, r.controller.ui.value.maxPictures)
    }

    @Test fun releaseAllWaitsForEveryPlayerAndEvictsIdleConnections() = rig { r ->
        r.controller.open(r.channels.getValue(1))
        r.controller.add(r.live(5))
        runCurrent()
        r.events.clear()
        r.controller.releaseAll()
        assertTrue(r.factory.players.all { it.released })
        assertEquals(0, r.provider.openNow(r.host1))
        assertEquals(0, r.provider.openNow(r.host2))
        assertEquals("evictTile", r.events.last())
        assertTrue(r.controller.uses().isEmpty())
        assertTrue(r.controller.ui.value.tiles.isEmpty())
        assertFalse(r.controller.playing.value)
        // Safe to call again.
        r.controller.releaseAll()
        assertEquals(2, r.provider.closes.values.sum())
    }

    @Test fun enterLeaveEnterQuicklyLeavesOneSetOfPlayers() = rig { r ->
        r.controller.open(r.channels.getValue(1))
        r.controller.releaseAll()
        r.controller.open(r.channels.getValue(2))
        runCurrent()
        tick(60_000)
        assertEquals(1, r.factory.live.size)
        assertEquals(1, r.provider.openNow(r.host1))
        assertEquals(1, r.provider.maxOf(r.host1))
        assertEquals(listOf(2L), r.controller.uses().map { it.channelId })
        assertEquals(1, r.controller.ui.value.tiles.size)
    }

    @Test fun enterLeaveEnterAfterTheFirstPlayedAlsoLeavesOneSet() = rig { r ->
        r.controller.open(r.channels.getValue(1))
        runCurrent()
        r.controller.releaseAll()
        r.controller.open(r.channels.getValue(2))
        runCurrent()
        assertEquals(1, r.factory.live.size)
        assertEquals(1, r.provider.maxOf(r.host1))
        assertEquals(2, r.provider.opensOf(r.host1))
    }

    @Test fun leavingWhileEnteringDropsTheEntry() = rig { r ->
        r.controller.open(r.channels.getValue(1))
        r.controller.forget()
        runCurrent()
        assertTrue(r.controller.ui.value.tiles.isEmpty())
        assertEquals(0, r.provider.totalOpens)
    }

    @Test fun aTileRemovedWhileItsClaimIsPendingOpensNothing() = rig { r ->
        r.claims.claimDelayMs = 100
        r.controller.open(r.channels.getValue(1))
        runCurrent()
        r.controller.remove(0)
        tick(1_000)
        assertEquals(0, r.provider.totalOpens)
        assertTrue(r.controller.uses().isEmpty())
        assertTrue(r.factory.players.isEmpty())
    }

    @Test fun removingTheLastPictureLeavesMultiview() = rig { r ->
        r.controller.open(r.channels.getValue(1))
        runCurrent()
        r.controller.remove(0)
        assertTrue(r.controller.ui.value.tiles.isEmpty())
        assertFalse(r.controller.playing.value)
        assertEquals(0, r.provider.openNow(r.host1))
    }

    @Test fun aLockedChannelIsNotOpenedAndShowsNoName() = rig { r ->
        r.claims.locked += 1
        r.controller.open(r.channels.getValue(1))
        runCurrent()
        // The coordinator's own answer drops the picture and says so with a fixed text, as the grid's check does.
        assertTrue(r.controller.ui.value.tiles.isEmpty())
        assertEquals(UiText.Res(R.string.multiview_locked_closed), r.controller.ui.value.notice)
        assertEquals(0, r.provider.totalOpens)
        assertTrue(r.factory.players.isEmpty())
        assertTrue(r.controller.uses().isEmpty())
    }

    @Test fun aProviderWeCannotNameOpensWithoutACount() = rig { r ->
        r.claims.unknown += 1
        r.controller.open(r.channels.getValue(1))
        runCurrent()
        assertEquals(TileStatus.Playing, r.statuses.single())
        assertTrue(r.controller.uses().isEmpty())
    }

    @Test fun aThrowingPlayerFactoryFailsOneTileAndFreesItsSlot() = rig { r ->
        r.claims.limit[r.host1] = 2
        r.controller.open(r.channels.getValue(1))
        runCurrent()
        r.factory.createFails = IllegalStateException("no decoder")
        r.controller.add(r.live(2))
        tick(10_000)
        assertEquals(TileStatus.Playing, r.statuses[0])
        assertEquals(TileStatus.Message(UiText.Res(R.string.multiview_error_cant_open)), r.statuses[1])
        assertEquals(listOf(1L), r.controller.uses().map { it.channelId })
        assertEquals(1, r.provider.openNow(r.host1))
    }

    @Test fun aLookupThatThrowsAfterTheClaimFreesTheSlot() = rig { r ->
        r.claims.limit[r.host1] = 2
        r.controller.open(r.channels.getValue(1))
        runCurrent()
        r.factory.openFails = IllegalStateException("bad")
        r.controller.add(r.live(2))
        tick(10_000)
        assertEquals(listOf(1L), r.controller.uses().map { it.channelId })
        assertTrue(r.statuses[1] is TileStatus.Message)
        assertEquals(1, r.provider.openNow(r.host1))
    }

    @Test fun aThrowingLearnRefusalLeavesTheGridRunning() = rig { r ->
        r.claims.limit[r.host1] = 2
        r.claims.learnFails = IllegalStateException("db")
        r.provider.realLimit[r.host1] = 1
        r.controller.open(r.channels.getValue(1))
        r.controller.add(r.live(2))
        tick(60_000)
        assertEquals(1, r.claims.learnCalls)
        assertEquals(TileStatus.Playing, r.statuses[0])
        assertEquals(1, r.controller.uses().size)
    }

    @Test fun aStuckTileLetsGoOfItsSlotForAnother() = rig { r ->
        r.factory.default = Outcome.Hang
        r.controller.open(r.channels.getValue(1))
        tick(120_000)
        assertEquals(TileStatus.Message(UiText.Res(R.string.multiview_picture_not_started)), r.statuses[0])
        assertTrue(r.controller.uses().isEmpty())
        assertEquals(0, r.provider.openNow(r.host1))
        r.factory.default = Outcome.Ready
        r.controller.add(r.live(2))
        tick(1_000)
        assertEquals(TileStatus.Playing, r.statuses[1])
        assertEquals(listOf(2L), r.controller.uses().map { it.channelId })
        assertEquals(1, r.provider.maxOf(r.host1))
    }

    @Test fun learningLeavesOutPicturesStillQueued() = rig { r ->
        r.claims.limit[r.host1] = 3
        r.provider.realLimit[r.host1] = 1
        r.controller.open(r.channels.getValue(1))
        r.controller.add(r.live(2))
        r.controller.add(r.live(3))
        tick(60_000)
        // The second picture was refused while the third waited behind it: only the first one worked.
        assertEquals(1, r.claims.learned.getValue(r.host1))
    }

    @Test fun theStripShowsTheChannelNameOnlyOutsideMessages() = rig { r ->
        r.controller.open(r.channels.getValue(1))
        r.controller.add(r.live(2))
        runCurrent()
        val tiles = r.controller.ui.value.tiles
        assertEquals(UiText.Raw("Name 1"), tiles[0].name)
        val message = tiles[1].status as TileStatus.Message
        assertFalse(message.text.toString().contains("Name"))
        assertTrue(message.details.none { it.toString().contains("Name") })
    }

    @Test fun noTileWritesHistoryOrPreviousChannel() = rig { r ->
        r.claims.limit[r.host1] = 2
        r.controller.open(r.channels.getValue(1))
        r.controller.add(r.live(2))
        tick(60_000)
        r.controller.remove(1)
        r.controller.releaseAll()
        // The grid reaches the player only to stop it on entry; it never plays a channel through it.
        assertEquals(0, r.playback.plays)
        assertEquals(1, r.events.count { it == "stop" })
    }

    @Test fun uiAndTilesPrintNoNamesOrAddresses() = rig { r ->
        r.resolver.marker = "addressmarker"
        r.controller.open(r.channels.getValue(1))
        runCurrent()
        val text = r.controller.ui.value.toString() + r.controller.ui.value.tiles.joinToString()
        assertFalse(text.contains("addressmarker"))
        assertFalse(text.contains("Name 1"))
    }
}
