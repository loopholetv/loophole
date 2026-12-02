package io.github.loopholetv.i18n

import android.content.Context
import android.os.LocaleList
import androidx.test.core.app.ApplicationProvider
import io.github.loopholetv.data.settings.AppLanguage
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Locale

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class LanguageFollowerTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var savedList: LocaleList
    private lateinit var savedLocale: Locale

    private class FakeSystemLocales : SystemAppLocales {
        var list: LocaleList = LocaleList.getEmptyLocaleList()
        override fun get(): LocaleList = list
        override fun set(locales: LocaleList) { list = locales }
    }

    private val platform = FakeSystemLocales()
    private val appLocale = AppLocale(context, LanguageMirror(context), platform, systemLocales = { LocaleList.forLanguageTags("sv-SE") })

    @Before fun save() {
        savedList = LocaleList.getDefault()
        savedLocale = Locale.getDefault()
    }

    @After fun restore() {
        LocaleList.setDefault(savedList)
        Locale.setDefault(savedLocale)
    }

    private fun TestScope.follower(language: MutableStateFlow<AppLanguage>, stored: MutableList<AppLanguage>, applied: () -> Unit = {}) =
        LanguageFollower(backgroundScope, appLocale, language, store = { stored += it; language.value = it }, onApplied = applied)

    @Test fun aSettingsChangeUpdatesTheLocale() = runTest {
        val language = MutableStateFlow(AppLanguage.FOLLOW_TV)
        var applied = 0
        follower(language, mutableListOf()) { applied++ }.start()
        runCurrent()
        assertEquals("sv", appLocale.locale().language)
        language.value = AppLanguage.GERMAN
        runCurrent()
        assertEquals("de", appLocale.locale().language)
        assertEquals(2, applied)
    }

    @Test fun aLanguageChosenOnTheTvPageBecomesTheSetting() = runTest {
        platform.list = LocaleList.forLanguageTags("fr")
        val language = MutableStateFlow(AppLanguage.FOLLOW_TV)
        val stored = mutableListOf<AppLanguage>()
        follower(language, stored).start()
        runCurrent()
        assertEquals(listOf(AppLanguage.FRENCH), stored)
        assertEquals("fr", appLocale.locale().language)
    }

    @Test fun nothingIsStoredWhenTheTvPageHasNotChanged() = runTest {
        val stored = mutableListOf<AppLanguage>()
        follower(MutableStateFlow(AppLanguage.SPANISH), stored).start()
        runCurrent()
        assertEquals(emptyList<AppLanguage>(), stored)
        assertEquals("es", appLocale.locale().language)
    }
}
