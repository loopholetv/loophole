package io.github.loopholetv.multiview

import android.app.Application
import io.github.loopholetv.data.db.ChannelScope
import io.github.loopholetv.shouldEnterPipOnLeave
import io.github.loopholetv.shouldReleaseOnStop
import io.github.loopholetv.ui.multiview.GridMode
import io.github.loopholetv.ui.multiview.MultiviewExit
import io.github.loopholetv.ui.multiview.MultiviewViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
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

/** Leaving the app, standby and a covered grid let go of every picture; coming back opens them again, one by one. */
@OptIn(ExperimentalCoroutinesApi::class)
@Config(application = Application::class)
@RunWith(RobolectricTestRunner::class)
class MultiviewLifecycleTest {

    private class VmRig(val test: TestScope, limit: Int = 4) {
        val grid = GridRig(test, limit = limit)
        val vm = MultiviewViewModel(grid.controller, { grid.channels[it] }, 1, ChannelScope.All, test.backgroundScope)
        val exits = mutableListOf<MultiviewExit>()

        init {
            test.backgroundScope.launch { vm.exits.collect { exits += it } }
        }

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

    @Test fun onStopReleasesEveryTileAndFreesConnections() = runTest {
        val rig = GridRig(this)
        rig.enter(3)
        assertEquals(3, rig.provider.openNow(rig.host))
        rig.events.clear()

        releaseGridOnStop({ rig.controller }, backgroundScope)
        runCurrent()

        assertEquals(0, rig.provider.openNow(rig.host))
        assertTrue(rig.factory.players.all { it.released })
        assertTrue(rig.controller.uses().isEmpty())
        assertTrue(rig.controller.ui.value.tiles.isEmpty())
        assertFalse(rig.controller.playing.value)
        // The idle connections of the pictures' own client are cleared too.
        assertTrue(rig.events.contains("evictTile"))
    }

    @Test fun theSetIsKeptInMemoryAcrossStop() = runTest {
        val rig = GridRig(this)
        rig.enter(3)
        rig.controller.releaseAll()
        runCurrent()
        // An empty grid that is only resting is not a grid that ended.
        assertTrue(rig.controller.ui.value.resting)
        assertTrue(rig.controller.ui.value.tiles.isEmpty())

        rig.controller.reopenAll()
        runCurrent()
        assertFalse(rig.controller.ui.value.resting)
        assertEquals(listOf(rig.live(1), rig.live(2), rig.live(3)), rig.controller.ui.value.tiles.map { it.source })
    }

    @Test fun reopenAfterStandbyIsSequentialAndWithinTheLimit() = runTest {
        val rig = GridRig(this, limit = 1)
        rig.enter(1)
        rig.addRecording(7)
        rig.addRecording(8)
        rig.controller.releaseAll()
        runCurrent()
        val opensBefore = rig.provider.opensOf(rig.host)
        val claimsBefore = rig.claims.claims

        rig.controller.reopenAll()
        runCurrent()

        // Exactly one live open and one claim: the recordings open from their files, with no claim.
        assertEquals(1, rig.provider.opensOf(rig.host) - opensBefore)
        assertEquals(1, rig.claims.claims - claimsBefore)
        assertEquals(1, rig.provider.maxOf(rig.host))
        assertEquals(1, rig.provider.openNow(rig.host))
        assertEquals(3, rig.controller.ui.value.tiles.size)
        assertTrue(rig.statuses.all { it == TileStatus.Playing })
    }

    @Test fun reopenOpensOnePictureAtATime() = runTest {
        val rig = GridRig(this, limit = 3)
        rig.enter(3)
        rig.controller.releaseAll()
        rig.factory.default = Outcome.Hang
        val playersBefore = rig.factory.players.size

        rig.controller.reopenAll()
        runCurrent()
        assertEquals(1, rig.factory.players.size - playersBefore)
        advance(Tile.SETTLE_AFTER_MS)
        assertEquals(2, rig.factory.players.size - playersBefore)
        assertTrue(rig.provider.maxOf(rig.host) <= 3)
    }

    @Test fun reopenReChecksLocksFirst() = runTest {
        val rig = GridRig(this, limit = 3)
        rig.enter(3)
        rig.controller.releaseAll()
        rig.events.clear()

        rig.controller.reopenAll()
        runCurrent()

        val firstLock = rig.events.indexOf("lock")
        val firstClaim = rig.events.indexOf("claim")
        assertTrue(firstLock >= 0)
        assertTrue(firstClaim > firstLock)
        // Every live picture was looked at before any was claimed.
        assertTrue(rig.events.take(firstClaim).count { it == "lock" } >= 3)
    }

