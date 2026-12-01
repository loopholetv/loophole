package io.github.loopholetv.ui.settings

import io.github.loopholetv.data.tmdb.KeyStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SettingsTextsTest {
    @Test fun appearanceRowsInOrder() {
        assertEquals(
            listOf("Theme", "Text size", "Guide row height", "Channel logos", "Channel numbers", "Player panel", "Hide player panel after"),
            appearanceRowLabels(),
        )
    }

    @Test fun hideAfterTexts() {
        assertEquals(
            listOf("3 seconds", "5 seconds", "8 seconds", "15 seconds"),
            io.github.loopholetv.data.settings.PANEL_HIDE_SECONDS.map(::hideAfterText),
        )
    }

    @Test fun settingsSectionIsCalledCompanion() {
        assertEquals("Companion", SECTION_COMPANION)
    }

    @Test fun detailsCopyIsExact() {
        assertEquals("Film and show details", SECTION_DETAILS)
        assertEquals("TMDB key", DT_KEY)
        assertEquals("Remove key", DT_REMOVE)
        assertEquals("This product uses the TMDB API but is not endorsed or certified by TMDB.", TMDB_CREDIT)
    }

    @Test fun openOnSupportingTexts() {
        assertEquals("Needs Display over other apps", openOnSupporting(enabled = true, needsOverlay = true, base = "Base"))
        assertEquals("Base", openOnSupporting(enabled = false, needsOverlay = true, base = "Base"))
        assertEquals("Base", openOnSupporting(enabled = true, needsOverlay = false, base = "Base"))
        assertNull(openOnSupporting(enabled = true, needsOverlay = false, base = null))
    }

    @Test fun keyStatusWords() {
        assertNull(keyStatusText(KeyStatus.NONE))
        assertEquals("Checking…", keyStatusText(KeyStatus.CHECKING))
        assertEquals("Working", keyStatusText(KeyStatus.WORKING))
        assertEquals("Key not accepted", keyStatusText(KeyStatus.BAD_KEY))
        assertEquals("Couldn't reach TMDB", keyStatusText(KeyStatus.UNREACHABLE))
    }

    @Test fun keyIsMaskedToItsLastFour() {
        assertEquals("••••cdef", maskedTmdbKey(" 0123456789abcdef0123456789abcdef "))
        assertEquals("Not set", maskedTmdbKey(""))
        assertEquals("••••", maskedTmdbKey("ab"))
    }
}
