package io.github.loopholetv.ui.guide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The side menu of a Kids profile. */
class SideRailKidsTest {
    private val hidden = listOf(RailItem.LOCK, RailItem.SETTINGS, RailItem.TVS, RailItem.RECORDINGS)

    @Test fun kidsRailHasNoUnlockSettingsTvsOrRecordings() {
        val items = railItemsFor(films = true, shows = true, pin = true, profiles = true, kids = true)
        for (item in hidden) assertFalse("$item", item in items)
        assertEquals(listOf(RailItem.SEARCH, RailItem.TV, RailItem.MOVIES, RailItem.SERIES, RailItem.PROFILE), items)
    }

    @Test fun aNonKidsRailIsUnchanged() {
        assertEquals(
            listOf(RailItem.SEARCH, RailItem.TV, RailItem.MOVIES, RailItem.SERIES, RailItem.TVS, RailItem.RECORDINGS, RailItem.LOCK, RailItem.SETTINGS),
            railItemsFor(films = true, shows = true, pin = true, profiles = false, kids = false),
        )
        assertEquals(
            railItemsFor(films = true, shows = true, pin = true, profiles = true),
            railItemsFor(films = true, shows = true, pin = true, profiles = true, kids = false),
        )
        for (item in hidden) assertTrue("$item", item in railItemsFor(films = true, shows = true, pin = true, profiles = true))
    }

    @Test fun theSwitchItemStaysInKids() {
        assertTrue(RailItem.PROFILE in railItemsFor(films = false, shows = false, pin = false, profiles = true, kids = true))
    }

    @Test fun searchAndTheGuideStayInKidsEvenWithNothingToBrowse() {
        assertEquals(listOf(RailItem.SEARCH, RailItem.TV), railItemsFor(films = false, shows = false, pin = false, kids = true))
    }
}
