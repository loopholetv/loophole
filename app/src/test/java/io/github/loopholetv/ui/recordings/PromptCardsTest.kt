package io.github.loopholetv.ui.recordings

import io.github.loopholetv.i18n.EnglishTexts
import io.github.loopholetv.record.RecordPrompt
import io.github.loopholetv.record.Use
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

class PromptCardsTest {
    private val warning = RecordPrompt.Warning(1, "Channel One", "News", Use.PLAYER, 30)

    @Test fun warningCopy() {
        assertEquals("Recording starts in 30 s", warningHeadline(EnglishTexts, 30))
        assertEquals("Recording starts in 7 s", warningHeadline(EnglishTexts, 7))
        assertEquals("Channel One · News", warningDetail(EnglishTexts, warning))
        assertEquals("A recording", warningDetail(EnglishTexts, warning.copy(channel = "", title = "", locked = true)))
        assertEquals("Channel One · A recording", warningDetail(EnglishTexts, warning.copy(title = "A recording")))
    }

    @Test fun warningSaysWhatSwitchingStops() {
        assertEquals("This will stop what you're watching.", warningStops(EnglishTexts, Use.PLAYER))
        assertEquals("This will stop casting.", warningStops(EnglishTexts, Use.CAST))
        assertNull(warningStops(EnglishTexts, Use.PREVIEW))
    }

    @Test fun hiddenHoldsStreamQuestionNamesNothing() {
        assertEquals(
            "A recording is running until 21:30. Stop it and watch?",
            holdsStreamText(EnglishTexts, "", Instant.parse("2026-11-22T21:30:00Z"), ZoneOffset.UTC, hidden = true),
        )
    }

    @Test fun lockedNotificationIsJustARecording() {
        assertEquals("Recording A recording", io.github.loopholetv.record.notificationText(EnglishTexts, listOf(io.github.loopholetv.record.NoteTitle("A recording"))))
        assertEquals("A recording", io.github.loopholetv.record.notificationText(EnglishTexts, listOf(io.github.loopholetv.record.NoteTitle("", locked = true))))
        assertEquals("Recording News", io.github.loopholetv.record.notificationText(EnglishTexts, listOf(io.github.loopholetv.record.NoteTitle("News"))))
        assertEquals("Recording 2 programmes", io.github.loopholetv.record.notificationText(EnglishTexts, listOf(io.github.loopholetv.record.NoteTitle("News"), io.github.loopholetv.record.NoteTitle("Film"))))
    }

    @Test fun holdsStreamQuestion() {
        assertEquals(
            "Recording News until 21:30. Stop the recording and watch?",
            holdsStreamText(EnglishTexts, "News", Instant.parse("2026-11-22T21:30:00Z"), ZoneOffset.UTC),
        )
    }
}
