package io.github.loopholetv.ui.player

import io.github.loopholetv.i18n.EnglishTexts
import io.github.loopholetv.i18n.resolve
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PauseTilesTest {
    @Test fun tileIsShownOnlyWhenPauseLiveIsOn() {
        assertTrue(QuickItem.PAUSE in quickItems(pipSupported = false, pause = true))
        assertFalse(QuickItem.PAUSE in quickItems(pipSupported = false, pause = false))
        // Off is the menu the player always had.
        assertEquals(quickItems(pipSupported = true), quickItems(pipSupported = true, pause = false))
    }

    @Test fun tileSaysWhenTheChannelCannotBePaused() {
        val entry = quickEntries(listOf(QuickItem.PAUSE), QuickValues(pauseAvailable = false)).single()
        assertEquals("Pause", entry.label.resolve(EnglishTexts))
        assertEquals("Not on this channel", entry.value!!.resolve(EnglishTexts))
    }

    @Test fun tileSaysWhenTheBufferStopped() {
        val entry = quickEntries(listOf(QuickItem.PAUSE), QuickValues(pauseOffForNow = true)).single()
        assertEquals("Off for now", entry.value!!.resolve(EnglishTexts))
    }

    @Test fun tileHasNoNoteOnABufferedChannel() {
        val entry = quickEntries(listOf(QuickItem.PAUSE), QuickValues(pauseAvailable = true)).single()
        assertEquals("Pause", entry.label.resolve(EnglishTexts))
        assertNull(entry.value)
    }
}
