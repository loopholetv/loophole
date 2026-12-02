package io.github.loopholetv.ui.settings

import android.view.KeyEvent
import io.github.loopholetv.R
import io.github.loopholetv.data.settings.AUTO_PAST_DAYS
import io.github.loopholetv.data.settings.GuideAction
import io.github.loopholetv.data.settings.PlayerAction
import io.github.loopholetv.i18n.EnglishTexts
import org.junit.Assert.assertEquals
import org.junit.Test

class RemoteTextsTest {
    @Test fun bindingRowText() {
        assertEquals("Rewind · Rewind", bindingRowText(EnglishTexts, KeyEvent.KEYCODE_MEDIA_REWIND, PlayerAction.REWIND))
        assertEquals("Red button · Add/remove favourite", bindingRowText(EnglishTexts, KeyEvent.KEYCODE_PROG_RED, PlayerAction.FAVOURITE))
        assertEquals("Page up · Page up", bindingRowText(EnglishTexts, KeyEvent.KEYCODE_PAGE_UP, GuideAction.PAGE_UP))
    }

    @Test fun pastDaysAutomaticText() {
        assertEquals("Automatic (3 days)", pastDaysText(EnglishTexts, AUTO_PAST_DAYS, 3))
        assertEquals("Automatic (1 day)", pastDaysText(EnglishTexts, AUTO_PAST_DAYS, 1))
        assertEquals("Automatic (0 days)", pastDaysText(EnglishTexts, AUTO_PAST_DAYS, 0))
        assertEquals("2 days", pastDaysText(EnglishTexts, 2, 5))
        assertEquals("None", pastDaysText(EnglishTexts, 0, 5))
    }

    @Test fun rowKeysAreIdsNotText() {
        assertEquals("rc:${R.string.settings_remote_reset}", remoteRowKey(R.string.settings_remote_reset))
        BindingContext.entries.forEach { assertEquals("rc:${it.titleRes}", remoteRowKey(it.titleRes)) }
        assertEquals(listOf("Player buttons", "Guide buttons"), BindingContext.entries.map { EnglishTexts.get(it.titleRes) })
    }
}
