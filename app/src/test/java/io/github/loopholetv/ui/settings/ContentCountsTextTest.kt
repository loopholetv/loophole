package io.github.loopholetv.ui.settings

import io.github.loopholetv.i18n.EnglishTexts
import io.github.loopholetv.i18n.inLocale
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class ContentCountsTextTest {
    private val en = EnglishTexts

    @Test fun channelsOnlyKeepsTheExistingWording() = assertEquals("1,360 channels", contentCounts(en, 1360, 0, 0))

    @Test fun singularForms() = assertEquals("1 channel · 1 film · 1 show", contentCounts(en, 1, 1, 1))

    @Test fun allThreeParts() = assertEquals("120 channels · 850 films · 40 shows", contentCounts(en, 120, 850, 40))

    @Test fun filmsOnlyPlaylistDoesNotSayZeroChannels() = assertEquals("850 films", contentCounts(en, 0, 850, 0))

    @Test fun showsAndFilmsWithoutChannels() = assertEquals("1,200 films · 3 shows", contentCounts(en, 0, 1200, 3))

    @Test fun emptyPlaylistStillSaysZeroChannels() = assertEquals("0 channels", contentCounts(en, 0, 0, 0))

    @Test fun groupingFollowsTheLanguage() {
        val german = EnglishTexts.inLocale(Locale.GERMAN)
        assertEquals("1.360 channels", channelsGrouped(german, 1360))
        assertEquals("1,360 channels", channelsGrouped(en, 1360))
        assertEquals("1.200 films · 3 shows", contentCounts(german, 0, 1200, 3))
    }
}
