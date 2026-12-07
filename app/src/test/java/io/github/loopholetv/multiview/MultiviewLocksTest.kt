package io.github.loopholetv.multiview

import android.app.Application
import io.github.loopholetv.R
import io.github.loopholetv.data.db.ChannelScope
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.ui.multiview.GridMode
import io.github.loopholetv.ui.multiview.MultiviewExit
import io.github.loopholetv.ui.multiview.MultiviewViewModel
import io.github.loopholetv.ui.multiview.PickerRequest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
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
import org.robolectric.shadows.ShadowLog

/** A locked channel never plays in the grid, and the grid never asks for the PIN. */
@OptIn(ExperimentalCoroutinesApi::class)
@Config(application = Application::class)
@RunWith(RobolectricTestRunner::class)
class MultiviewLocksTest {

    private val closedNotice = UiText.Res(R.string.multiview_locked_closed)

    private fun GridRig.lockOut(vararg ids: Long) {
        for (id in ids) locks.lockedKeys += "k$id"
    }

    @Test fun lockedChannelIsNotOpenedOnReopen() = runTest {
        val rig = GridRig(this, limit = 3)
        rig.enter(3)
        rig.controller.releaseAll()
        // The PIN was left behind while the grid was away.
        rig.lockOut(2)
        rig.locks.pin.value = true
        runCurrent()
        rig.resolver.resolvedChannels.clear()
        val claimsBefore = rig.claims.claims
        val playersBefore = rig.factory.players.size

        rig.controller.reopenAll()
        runCurrent()

        assertEquals(listOf(rig.live(1), rig.live(3)), rig.controller.ui.value.tiles.map { it.source })
        assertFalse(2L in rig.resolver.resolvedChannels)
        assertEquals(2, rig.claims.claims - claimsBefore)
        assertEquals(2, rig.factory.players.size - playersBefore)
        assertEquals(closedNotice, rig.controller.ui.value.notice)
        assertTrue(rig.statuses.all { it == TileStatus.Playing })
        assertTrue(rig.provider.maxOf(rig.host) <= 3)
    }

    @Test fun lockedChannelIsNotOpenedAtFirstOpen() = runTest {
        val rig = GridRig(this)
        rig.lockOut(1)
        rig.locks.pin.value = true
        rig.controller.open(rig.channels.getValue(1))
        runCurrent()

        assertTrue(rig.controller.ui.value.tiles.isEmpty())
        assertEquals(0, rig.claims.claims)
        assertTrue(rig.resolver.resolvedChannels.isEmpty())
        assertTrue(rig.factory.players.isEmpty())
        assertEquals(0, rig.provider.totalOpens)
        assertEquals(closedNotice, rig.controller.ui.value.notice)
    }

    @Test fun relockClosesLockedPicturesAndShowsNoName() = runTest {
        ShadowLog.clear()
        val rig = GridRig(this, limit = 4)
        rig.enter(4)
        rig.lockOut(2, 4)
        rig.locks.pin.value = true
        runCurrent()

        val ui = rig.controller.ui.value
        assertEquals(listOf(rig.live(1), rig.live(3)), ui.tiles.map { it.source })
        assertEquals(closedNotice, ui.notice)
        // The notice is a fixed text; no name of a closed channel is anywhere the grid shows or says.
        val shown = ui.toString() + ui.tiles.joinToString { it.toString() + it.name }
        assertFalse(shown.contains("Name 2"))
        assertFalse(shown.contains("Name 4"))
        assertTrue(ShadowLog.getLogs().none { it.msg.orEmpty().contains("Name 2") || it.msg.orEmpty().contains("Name 4") })
        // Their connections are given back at once.
        assertEquals(2, rig.provider.openNow(rig.host))
        assertEquals(2, rig.controller.uses().size)
    }

    @Test fun theNoticeGoesAfterAWhile() = runTest {
        val rig = GridRig(this)
        rig.enter(2)
        rig.lockOut(2)
        rig.locks.pin.value = true
        runCurrent()
        assertEquals(closedNotice, rig.controller.ui.value.notice)
        advance(MultiviewController.NOTICE_MS)
        assertNull(rig.controller.ui.value.notice)
    }

