package io.github.loopholetv.pause

import io.github.loopholetv.data.settings.PauseWhere
import io.github.loopholetv.i18n.EnglishTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PauseSpaceTest {
    private val gib = 1L shl 30
    private val mib = 1L shl 20
    private val eightMbps = 1_000_000.0

    @Test fun eightMbpsThirtyMinutesIsAboutOnePointEightGb() {
        val bytes = PauseSpace.estimateBytes(30, 8.0)
        assertEquals(1800 * mib, bytes)
        assertEquals("1.8 GB", io.github.loopholetv.i18n.formatByteSize(EnglishTexts, bytes))
    }

    @Test fun reserveIsOneGbOnTvAndTwoFiftySixMbOnUsb() {
        assertEquals(gib, PauseSpace.reserveBytes(PauseWhere.TV))
        assertEquals(256 * mib, PauseSpace.reserveBytes(PauseWhere.USB))
    }

    @Test fun neverMoreThanSixGb() {
        assertEquals(6 * gib, PauseSpace.CAP_BYTES)
        assertEquals(6 * gib, PauseSpace.allowedBytes(500 * gib, PauseWhere.TV))
        assertEquals(6 * gib, PauseSpace.allowedBytes(500 * gib, PauseWhere.USB))
        assertEquals(3 * gib, PauseSpace.allowedBytes(4 * gib, PauseWhere.TV))
    }

    @Test fun windowShrinksToWhatFits() {
        val fiveMinutes = 300_000_000L
        val free = PauseSpace.reserveBytes(PauseWhere.TV) + fiveMinutes
        assertEquals(5.0, PauseSpace.windowMinutes(30, eightMbps, free, PauseWhere.TV), 0.0)
        assertTrue(PauseSpace.fits(30, eightMbps, free, PauseWhere.TV))
        assertEquals(30.0, PauseSpace.windowMinutes(30, eightMbps, 100 * gib, PauseWhere.TV), 0.0)
        assertEquals(10.0, PauseSpace.windowMinutes(10, eightMbps, 100 * gib, PauseWhere.TV), 0.0)
    }

    @Test fun lessThanFiveMinutesDoesNotFit() {
        val free = PauseSpace.reserveBytes(PauseWhere.TV) + 299_999_999L
        assertTrue(PauseSpace.windowMinutes(30, eightMbps, free, PauseWhere.TV) < 5.0)
        assertFalse(PauseSpace.fits(30, eightMbps, free, PauseWhere.TV))
        assertEquals(5, PauseSpace.MIN_MINUTES)
    }

    @Test fun freeBelowReserveIsZero() {
        assertEquals(0L, PauseSpace.allowedBytes(gib / 2, PauseWhere.TV))
        assertEquals(0L, PauseSpace.allowedBytes(-1, PauseWhere.USB))
        assertEquals(0.0, PauseSpace.windowMinutes(30, eightMbps, gib / 2, PauseWhere.TV), 0.0)
        assertFalse(PauseSpace.fits(30, eightMbps, gib / 2, PauseWhere.TV))
    }

    @Test fun costLineMatchesTheSpec() {
        val free = (3.1 * gib).toLong()
        assertEquals("About 1.8 GB for 30 minutes at 8 Mbps. Free: 3.1 GB.", PauseSpace.costLine(EnglishTexts, 30, 8.0, free))
    }

    @Test fun costLineWithoutFreeSpaceOmitsIt() {
        assertEquals("About 1.8 GB for 30 minutes at 8 Mbps.", PauseSpace.costLine(EnglishTexts, 30, 8.0, null))
        assertEquals("About 1.8 GB for 30 minutes at 8 Mbps.", PauseSpace.costLine(EnglishTexts, 30, freeBytes = null))
    }

    @Test fun tenTwentyThirtyEstimates() {
        assertEquals(75 * mib, PauseSpace.estimateBytes(10, 1.0))
        assertEquals(150 * mib, PauseSpace.estimateBytes(20, 1.0))
        assertEquals(225 * mib, PauseSpace.estimateBytes(30, 1.0))
        assertEquals(600 * mib, PauseSpace.estimateBytes(10, 8.0))
    }
}
