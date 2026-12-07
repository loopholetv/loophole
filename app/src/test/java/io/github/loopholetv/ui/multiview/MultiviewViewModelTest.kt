package io.github.loopholetv.ui.multiview

import android.app.Application
import io.github.loopholetv.data.db.ChannelScope
import io.github.loopholetv.multiview.GridRig
import io.github.loopholetv.multiview.TileSource
import io.github.loopholetv.multiview.TileStatus
import io.github.loopholetv.multiview.advance
import io.github.loopholetv.multiview.recordingInfo
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@Config(application = Application::class)
@RunWith(RobolectricTestRunner::class)
class MultiviewViewModelTest {

    private class Rig(val test: TestScope, cap: Int = 4, limit: Int = 4) {
        val grid = GridRig(test, cap, limit)
        val vm = MultiviewViewModel(
            grid = grid.controller,
            channelOf = { grid.channels[it] },
            enteringChannelId = 1,
            scope = ChannelScope.All,
            viewScope = test.backgroundScope,
        )
        val exits = mutableListOf<MultiviewExit>()
        val modes = mutableListOf<Pair<GridMode, Int>>()

        init {
            test.backgroundScope.launch { vm.exits.collect { exits += it } }
            test.backgroundScope.launch { vm.mode.collect { modes += it to grid.provider.openNow(grid.host) } }
        }

        /** Enters with channel 1 and adds channels up to [count], through the picker as a person would. */
        fun enter(count: Int) {
            vm.start()
            test.testScheduler.runCurrent()
            for (id in 2L..count.toLong()) {
                vm.onOk(null)
                vm.pick(grid.live(id))
                test.testScheduler.runCurrent()
            }
        }

        fun idle() = test.testScheduler.runCurrent()
    }

    @Test fun entryStopsThePlayerFirst() = runTest {
        val r = Rig(this)
        r.vm.start()
        r.idle()
        val e = r.grid.events
        assertTrue(e.indexOf("stop") >= 0)
        assertTrue(e.indexOf("endBuffer") > e.indexOf("stop"))
        assertTrue(e.indexOf("evictPlayer") > e.indexOf("endBuffer"))
        assertTrue(e.indexOf("claim") > e.indexOf("evictPlayer"))
        assertEquals(1, r.grid.controller.ui.value.tiles.size)
    }

    @Test fun startingTwiceEntersOnce() = runTest {
        val r = Rig(this)
        r.vm.start()
        r.vm.start()
        r.idle()
        assertEquals(1, r.grid.events.count { it == "stop" })
        assertEquals(1, r.grid.controller.ui.value.tiles.size)
    }

    @Test fun okOnALivePictureReleasesAllTilesThenOpensItFullScreen() = runTest {
        val r = Rig(this)
        r.enter(3)
        r.vm.onOk(1)
        r.idle()
        val full = r.vm.mode.value as GridMode.FullLive
        assertEquals(2L, full.channelId)
        // The mode changed only once every picture had let go of its connection.
        val atFullScreen = r.modes.single { it.first is GridMode.FullLive }
        assertEquals(0, atFullScreen.second)
        assertEquals(0, r.grid.provider.openNow(r.grid.host))
        assertTrue(r.grid.events.contains("evictTile"))
        // Emptying the grid for the full-screen picture is not leaving.
        assertTrue(r.exits.isEmpty())
    }

    @Test fun okOnARecordingSavesItsPositionThenOpensTheRecordingPlayer() = runTest {
        val r = Rig(this)
        r.vm.start()
        r.idle()
        r.grid.addRecording(7, recordingInfo(positionMs = 5_000))
        r.vm.onOk(1)
        r.idle()
        assertEquals(GridMode.FullRecording(7), r.vm.mode.value)
        assertEquals(listOf(7L), r.grid.recordings.saved.map { it.first })
        assertEquals(0, r.grid.provider.openNow(r.grid.host))
        // Back returns to the grid with both pictures.
        r.vm.fullScreenBack()
        r.idle()
        assertEquals(listOf(r.grid.live(1), TileSource.Recording(7)), r.grid.controller.ui.value.tiles.map { it.source })
        assertEquals(1, r.grid.controller.ui.value.focus)
    }

    @Test fun backFromFullScreenReopensThePicturesOneAfterAnotherWithThePictureFocused() = runTest {
        val r = Rig(this, limit = 3)
        r.enter(3)
        r.vm.onOk(1)
        r.idle()
        r.grid.events.clear()
        r.vm.fullScreenBack()
        r.idle()
        assertEquals(GridMode.Grid, r.vm.mode.value)
        val ui = r.grid.controller.ui.value
        assertEquals(listOf(1L, 2L, 3L), ui.tiles.map { (it.source as TileSource.Live).channelId })
        assertEquals(1, ui.focus)
        assertEquals(1, ui.soundTile)
        assertTrue(r.grid.statuses.all { it == TileStatus.Playing })
        assertTrue(r.grid.provider.maxOf(r.grid.host) <= 3)
        assertTrue(r.exits.isEmpty())
    }

