package io.github.loopholetv.i18n

import io.github.loopholetv.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class StoredNamesTest {
    /** A stand-in for another language: every text is marked, so a translated result differs from the raw one. */
    private val german = object : Texts {
        override val locale: Locale = Locale.GERMAN
        override fun get(id: Int, vararg args: Any) = "de:$id:${args.joinToString(",")}"
        override fun plural(id: Int, count: Int, vararg args: Any) = "de:$id:$count"
    }

    @Test fun storedEnglishEqualsItsResource() {
        assertEquals(EnglishTexts.get(R.string.common_uncategorised), UNCATEGORISED)
        assertEquals(EnglishTexts.get(R.string.vod_episode_default_name, 7), "Episode 7")
    }

    @Test fun theDefaultGroupNameIsTranslated() {
        val shown = groupText(UNCATEGORISED)
        assertEquals(UiText.Res(R.string.common_uncategorised), shown)
        assertEquals("de:${R.string.common_uncategorised}:", shown.resolve(german))
        assertEquals("Uncategorised", shown.resolve(EnglishTexts))
    }

    @Test fun otherGroupNamesStayAsTheyAre() {
        assertEquals(UiText.Raw("News"), groupText("News"))
        assertEquals(UiText.Raw("uncategorised"), groupText("uncategorised"))
        assertEquals("News", groupText("News").resolve(german))
    }

    @Test fun theDefaultEpisodeNameIsTranslatedWithItsNumber() {
        val shown = episodeNameText("Episode 12")
        assertEquals(UiText.Res(R.string.vod_episode_default_name, listOf(12)), shown)
        assertEquals("de:${R.string.vod_episode_default_name}:12", shown.resolve(german))
        assertEquals("Episode 12", shown.resolve(EnglishTexts))
    }

    @Test fun otherEpisodeNamesStayAsTheyAre() {
        for (name in listOf("Pilot", "Episode", "Episode 3: Return", "episode 3", "Episode x")) {
            assertEquals(UiText.Raw(name), episodeNameText(name))
        }
        assertTrue(episodeNameText("Pilot").resolve(german) == "Pilot")
    }

    @Test fun renamingStartsFromTheStoredName() {
        assertEquals(UNCATEGORISED, storedGroupName(groupText(UNCATEGORISED)))
        assertEquals("News", storedGroupName(groupText("News")))
        assertEquals(null, storedGroupName(UiText.Res(R.string.common_favourites)))
    }
}
