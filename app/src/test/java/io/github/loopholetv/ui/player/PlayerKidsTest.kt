package io.github.loopholetv.ui.player

import io.github.loopholetv.i18n.EnglishTexts
import io.github.loopholetv.ui.manage.channelEditOptions
import io.github.loopholetv.ui.manage.testChannel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The player's menus in a Kids profile. */
class PlayerKidsTest {
    private val offered = quickItems(pipSupported = true, startOver = true, previous = true, pause = true, multiview = true, cast = true)

    @Test fun theQuickMenuHasNoRecordOrSettingsTileInKids() {
        val kids = quickItems(pipSupported = true, startOver = true, previous = true, pause = true, multiview = true, cast = true, kids = true)
        assertFalse(QuickItem.RECORD in kids)
        assertFalse(QuickItem.SETTINGS in kids)
        assertEquals(offered - QuickItem.RECORD - QuickItem.SETTINGS, kids)
    }

    @Test fun aNonKidsQuickMenuIsUnchanged() {
        assertTrue(QuickItem.RECORD in offered && QuickItem.SETTINGS in offered)
        assertEquals(offered, quickItems(pipSupported = true, startOver = true, previous = true, pause = true, multiview = true, cast = true, kids = false))
    }

    @Test fun theFavouriteTileStaysAndTheOptionsMenuHasNoEditRowsInKids() {
        val kids = quickItems(pipSupported = false, kids = true)
        assertTrue(QuickItem.FAVOURITE in kids)
        // The options menu loses every edit row (Favourite is its own tile, checked above).
        assertEquals(
            emptyList<String>(),
            channelEditOptions(EnglishTexts, testChannel(), hidden = false, canMove = false, lockAvailable = true, kids = true) {}.map { it.label },
        )
    }

    @Test fun multiviewIsStillOfferedInKids() {
        assertTrue(QuickItem.MULTIVIEW in quickItems(pipSupported = false, multiview = true, kids = true))
        assertTrue(QuickItem.CAST in quickItems(pipSupported = false, cast = true, kids = true))
        assertTrue(QuickItem.PREVIOUS in quickItems(pipSupported = false, previous = true, kids = true))
        assertTrue(QuickItem.SEARCH in quickItems(pipSupported = false, kids = true))
    }
}
