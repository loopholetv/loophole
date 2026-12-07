package io.github.loopholetv.ui.recordings

import io.github.loopholetv.i18n.EnglishTexts
import io.github.loopholetv.record.Use
import org.junit.Assert.assertEquals
import org.junit.Test

class PromptCardsMultiviewTest {
    @Test fun warningStopsForMultiviewUsesItsLine() {
        assertEquals("This will close one of your Multiview pictures.", warningStops(EnglishTexts, Use.MULTIVIEW))
    }
}
