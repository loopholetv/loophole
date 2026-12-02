package io.github.loopholetv.i18n

import io.github.loopholetv.R
import io.github.loopholetv.ui.settings.languageName
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.MonthDay
import java.time.ZoneId
import java.util.Locale

class UiTextTest {
    private val german = EnglishTexts.inLocale(Locale.GERMAN)
    private val spanish = EnglishTexts.inLocale(Locale.forLanguageTag("es"))

    @Test fun numbersGroupTheWayTheLanguageDoes() {
        assertEquals("1,360", UiText.Number(1360).resolve(EnglishTexts))
        assertEquals("1.360", UiText.Number(1360).resolve(german))
    }

    @Test fun momentsUseThePatternAndTheLanguageOfTheMonth() {
        val at = Instant.parse("2026-03-09T14:05:00Z")
        val moment = UiText.Moment(at, ZoneId.of("UTC"), R.string.format_updated)
        assertEquals("9 Mar 14:05", moment.resolve(EnglishTexts))
        assertEquals("9 März 14:05", moment.resolve(german))
    }

    @Test fun momentsNestInsideText() {
        val at = Instant.parse("2026-03-09T14:05:00Z")
        val text = UiText.Res(R.string.playlist_updated, listOf(UiText.Moment(at, ZoneId.of("UTC"), R.string.format_updated)))
        assertEquals("Updated 9 Mar 14:05", text.resolve(EnglishTexts))
    }

    @Test fun daysWithoutAYearUseTheLanguageOfTheMonth() {
        val day = UiText.Day(MonthDay.of(12, 2), R.string.format_day_month)
        assertEquals("2 Dec", day.resolve(EnglishTexts))
        assertEquals("2 dic", day.resolve(spanish))
        assertEquals("29 Feb", UiText.Day(MonthDay.of(2, 29), R.string.format_day_month).resolve(EnglishTexts))
    }

    @Test fun languageNamesAreWrittenInTheLanguageShown() {
        assertEquals("Deutsch", languageName(german, "de"))
        assertEquals("Alemán", languageName(spanish, "de"))
        assertEquals("German", languageName(EnglishTexts, "de"))
    }
}