    @Test fun fullScreenConnectionIsReleasedBeforeTilesReopen() = runTest {
        val r = Rig(this, limit = 1)
        r.vm.start()
        r.idle()
        r.vm.onOk(0)
        r.idle()
        r.grid.events.clear()
        // The full-screen player holds the one connection while it shows.
        assertTrue(r.grid.provider.open(r.grid.host))
        r.vm.fullScreenBack()
        r.grid.provider.close(r.grid.host) // what the player's stop does before the grid claims
        r.idle()
        val e = r.grid.events
        assertTrue(e.indexOf("stop") in 0 until e.indexOf("claim"))
        assertTrue(e.indexOf("evictPlayer") in 0 until e.indexOf("claim"))
        assertEquals(1, r.grid.provider.maxOf(r.grid.host))
        assertEquals(TileStatus.Playing, r.grid.statuses.single())
    }

    @Test fun backOnTheGridForgetsItAndNamesTheSoundChannel() = runTest {
        val r = Rig(this)
        r.enter(3)
        r.grid.controller.focus(2)
        r.test.advance(300)
        assertEquals(2, r.grid.controller.ui.value.soundTile)
        r.vm.onBack()
        r.idle()
        assertEquals(listOf<MultiviewExit>(MultiviewExit.ToPlayer(3)), r.exits)
        assertTrue(r.grid.controller.ui.value.tiles.isEmpty())
        assertEquals(0, r.grid.provider.openNow(r.grid.host))
    }

    @Test fun backWhenARecordingHadTheSoundNamesTheEnteringChannel() = runTest {
        val r = Rig(this)
        r.vm.start()
        r.idle()
        r.grid.addRecording(7)
        r.grid.controller.focus(1)
        r.test.advance(300)
        assertEquals(1, r.grid.controller.ui.value.soundTile)
        r.vm.onBack()
        r.idle()
        assertEquals(listOf<MultiviewExit>(MultiviewExit.ToPlayer(1)), r.exits)
    }

    @Test fun leaveMultiviewActsLikeBack() = runTest {
        val r = Rig(this)
        r.enter(2)
        r.vm.leave()
        r.idle()
        assertEquals(listOf<MultiviewExit>(MultiviewExit.ToPlayer(1)), r.exits)
        assertTrue(r.grid.controller.ui.value.tiles.isEmpty())
    }

    @Test fun exitToGuideFromFullScreenLeavesMultiviewEntirely() = runTest {
        val r = Rig(this)
        r.enter(2)
        r.vm.onOk(1)
        r.idle()
        r.vm.fullScreenExitToGuide()
        r.idle()
        assertEquals(listOf<MultiviewExit>(MultiviewExit.ToGuide), r.exits)
        // Nothing of the grid is kept: it does not come back on a later start.
        r.grid.controller.reopenAll()
        r.idle()
        assertTrue(r.grid.controller.ui.value.tiles.isEmpty())
    }

    @Test fun aRecordingPlayerThatOpensItsLiveChannelLeavesToThatChannel() = runTest {
        val r = Rig(this)
        r.vm.start()
        r.idle()
        r.grid.addRecording(7)
        r.vm.onOk(1)
        r.idle()
        r.vm.fullScreenOpenLive(4)
        r.idle()
        assertEquals(listOf<MultiviewExit>(MultiviewExit.ToPlayer(4)), r.exits)
    }

    @Test fun onlyTheFullScreenChannelIsHandedToThePlayer() = runTest {
        val r = Rig(this)
        r.enter(3)
        r.vm.onOk(2)
        r.idle()
        // Pictures write no history of their own: the one channel that goes full screen is named, no other.
        assertEquals(3L, (r.vm.mode.value as GridMode.FullLive).channelId)
        assertEquals(1, r.modes.count { it.first is GridMode.FullLive })
    }

    @Test fun okOnAnAddTileOpensThePickerAndAChoiceAddsAPicture() = runTest {
        val r = Rig(this)
        r.vm.start()
        r.idle()
        r.vm.onOk(null)
        assertEquals(PickerRequest.Add, r.vm.picker.value)
        r.vm.pick(r.grid.live(2))
        r.idle()
        assertNull(r.vm.picker.value)
        assertEquals(2, r.grid.controller.ui.value.tiles.size)
    }

    @Test fun okOnTheAddTileDoesNothingWhenTheDeviceCannotShowAnother() = runTest {
        val r = Rig(this, cap = 1)
        r.vm.start()
        r.idle()
        assertNotEquals(null, r.grid.controller.ui.value.addNotice)
        r.vm.onOk(null)
        assertNull(r.vm.picker.value)
    }

    @Test fun okOnAMessageTileOpensThePickerToReplace() = runTest {
        val r = Rig(this, limit = 1)
        r.enter(1)
        r.vm.onOk(null)
        r.vm.pick(r.grid.live(2))
        r.idle()
        assertTrue(r.grid.statuses[1] is TileStatus.Message)
        r.vm.onOk(1)
        assertEquals(PickerRequest.Replace(1), r.vm.picker.value)
        r.vm.pick(r.grid.live(3))
        r.idle()
        assertEquals(r.grid.live(3), r.grid.controller.ui.value.tiles[1].source)
        assertEquals(2, r.grid.controller.ui.value.tiles.size)
    }