    @Test fun unlockedChannelsStayWhenAnotherIsClosed() = runTest {
        val rig = GridRig(this)
        rig.enter(3)
        rig.lockOut(3)
        rig.locks.pin.value = true
        runCurrent()
        assertEquals(listOf(rig.live(1), rig.live(2)), rig.controller.ui.value.tiles.map { it.source })
        assertTrue(rig.statuses.all { it == TileStatus.Playing })
        assertTrue(rig.controller.playing.value)
        // The picture that stays is still heard.
        assertEquals(0, rig.controller.ui.value.soundTile)
    }

    @Test fun aPinThatIsEnteredLeavesLockedPicturesAlone() = runTest {
        val rig = GridRig(this)
        rig.lockOut(2)
        rig.enter(2)
        // The PIN is entered: nothing is locked now, whatever the channels carry.
        rig.locks.pin.value = false
        runCurrent()
        assertEquals(2, rig.controller.ui.value.tiles.size)
        assertNull(rig.controller.ui.value.notice)
    }

    @Test fun aGridWithNoPicturesLeftLeaves() = runTest {
        val rig = GridRig(this)
        val vm = MultiviewViewModel(rig.controller, { rig.channels[it] }, 1, ChannelScope.All, backgroundScope)
        val exits = mutableListOf<MultiviewExit>()
        backgroundScope.launch { vm.exits.collect { exits += it } }
        vm.start()
        runCurrent()
        assertEquals(1, rig.controller.ui.value.tiles.size)
        assertTrue(exits.isEmpty())

        rig.lockOut(1)
        rig.locks.pin.value = true
        runCurrent()

        assertTrue(rig.controller.ui.value.tiles.isEmpty())
        assertEquals(listOf<MultiviewExit>(MultiviewExit.ToPlayer(1)), exits)
    }

    @Test fun aLockedEnteringChannelLeavesWithoutOpeningAnything() = runTest {
        val rig = GridRig(this)
        rig.lockOut(1)
        rig.locks.pin.value = true
        val vm = MultiviewViewModel(rig.controller, { rig.channels[it] }, 1, ChannelScope.All, backgroundScope)
        val exits = mutableListOf<MultiviewExit>()
        backgroundScope.launch { vm.exits.collect { exits += it } }
        vm.start()
        runCurrent()
        assertEquals(1, exits.size)
        assertTrue(rig.factory.players.isEmpty())
        assertEquals(0, rig.claims.claims)
    }

    @Test fun thePinIsNeverAskedInTheGrid() = runTest {
        val rig = GridRig(this)
        val vm = MultiviewViewModel(rig.controller, { rig.channels[it] }, 1, ChannelScope.All, backgroundScope)
        vm.start()
        runCurrent()
        vm.onOk(null)
        vm.pick(rig.live(2))
        runCurrent()
        rig.lockOut(2)
        rig.locks.pin.value = true
        runCurrent()
        // The grid only reads the lock state: no entry, dialog or picker is opened for it, and it never leaves Grid.
        assertEquals(GridMode.Grid, vm.mode.value)
        assertNull(vm.picker.value as PickerRequest?)
        assertNull(vm.menu.value)
        assertEquals(listOf(rig.live(1)), rig.controller.ui.value.tiles.map { it.source })
    }

    @Test fun lockedRecordingPictureIsDropped() = runTest {
        val rig = GridRig(this)
        rig.enter(1)
        val lock = RecordingLock(1, "k5", "Name 5")
        rig.locks.lockedRecordingKeys += "k5"
        rig.addRecording(7, recordingInfo(lock = lock))
        // Allowed while the PIN is entered.
        assertEquals(2, rig.controller.ui.value.tiles.size)
        rig.locks.pin.value = true
        runCurrent()
        assertEquals(listOf(rig.live(1)), rig.controller.ui.value.tiles.map { it.source })
        assertEquals(closedNotice, rig.controller.ui.value.notice)
    }

    @Test fun aLockedRecordingIsNeverPlayedWhileLocked() = runTest {
        val rig = GridRig(this)
        rig.enter(1)
        rig.locks.lockedRecordingKeys += "k5"
        rig.locks.pin.value = true
        runCurrent()
        val playersBefore = rig.factory.players.size
        rig.addRecording(7, recordingInfo(title = "Secret title", lock = RecordingLock(1, "k5", "Name 5")))
        assertEquals(playersBefore, rig.factory.players.size)
        assertEquals(listOf(rig.live(1)), rig.controller.ui.value.tiles.map { it.source })
        assertFalse(rig.controller.ui.value.toString().contains("Secret"))
        assertEquals(closedNotice, rig.controller.ui.value.notice)
    }

