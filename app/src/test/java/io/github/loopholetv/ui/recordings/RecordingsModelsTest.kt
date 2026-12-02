package io.github.loopholetv.ui.recordings

import io.github.loopholetv.i18n.EnglishTexts
import io.github.loopholetv.i18n.inLocale
import io.github.loopholetv.i18n.resolve
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale

class RecordingsModelsTest {
    private val german = EnglishTexts.inLocale(Locale.GERMAN)
    private val noon = Instant.parse("2026-12-01T12:00:00Z")
    private val showing = Instant.parse("2026-12-02T20:00:00Z")

    @Test fun datesAndSizesFollowTheLanguage() {
        val far = Instant.parse("2026-12-16T20:00:00Z")
        assertEquals("Wed 16 Dec, 20:00", whenText(far, noon, ZoneOffset.UTC).resolve(EnglishTexts))
        assertTrue(whenText(far, noon, ZoneOffset.UTC).resolve(german), "Dez" in whenText(far, noon, ZoneOffset.UTC).resolve(german))
        assertEquals("1.5 GB", formatSize(EnglishTexts, 1_610_612_736L))
        assertEquals("1,5 GB", formatSize(german, 1_610_612_736L))
    }

    @Test fun theDayNamesTodayAndTomorrow() {
        assertEquals("Tomorrow, 20:00", whenText(showing, noon, ZoneOffset.UTC).resolve(EnglishTexts))
        assertEquals("Today, 20:00", whenText(Instant.parse("2026-12-01T20:00:00Z"), noon, ZoneOffset.UTC).resolve(EnglishTexts))
    }

    @Test fun sizesRoundTheWayTheyAlwaysDid() {
        assertEquals("212 GB", formatSize(EnglishTexts, 212L * 1024 * 1024 * 1024))
        assertEquals("4.5 GB", formatSize(EnglishTexts, 4_831_838_208L))
        assertEquals("630 MB", formatSize(EnglishTexts, 630L * 1024 * 1024))
        assertEquals("12 KB", formatSize(EnglishTexts, 12L * 1024))
    }
}