    @Test fun reopenIsGenerationGuarded() = runTest {
        val rig = GridRig(this, limit = 3)
        rig.enter(3)
        // Stop, start, stop in quick succession: whatever order they run in, no player is left behind.
        launch { rig.controller.releaseAll() }
        launch { rig.controller.reopenAll() }
        launch { rig.controller.releaseAll() }
        runCurrent()
        assertEquals(0, rig.provider.openNow(rig.host))
        assertTrue(rig.controller.ui.value.tiles.isEmpty())

        rig.controller.reopenAll()
        runCurrent()
        // One set of players: three pictures, three open connections, nothing more alive.
        assertEquals(3, rig.controller.ui.value.tiles.size)
        assertEquals(3, rig.factory.live.size)
        assertEquals(3, rig.provider.openNow(rig.host))

        rig.controller.releaseAll()
        runCurrent()
        assertTrue(rig.factory.players.all { it.released })
        assertEquals(0, rig.provider.openNow(rig.host))
        assertTrue(rig.provider.maxOf(rig.host) <= 3)
    }

    @Test fun reopenTwiceBringsBackOneSet() = runTest {
        val rig = GridRig(this, limit = 3)
        rig.enter(2)
        rig.controller.releaseAll()
        launch { rig.controller.reopenAll() }
        launch { rig.controller.reopenAll() }
        runCurrent()
        assertEquals(2, rig.controller.ui.value.tiles.size)
        assertEquals(2, rig.factory.live.size)
        assertEquals(2, rig.provider.openNow(rig.host))
    }

    @Test fun coveredGridReleasesAndReturnReopens() = runTest {
        val rig = VmRig(this, limit = 3)
        rig.enter(3)
        rig.vm.onFocus(1)
        runCurrent()

        rig.vm.entryStopped()
        rig.idle()
        assertEquals(0, rig.grid.provider.openNow(rig.grid.host))
        assertTrue(rig.grid.controller.ui.value.tiles.isEmpty())
        // The grid is covered, not left.
        assertTrue(rig.exits.isEmpty())

        rig.vm.entryStarted()
        rig.idle()
        assertEquals(listOf(rig.grid.live(1), rig.grid.live(2), rig.grid.live(3)), rig.grid.controller.ui.value.tiles.map { it.source })
        assertEquals(1, rig.grid.controller.ui.value.focus)
        assertTrue(rig.exits.isEmpty())
    }

    @Test fun aFullScreenPictureHandlesItsOwnStopAndStart() = runTest {
        val rig = VmRig(this, limit = 3)
        rig.enter(2)
        rig.vm.onOk(1)
        rig.idle()
        assertEquals(GridMode.FullLive(2), rig.vm.mode.value)
        val players = rig.grid.factory.players.size

        rig.vm.entryStopped()
        rig.vm.entryStarted()
        rig.idle()

        // The grid does not open its pictures under the full-screen player.
        assertEquals(players, rig.grid.factory.players.size)
        assertTrue(rig.grid.controller.ui.value.tiles.isEmpty())
        assertTrue(rig.exits.isEmpty())
    }

    @Test fun leavingForgetsTheSet() = runTest {
        val rig = VmRig(this)
        rig.enter(3)
        rig.vm.leave()
        rig.idle()
        assertEquals(1, rig.exits.size)
        rig.vm.entryStarted()
        rig.grid.controller.reopenAll()
        rig.idle()
        assertTrue(rig.grid.controller.ui.value.tiles.isEmpty())
        assertFalse(rig.grid.controller.ui.value.resting)
        assertEquals(0, rig.grid.provider.openNow(rig.grid.host))
    }

    @Test fun homeNeverLeavesTilesRunningBehindOtherApps() = runTest {
        val rig = GridRig(this)
        rig.enter(2)
        // The grid owns the playback state's silence: entering stopped the player, so there is no stream to put in a window.
        assertTrue(rig.events.contains("stop"))
        assertFalse(
            shouldEnterPipOnLeave(pipOnHome = true, playerShowing = true, state = rig.playback.state.value, supported = true),
        )
        // And leaving the app releases the pictures.
        releaseGridOnStop({ rig.controller }, backgroundScope)
        runCurrent()
        assertEquals(0, rig.provider.openNow(rig.host))
    }

    @Test fun processDeathRestoresNothing() = runTest {
        val rig = GridRig(this)
        rig.enter(3)
        // A new process builds a new controller: it has no set to bring back.
        val fresh = GridRig(this)
        fresh.controller.reopenAll()
        runCurrent()
        assertTrue(fresh.controller.ui.value.tiles.isEmpty())
        assertFalse(fresh.controller.ui.value.resting)
        assertEquals(0, fresh.claims.claims)
        assertTrue(fresh.factory.players.isEmpty())
    }

    @Test fun configurationChangeDoesNotReleaseOrForget() = runTest {
        // The grid's entry follows the activity's own rule for what a stop releases.
        assertFalse(shouldReleaseOnStop(changingConfigurations = true))
        assertTrue(shouldReleaseOnStop(changingConfigurations = false))
        val rig = GridRig(this)
        rig.enter(2)
        // With no release, nothing changes: the pictures keep playing and the set is not resting.
        runCurrent()
        assertEquals(2, rig.provider.openNow(rig.host))
        assertFalse(rig.controller.ui.value.resting)
        assertNull(rig.controller.ui.value.notice)
    }
}