    @Test fun aLockedRecordingIsNotOpenedOnReopen() = runTest {
        val rig = GridRig(this)
        rig.enter(1)
        rig.addRecording(7, recordingInfo(lock = RecordingLock(1, "k5", "Name 5")))
        rig.controller.releaseAll()
        rig.locks.lockedRecordingKeys += "k5"
        rig.locks.pin.value = true
        runCurrent()
        val playersBefore = rig.factory.players.size
        rig.controller.reopenAll()
        runCurrent()
        assertEquals(listOf(rig.live(1)), rig.controller.ui.value.tiles.map { it.source })
        assertEquals(1, rig.factory.players.size - playersBefore)
    }

    @Test fun lockCheckFailsClosedWhenTheLookupFails() = runTest {
        val rig = GridRig(this)
        rig.locks.failLookups = true
        rig.controller.open(rig.channels.getValue(1))
        runCurrent()
        assertTrue(rig.controller.ui.value.tiles.isEmpty())
        assertTrue(rig.factory.players.isEmpty())
        assertEquals(0, rig.claims.claims)
        assertEquals(closedNotice, rig.controller.ui.value.notice)
    }

    @Test fun aRecordingWhoseLookupFailsIsDroppedToo() = runTest {
        val rig = GridRig(this)
        rig.enter(1)
        rig.locks.failLookups = true
        val playersBefore = rig.factory.players.size
        rig.addRecording(7, recordingInfo(lock = RecordingLock(1, "k5", "Name 5")))
        assertEquals(playersBefore, rig.factory.players.size)
        assertEquals(1, rig.controller.ui.value.tiles.size)
    }

    @Test fun aClosedLockedPictureHoldsNoConnectionAndNoDecoder() = runTest {
        val rig = GridRig(this, cap = 2, limit = 2)
        rig.enter(2)
        assertFalse(rig.controller.ui.value.canAdd)
        rig.lockOut(2)
        rig.locks.pin.value = true
        runCurrent()
        assertEquals(1, rig.provider.openNow(rig.host))
        assertEquals(1, rig.controller.uses().size)
        assertTrue(rig.factory.players.count { it.holdsConnection } == 1)
        // The decoder is free again: another picture may be added.
        assertTrue(rig.controller.ui.value.canAdd)
        assertEquals(1, rig.factory.live.size)
    }

    @Test fun aPictureLockedWhileItWaitsToOpenNeverPlays() = runTest {
        val rig = GridRig(this, limit = 2)
        rig.factory.default = Outcome.Hang
        rig.controller.open(rig.channels.getValue(1))
        rig.controller.add(rig.live(2))
        runCurrent()
        // Picture 2 holds its slot and waits for picture 1 to settle; the PIN goes back meanwhile.
        rig.lockOut(2)
        rig.locks.pin.value = true
        runCurrent()
        assertEquals(listOf(rig.live(1)), rig.controller.ui.value.tiles.map { it.source })
        advance(Tile.SETTLE_AFTER_MS * 2)
        // The closed picture never reached the provider: its channel was not even asked for a stream.
        assertFalse(2L in rig.resolver.resolvedChannels)
        assertEquals(1, rig.controller.uses().size)
    }

    @Test fun aThrowingLookupDuringARelockDropsThePictureAndLaterRelocksStillWork() = runTest {
        val rig = GridRig(this, limit = 2)
        rig.factory.default = Outcome.Hang
        rig.controller.open(rig.channels.getValue(1))
        rig.controller.add(rig.live(2))
        runCurrent()
        // Picture 2 is still waiting for its turn, so its channel must be looked up again at the relock.
        rig.channelFails = true
        rig.locks.pin.value = true
        runCurrent()
        assertEquals(listOf(rig.live(1)), rig.controller.ui.value.tiles.map { it.source })
        assertEquals(closedNotice, rig.controller.ui.value.notice)

        // The collector is still alive: a later relock closes what is locked.
        rig.channelFails = false
        rig.locks.pin.value = false
        runCurrent()
        rig.lockOut(1)
        rig.locks.pin.value = true
        runCurrent()
        assertTrue(rig.controller.ui.value.tiles.isEmpty())
    }
}