    @Test fun aLockedPictureIsClosedNotKeptAsACell() = runTest {
        val r = Rig(this)
        r.grid.claims.locked += 2
        r.enter(2)
        // The picture is dropped with a notice; there is no cell left to open the picker for.
        assertEquals(1, r.grid.controller.ui.value.tiles.size)
        assertNull(r.vm.picker.value)
        assertEquals(GridMode.Grid, r.vm.mode.value)
    }

    @Test fun okOnAPictureThatCannotBeReplacedRemovesIt() = runTest {
        val r = Rig(this)
        r.vm.start()
        r.idle()
        r.grid.recordings.row(7).value = recordingInfo()
        r.grid.controller.add(TileSource.Recording(7))
        r.idle()
        r.grid.recordings.row(7).value = null
        r.idle()
        val gone = r.grid.controller.ui.value.tiles[1].status as TileStatus.Message
        assertEquals(false, gone.offersPicker)
        r.vm.onOk(1)
        r.idle()
        assertEquals(1, r.grid.controller.ui.value.tiles.size)
        assertNull(r.vm.picker.value)
    }

    @Test fun backClosesThePickerBeforeAnythingElse() = runTest {
        val r = Rig(this)
        r.enter(2)
        r.vm.onOk(null)
        assertEquals(PickerRequest.Add, r.vm.picker.value)
        r.vm.onBack()
        assertNull(r.vm.picker.value)
        assertTrue(r.exits.isEmpty())
        assertEquals(2, r.grid.controller.ui.value.tiles.size)
    }

    @Test fun removingTheLastPictureLeaves() = runTest {
        val r = Rig(this)
        r.enter(2)
        r.vm.remove(1)
        r.idle()
        assertTrue(r.exits.isEmpty())
        assertEquals(1, r.grid.controller.ui.value.tiles.size)
        r.vm.remove(0)
        r.idle()
        assertEquals(listOf<MultiviewExit>(MultiviewExit.ToPlayer(1)), r.exits)
    }

    @Test fun aLockThatClosesEveryPictureLeaves() = runTest {
        val r = Rig(this)
        r.vm.start()
        r.idle()
        r.grid.controller.remove(0)
        r.idle()
        assertEquals(listOf<MultiviewExit>(MultiviewExit.ToPlayer(1)), r.exits)
    }

    @Test fun aSecondOkWhileTheFirstIsGoingFullScreenIsIgnored() = runTest {
        val r = Rig(this)
        r.enter(3)
        r.vm.onOk(1)
        r.vm.onOk(2)
        r.idle()
        assertEquals(2L, (r.vm.mode.value as GridMode.FullLive).channelId)
        assertEquals(1, r.modes.count { it.first is GridMode.FullLive })
    }

    @Test fun everyFullScreenVisitNamesItsOwnChannel() = runTest {
        val r = Rig(this)
        r.enter(3)
        val seen = mutableListOf<Long>()
        for (index in listOf(1, 2, 1)) {
            r.vm.onOk(index)
            r.idle()
            seen += (r.vm.mode.value as GridMode.FullLive).channelId
            r.vm.fullScreenBack()
            r.idle()
        }
        assertEquals(listOf(2L, 3L, 2L), seen)
    }

    @Test fun theSoundChannelIsNeverARemovedPicture() = runTest {
        val r = Rig(this)
        r.enter(3)
        r.grid.controller.focus(2)
        r.test.advance(300)
        // The picture with the sound goes; the sound moves on, and Back names a picture still in the grid.
        r.vm.remove(2)
        r.idle()
        r.vm.onBack()
        r.idle()
        val named = (r.exits.single() as MultiviewExit.ToPlayer).channelId
        assertTrue(named == 1L || named == 2L)
    }

    @Test fun leavingTheScreenForEverForgetsTheGrid() = runTest {
        val grid = GridRig(this)
        val vm = MultiviewViewModel(grid.controller, { grid.channels[it] }, 1, ChannelScope.All, backgroundScope)
        vm.start()
        runCurrent()
        assertEquals(1, grid.provider.openNow(grid.host))
        vm.screenClosed()
        runCurrent()
        assertEquals(0, grid.provider.openNow(grid.host))
        assertTrue(grid.controller.ui.value.tiles.isEmpty())
    }

    @Test fun anUnknownEnteringChannelLeavesAtOnce() = runTest {
        val grid = GridRig(this)
        val vm = MultiviewViewModel(grid.controller, { null }, 99, ChannelScope.All, backgroundScope)
        val exits = mutableListOf<MultiviewExit>()
        backgroundScope.launch { vm.exits.collect { exits += it } }
        vm.start()
        runCurrent()
        assertEquals(listOf<MultiviewExit>(MultiviewExit.ToGuide), exits)
    }

    @Test fun focusMovesAreHandedToTheGrid() = runTest {
        val r = Rig(this)
        r.enter(2)
        r.vm.onFocus(1)
        assertEquals(1, r.grid.controller.ui.value.focus)
        r.vm.onFocus(null)
        assertNull(r.grid.controller.ui.value.focus)
    }
}
