package io.github.loopholetv.ui.player

import io.github.loopholetv.i18n.EnglishTexts
import io.github.loopholetv.i18n.resolve
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PauseBarModelsTest {
    private val minute = 60_000L

    private fun label(buffered: Long, behind: Long) = pauseBarUi(buffered, behind).label.resolve(EnglishTexts)

    @Test fun rangeIsTheBufferedPart() {
        val ui = pauseBarUi(bufferedMs = 10 * minute, behindLiveMs = 150_000)
        assertEquals(10 * minute, ui.bufferedMs)
        assertEquals(150_000L, ui.behindLiveMs)
        // The left end is the oldest saved point, the right end is live.
        assertEquals(0.75f, ui.positionFraction, 0.001f)
        assertEquals(1f, pauseBarUi(10 * minute, 0).positionFraction, 0.001f)
        // Further back than the buffer holds counts as its oldest point; an empty buffer is all live.
        val past = pauseBarUi(minute, 90_000)
        assertEquals(minute, past.behindLiveMs)
        assertEquals(0f, past.positionFraction, 0.001f)
        assertEquals(1f, pauseBarUi(0, 0).positionFraction, 0.001f)
    }

    @Test fun minutesBehindLivePlural() {
        assertEquals("1 min behind live", label(30 * minute, minute))
        assertEquals("12 min behind live", label(30 * minute, 12 * minute))
        // A part of a minute counts as the next one, so the line never says 0 minutes while behind.
        assertEquals("2 min behind live", label(30 * minute, minute + 1_000))
        assertEquals("1 min behind live", label(30 * minute, 20_000))
        assertEquals("Live", label(30 * minute, 2_000))
    }

    @Test fun liveButtonDisabledAtTheEdge() {
        assertFalse(pauseBarUi(10 * minute, 0).liveEnabled)
        assertFalse(pauseBarUi(10 * minute, PAUSE_LIVE_TOLERANCE_MS).liveEnabled)
        assertTrue(pauseBarUi(10 * minute, PAUSE_LIVE_TOLERANCE_MS + 1).liveEnabled)
    }

    @Test fun barTextForDifferentWindows() {
        for ((window, total) in listOf(10L to "10:00", 20L to "20:00", 30L to "30:00")) {
            val bar = pauseBarUi(window * minute, 150_000).toCatchupBar(paused = false)
            assertEquals(total, bar.total)
            assertEquals("−2:30", bar.elapsed)
            assertEquals("3 min behind live", bar.title.resolve(EnglishTexts))
            assertTrue(bar.behindLive)
            assertTrue(bar.buffered)
            assertEquals(1f, bar.liveFraction!!, 0.001f)
            assertEquals("", bar.times)
        }
        val live = pauseBarUi(30 * minute, 0).toCatchupBar(paused = true)
        assertEquals("", live.elapsed)
        assertEquals("Live", live.title.resolve(EnglishTexts))
        assertFalse(live.behindLive)
        assertTrue(live.paused)
        // A seek key being held shows where it would land.
        val pending = pauseBarUi(10 * minute, 150_000).toCatchupBar(paused = false, pendingBehindMs = 5 * minute)
        assertEquals(0.5f, pending.pendingFraction!!, 0.001f)
        assertEquals("−2:30", pending.pendingLabel)
    }
}
