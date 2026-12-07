package io.github.loopholetv.multiview

import android.app.Application
import io.github.loopholetv.R
import io.github.loopholetv.i18n.UiText
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@Config(application = Application::class)
@RunWith(RobolectricTestRunner::class)
class CloseOneTileTest {

    private fun rig(
        count: Int,
        limit: Int = 4,
        otherHostFrom: Long = Long.MAX_VALUE,
        body: suspend TestScope.(GridRig) -> Unit,
    ) = runTest {
        val r = GridRig(this, limit = limit, otherHostFrom = otherHostFrom)
        r.enter(count)
        body(r)
    }

    private val closed = TileStatus.Closed(UiText.Res(R.string.multiview_closed_for_recording))

    @Test fun theLastAddedTileWithoutSoundCloses() = rig(3) { r ->
        assertTrue(r.controller.closeOneLiveTileOn(r.host))
        assertEquals(listOf(TileStatus.Playing, TileStatus.Playing, closed), r.statuses)
    }

    @Test fun lastAddedMeansAddedLastNotShownLast() = rig(3) { r ->
        r.controller.focus(0)
        r.controller.replace(0, r.live(4))
        advance(1_000)
        // The new picture took the first cell and the sound; the last one added without sound is the third.
        assertTrue(r.controller.closeOneLiveTileOn(r.host))
        assertEquals(listOf(TileStatus.Playing, TileStatus.Playing, closed), r.statuses)
    }

    @Test fun ifOnlyTheSoundTileIsOnTheHostItCloses() = rig(1) { r ->
        assertEquals(0, r.controller.ui.value.soundTile)
        assertTrue(r.controller.closeOneLiveTileOn(r.host))
        assertEquals(listOf<TileStatus>(closed), r.statuses)
    }

    @Test fun theSoundTileClosesWhenEveryTileOnTheHostHasSoundOrIsTheOnlyOne() = rig(2, otherHostFrom = 2) { r ->
        // Picture 1 (sound) is the only one on the first host; picture 2 is on another host.
        assertTrue(r.controller.closeOneLiveTileOn(r.host))
        assertEquals(closed, r.statuses[0])
        assertEquals(TileStatus.Playing, r.statuses[1])
    }

    @Test fun onlyTilesOnTheRecordingsHostAreCandidates() = rig(4, otherHostFrom = 3) { r ->
        val otherHost = r.resolver.hostOf(2)
        assertTrue(r.controller.closeOneLiveTileOn(otherHost))
        assertEquals(listOf(TileStatus.Playing, TileStatus.Playing, TileStatus.Playing, closed), r.statuses)
        assertEquals(2, r.provider.openNow(r.host))
        assertEquals(1, r.provider.openNow(otherHost))
    }

    @Test fun aHostWithNoLiveTileClosesNothing() = rig(2) { r ->
        assertFalse(r.controller.closeOneLiveTileOn(r.resolver.hostOf(2)))
        assertEquals(listOf(TileStatus.Playing, TileStatus.Playing), r.statuses)
    }

    @Test fun aRefusedOrRecordingPictureIsNeverChosen() = rig(1, limit = 1) { r ->
        r.controller.add(r.live(2))
        r.addRecording(9)
        advance(1_000)
        assertTrue(r.statuses[1] is TileStatus.Message)
        assertTrue(r.controller.closeOneLiveTileOn(r.host))
        // The only live tile holding the host is the first one.
        assertEquals(closed, r.statuses[0])
        assertTrue(r.statuses[1] is TileStatus.Message)
        assertTrue(r.controller.ui.value.tiles[2].recording)
    }

    @Test fun theConnectionIsClosedWhenTheCallReturnsAndTheGridKeepsRunning() = rig(3, limit = 3) { r ->
        assertEquals(3, r.provider.openNow(r.host))
        assertTrue(r.controller.closeOneLiveTileOn(r.host))
        assertEquals(2, r.provider.openNow(r.host))
        assertEquals(2, r.controller.uses().size)
        assertEquals(3, r.controller.ui.value.tiles.size)
        assertTrue("evicted", r.events.last() == "evictTile")
    }

    @Test fun aClosedTileHoldsNoDecoderAndTheSoundMovesOn() = rig(2) { r ->
        r.controller.focus(0)
        assertTrue(r.controller.closeOneLiveTileOn(r.host))
        // The tile without sound closed; the sound stays where it was.
        assertEquals(0, r.controller.ui.value.soundTile)
        assertEquals(1, r.factory.live.size)
        assertTrue(r.controller.closeOneLiveTileOn(r.host))
        assertEquals(0, r.factory.live.size)
        assertEquals(null, r.controller.ui.value.soundTile)
    }

    @Test fun aClosedTileKeepsItsNameForTheStripButNeverInAMessage() = rig(2) { r ->
        r.controller.closeOneLiveTileOn(r.host)
        val tile = r.controller.ui.value.tiles[1]
        assertEquals(UiText.Raw("Name 2"), tile.name)
        assertEquals(closed, tile.status)
    }

    private fun queued(limit: Int, body: suspend TestScope.(GridRig) -> Unit) = runTest {
        val r = GridRig(this, limit = limit)
        // The first picture hangs, so the second is claimed and waiting its turn when it is closed.
        r.factory.script.add(Outcome.Hang)
        r.controller.open(r.channels.getValue(1))
        r.controller.add(r.live(2))
        runCurrent()
        body(r)
    }

    @Test fun aQueuedTileClosedForARecordingNeverOpensAfterwards() = queued(limit = 2) { r ->
        assertEquals(2, r.controller.uses().size)
        assertTrue(r.controller.closeOneLiveTileOn(r.host))
        assertEquals(1, r.controller.uses().size)
        advance(120_000)
        assertFalse(2L in r.resolver.resolvedChannels)
        assertEquals(closed, r.statuses[1])
        assertTrue(r.provider.maxOf(r.host) <= 1)
    }

    @Test fun aQueuedTileClosedForARecordingNeverOpensAtLimitThree() = queued(limit = 3) { r ->
        r.controller.add(r.live(3))
        runCurrent()
        assertTrue(r.controller.closeOneLiveTileOn(r.host))
        advance(120_000)
        assertFalse(3L in r.resolver.resolvedChannels)
        assertEquals(closed, r.statuses[2])
        assertTrue(r.provider.maxOf(r.host) <= 2)
    }

    @Test fun releaseAllWithNoPicturesDoesNotSuspend() = rig(2) { r ->
        r.controller.releaseAll()
        val again = async(start = CoroutineStart.UNDISPATCHED) { r.controller.releaseAll() }
        assertTrue(again.isCompleted)
    }

    @Test fun aClosedTileIsNotReopenedAfterFullScreen() = rig(2) { r ->
        assertTrue(r.controller.closeOneLiveTileOn(r.host))
        val before = r.resolver.resolvedChannels.count { it == 2L }
        r.controller.releaseAll()
        r.controller.reopenAll()
        advance(10_000)
        assertEquals(before, r.resolver.resolvedChannels.count { it == 2L })
        assertEquals(1, r.controller.ui.value.tiles.size)
    }
}
