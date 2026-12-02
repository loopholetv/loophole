package io.github.loopholetv.ui.guide

import io.github.loopholetv.i18n.EnglishTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale

class GuideFormatTest {
    private val pattern = "EEE d MMM"
    private val at = Instant.parse("2026-12-02T10:00:00Z")
    private val day = LocalDate.of(2026, 12, 2)

    @Test fun dayDateFollowsTheLanguage() {
        val uk = GuideFormat(false, ZoneOffset.UTC, Locale.UK, pattern)
        assertEquals("Wed 2 Dec", uk.date(at))
        assertEquals("Wed 2 Dec", uk.headerDay(EnglishTexts, day, day.plusDays(10)))
        val de = GuideFormat(false, ZoneOffset.UTC, Locale.GERMAN, pattern)
        assertTrue(de.date(at), de.date(at).contains("Dez"))
        assertTrue(de.headerDay(EnglishTexts, day, day.plusDays(10)).contains("Dez"))
    }

    @Test fun theDayPatternComesFromTheCaller() {
        val format = GuideFormat(true, ZoneOffset.UTC, Locale.UK, "d MMM")
        assertEquals("2 Dec", format.date(at))
    }
}
