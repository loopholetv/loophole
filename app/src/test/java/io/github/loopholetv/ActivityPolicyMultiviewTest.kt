package io.github.loopholetv

import io.github.loopholetv.ui.nav.Routes
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ActivityPolicyMultiviewTest {
    @Test fun pictureInPictureFromAFullScreenPictureDoesNotPopTheGrid() {
        assertFalse(shouldCloseAbovePlayerForPip(true, Routes.MULTIVIEW))
    }

    @Test fun otherRoutesBehaveAsBefore() {
        assertFalse(shouldCloseAbovePlayerForPip(true, Routes.PLAYER))
        assertFalse(shouldCloseAbovePlayerForPip(true, Routes.VOD_PLAYER))
        assertFalse(shouldCloseAbovePlayerForPip(true, Routes.RECORDING_PLAYER))
        assertTrue(shouldCloseAbovePlayerForPip(true, Routes.SETTINGS))
        assertTrue(shouldCloseAbovePlayerForPip(true, Routes.GUIDE))
        assertFalse(shouldCloseAbovePlayerForPip(false, Routes.SETTINGS))
    }
}
