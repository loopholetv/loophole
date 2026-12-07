package io.github.loopholetv.multiview

import android.app.Application
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Leaving the grid lets go of its pictures at once and clears their idle connections off the play path. */
@OptIn(ExperimentalCoroutinesApi::class)
@Config(application = Application::class)
@RunWith(RobolectricTestRunner::class)
class GridLeaveTest {

    @Test fun forgettingClearsTheTilesIdleConnections() = runTest {
        val r = GridRig(this)
        r.enter(2)
        r.events.clear()
        r.controller.forget()
        // The pictures are gone at once; the idle connections follow without blocking the caller.
        assertTrue(r.factory.players.all { it.released })
        assertFalse(r.events.contains("evictTile"))
        runCurrent()
        assertEquals(1, r.events.count { it == "evictTile" })
        assertEquals(0, r.provider.openNow(r.host))
    }

    @Test fun aLateForgetForAnOlderGridLeavesTheNewerOneAlone() = runTest {
        val r = GridRig(this)
        val old = r.controller.open(r.channels.getValue(1))
        runCurrent()
        // The older grid was popped without forgetting; a newer one is entered.
        val newer = r.controller.open(r.channels.getValue(2))
        runCurrent()
        assertTrue(newer != old)
        assertEquals(1, r.provider.openNow(r.host))
        r.controller.forget(old)
        runCurrent()
        assertEquals(1, r.controller.ui.value.tiles.size)
        assertEquals(1, r.provider.openNow(r.host))
    }

    @Test fun forgettingTheCurrentGridByItsGenerationDropsIt() = runTest {
        val r = GridRig(this)
        val mine = r.controller.open(r.channels.getValue(1))
        runCurrent()
        r.controller.forget(mine)
        runCurrent()
        assertTrue(r.controller.ui.value.tiles.isEmpty())
        assertEquals(0, r.provider.openNow(r.host))
    }
}
