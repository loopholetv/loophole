package io.github.loopholetv.ui.settings

import java.util.Locale
import io.github.loopholetv.R
import io.github.loopholetv.data.net.UserAgents
import io.github.loopholetv.i18n.inLocale
import io.github.loopholetv.data.tmdb.KeyStatus
import io.github.loopholetv.i18n.EnglishTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SettingsTextsTest {
    @Test fun appearanceRowsInOrder() {
        assertEquals(
            listOf("Language", "Theme", "Text size", "Guide row height", "Channel logos", "Channel numbers", "Player panel", "Hide player panel after"),
            AppearanceRow.entries.map { EnglishTexts.get(it.labelRes) },
        )
    }

    @Test fun hideAfterTexts() {
        assertEquals(
            listOf("3 seconds", "5 seconds", "8 seconds", "15 seconds"),
            io.github.loopholetv.data.settings.PANEL_HIDE_SECONDS.map { hideAfterText(EnglishTexts, it) },
        )
    }

    @Test fun settingsSectionIsCalledCompanion() {
        assertEquals("Companion", EnglishTexts.get(SettingsPage.Phone.titleRes()))
    }

    @Test fun sectionTitlesInEnglish() {
        val titles = listOf(
            SettingsPage.Sections to "Settings", SettingsPage.General to "General", SettingsPage.Playlists to "Playlists",
            SettingsPage.Epg to "EPG", SettingsPage.Playback to "Playback", SettingsPage.Recordings to "Recordings & reminders",
            SettingsPage.Details to "Film and show details", SettingsPage.Remote to "Remote control", SettingsPage.Appearance to "Appearance",
            SettingsPage.Parental to "Parental controls", SettingsPage.About to "About",
            SettingsPage.RemoteButtons(BindingContext.PLAYER) to "Player buttons", SettingsPage.RemoteButtons(BindingContext.GUIDE) to "Guide buttons",
        )
        titles.forEach { (page, english) -> assertEquals(english, EnglishTexts.get(page.titleRes())) }
        assertEquals(listOf("Other"), DISABLED_SECTIONS.map { EnglishTexts.get(it) })
    }

    @Test fun detailsCopyIsExact() {
        assertEquals("TMDB key", EnglishTexts.get(R.string.details_key))
        assertEquals("Remove key", EnglishTexts.get(R.string.details_remove_key_action))
        assertEquals("Get a free key at themoviedb.org → Settings → API", EnglishTexts.get(R.string.details_key_hint))
        assertEquals("This product uses the TMDB API but is not endorsed or certified by TMDB.", EnglishTexts.get(R.string.details_credit))
    }

    @Test fun openOnSupportingTexts() {
        assertEquals("Needs Display over other apps", openOnSupporting(EnglishTexts, enabled = true, needsOverlay = true, base = "Base"))
        assertEquals("Base", openOnSupporting(EnglishTexts, enabled = false, needsOverlay = true, base = "Base"))
        assertEquals("Base", openOnSupporting(EnglishTexts, enabled = true, needsOverlay = false, base = "Base"))
        assertNull(openOnSupporting(EnglishTexts, enabled = true, needsOverlay = false, base = null))
    }

    @Test fun intervalsDaysAndSwitches() {
        assertEquals("Off", intervalText(EnglishTexts, 0))
        assertEquals("Every 12 hours", intervalText(EnglishTexts, 12))
        assertEquals("On", onOff(EnglishTexts, true))
        assertEquals("Off", onOff(EnglishTexts, false))
        assertEquals("Default", userAgentText(EnglishTexts, " "))
        assertEquals("Mozilla", userAgentText(EnglishTexts, " Mozilla "))
        assertEquals("Default (${UserAgents.default("1.2")})", generalUserAgentText(EnglishTexts, null, "1.2"))
    }

    @Test fun languageNamesAreWrittenInTheLanguageShown() {
        assertEquals("German", languageName(EnglishTexts, "de"))
        assertEquals("Norwegian", languageName(EnglishTexts, "no"))
        assertEquals("Chinese", languageName(EnglishTexts, "zh"))
        assertEquals("xx", languageName(EnglishTexts, "xx"))
        assertEquals("Deutsch", languageName(EnglishTexts.inLocale(Locale.GERMAN), "de"))
        assertEquals("Español", languageName(EnglishTexts.inLocale(Locale.forLanguageTag("es")), "es"))
    }

    @Test fun keyStatusWords() {
        assertNull(keyStatusText(EnglishTexts, KeyStatus.NONE))
        assertEquals("Checking…", keyStatusText(EnglishTexts, KeyStatus.CHECKING))
        assertEquals("Working", keyStatusText(EnglishTexts, KeyStatus.WORKING))
        assertEquals("Key not accepted", keyStatusText(EnglishTexts, KeyStatus.BAD_KEY))
        assertEquals("Couldn't reach TMDB", keyStatusText(EnglishTexts, KeyStatus.UNREACHABLE))
    }

    @Test fun keyIsMaskedToItsLastFour() {
        assertEquals("••••cdef", maskedTmdbKey(EnglishTexts, " 0123456789abcdef0123456789abcdef "))
        assertEquals("Not set", maskedTmdbKey(EnglishTexts, ""))
        assertEquals("••••", maskedTmdbKey(EnglishTexts, "ab"))
    }
}
