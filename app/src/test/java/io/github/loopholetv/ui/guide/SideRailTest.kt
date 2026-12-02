package io.github.loopholetv.ui.guide

import io.github.loopholetv.i18n.EnglishTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SideRailTest {
    @Test fun railTvLabelIsGuide() {
        assertEquals("Guide", EnglishTexts.get(RailItem.TV.labelRes))
    }

    @Test fun railHasNoMyListAndKeepsRecordings() {
        val labels = RailItem.entries.map { EnglishTexts.get(it.labelRes) }
        assertFalse("My list" in labels)
        assertTrue("Recordings" in labels)
    }
}
