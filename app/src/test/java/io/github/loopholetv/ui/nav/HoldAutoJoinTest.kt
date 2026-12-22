package io.github.loopholetv.ui.nav

import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HoldAutoJoinTest {
    @Test fun autoJoinIsHeldWhileTheGridShows() {
        assertTrue(holdsAutoJoin(Routes.MULTIVIEW))
        assertFalse(holdsAutoJoin(Routes.PLAYER))
        assertFalse(holdsAutoJoin(Routes.GUIDE))
        // The first-start and film holds are as before.
        assertTrue(holdsAutoJoin(Routes.ONBOARDING))
        assertTrue(holdsAutoJoin(Routes.VOD_PLAYER))
    }

    @Test fun theHoldFollowsTheRouteIntoAndOutOfTheGrid() = runTest {
        val held = mutableListOf<Boolean>()
        holdAutoJoin(
            routes = flowOf(Routes.GUIDE, Routes.PLAYER, Routes.MULTIVIEW, Routes.PLAYER),
            copying = flowOf(false),
            holdsOn = ::holdsAutoJoin,
            hold = { held += it },
        )
        assertEquals(listOf(false, true, false), held)
    }

    @Test fun holdAutoJoinAndInvitesCoverThePicker() {
        assertTrue(holdsAutoJoin(Routes.PROFILE_PICKER))
        assertFalse(invitesShowOn(Routes.PROFILE_PICKER))
        assertTrue(invitesShowOn(Routes.GUIDE))
        assertFalse(invitesShowOn(Routes.MULTIVIEW))
    }
}
