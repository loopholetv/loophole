package io.github.loopholetv.i18n

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import android.view.View
import androidx.test.core.app.ApplicationProvider
import io.github.loopholetv.data.settings.AppLanguage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
class AppLocaleTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val tv = LocaleList.forLanguageTags("sv-SE,de-DE")
    private lateinit var savedList: LocaleList
    private lateinit var savedLocale: Locale

    /** Stands in for the TV's per-app language store. */
    private class FakeSystemLocales : SystemAppLocales {
        var list: LocaleList = LocaleList.getEmptyLocaleList()
        var sets = 0
        override fun get(): LocaleList = list
        override fun set(locales: LocaleList) {
            sets++
            list = locales
        }
    }

    private val platform = FakeSystemLocales()

    private fun appLocale() = AppLocale(context, LanguageMirror(context), platform, systemLocales = { tv })

    @Before
    fun save() {
        savedList = LocaleList.getDefault()
        savedLocale = Locale.getDefault()
    }

    @After
    fun restore() {
        LocaleList.setDefault(savedList)
        Locale.setDefault(savedLocale)
    }

    @Test
    fun followTheTvPassesTheTvsList() {
        assertEquals(tv, localesFor(AppLanguage.FOLLOW_TV, tv))
        assertEquals(tv, appLocale().locales())
    }

    @Test
    fun eachLanguageResolves() {
        val tags = AppLanguage.entries.drop(1).map { localesFor(it, tv)[0].toLanguageTag() }
        assertEquals(listOf("en", "es", "fr", "de", "it", "pt", "nl", "pl", "tr", "ar-u-nu-latn"), tags)
        AppLanguage.entries.drop(1).forEach { assertEquals(1, localesFor(it, tv).size()) }
    }

    @Test
    fun arabicUsesWesternDigits() {
        assertEquals("1234", String.format(localesFor(AppLanguage.ARABIC, tv)[0], "%d", 1234))
    }

    @Test
    fun fromLocaleMatchesLanguageOnly() {
        assertEquals(AppLanguage.PORTUGUESE, AppLanguage.fromLocale(Locale.forLanguageTag("pt-BR")))
        assertEquals(AppLanguage.ARABIC, AppLanguage.fromLocale(Locale.forLanguageTag("ar-u-nu-latn")))
        assertEquals(AppLanguage.FOLLOW_TV, AppLanguage.fromLocale(Locale.forLanguageTag("sv")))
        assertEquals(AppLanguage.FOLLOW_TV, AppLanguage.fromLocale(null))
    }

    @Test
    fun contextCarriesTheLanguage() {
        val locale = appLocale()
        locale.apply(AppLanguage.GERMAN)
        assertEquals("de", locale.context().resources.configuration.locales[0].language)
        assertEquals(View.LAYOUT_DIRECTION_LTR, locale.context().resources.configuration.layoutDirection)

        locale.apply(AppLanguage.ARABIC)
        assertEquals(View.LAYOUT_DIRECTION_RTL, locale.context().resources.configuration.layoutDirection)
        assertEquals(true, isRtl(locale.locale()))

        locale.apply(AppLanguage.FOLLOW_TV)
        assertEquals(tv, locale.context().resources.configuration.locales)
        assertEquals(View.LAYOUT_DIRECTION_LTR, locale.context().resources.configuration.layoutDirection)
    }

    @Test
    fun contextIsReusedForTheSameLanguage() {
        val locale = appLocale()
        locale.apply(AppLanguage.FRENCH)
        assertSame(locale.context(), locale.context())
    }

    @Test
    fun applySetsTheProcessDefault() {
        appLocale().apply(AppLanguage.FRENCH)
        assertEquals("fr", Locale.getDefault().language)
        assertEquals("fr", LocaleList.getDefault()[0].language)
    }

    @Test
    fun mirrorGivesLanguageBeforeSettingsLoad() {
        LanguageMirror(context).write(AppLanguage.GERMAN)
        val fresh = AppLocale(context, LanguageMirror(context), FakeSystemLocales())
        assertEquals(AppLanguage.GERMAN, fresh.language)
        assertEquals("de", fresh.locale().language)
    }

    @Test
    fun pushesToTheSystem() {
        val locale = appLocale()
        locale.apply(AppLanguage.GERMAN)
        assertEquals(LocaleList.forLanguageTags("de"), platform.list)
        locale.apply(AppLanguage.FOLLOW_TV)
        assertEquals(LocaleList.getEmptyLocaleList(), platform.list)
    }

    @Test
    fun adoptsAChoiceMadeInTheTvSettings() {
        val locale = appLocale()
        locale.apply(AppLanguage.GERMAN)
        assertNull(locale.systemChoice())

        platform.list = LocaleList.forLanguageTags("it")
        assertEquals(AppLanguage.ITALIAN, locale.systemChoice())

        platform.list = LocaleList.forLanguageTags("de")
        assertNull(locale.systemChoice())

        platform.list = LocaleList.getEmptyLocaleList()
        assertEquals(AppLanguage.FOLLOW_TV, locale.systemChoice())
    }

    @Test
    fun theSameLanguageReportedBackIsNoChoice() {
        val locale = appLocale()
        locale.apply(AppLanguage.GERMAN)
        platform.list = LocaleList.forLanguageTags("de-DE")
        assertNull(locale.systemChoice())
        locale.apply(AppLanguage.FOLLOW_TV)
        platform.list = LocaleList.getEmptyLocaleList()
        assertNull(locale.systemChoice())
    }

    @Test
    fun theSystemIsOnlyToldOfAChange() {
        val locale = appLocale()
        locale.apply(AppLanguage.FOLLOW_TV)
        assertEquals(0, platform.sets)
        locale.apply(AppLanguage.GERMAN)
        locale.apply(AppLanguage.GERMAN)
        assertEquals(1, platform.sets)
        locale.apply(AppLanguage.FOLLOW_TV)
        assertEquals(2, platform.sets)
        assertNull(locale.systemChoice())
    }

    @Test
    fun aConfigurationChangeKeepsTheChosenDefault() {
        val locale = appLocale()
        locale.apply(AppLanguage.GERMAN)
        // What the framework does on a configuration change before Android 13.
        LocaleList.setDefault(LocaleList.forLanguageTags("en-US"))
        locale.restoreDefault()
        assertEquals("de", Locale.getDefault().language)
        assertEquals("de", LocaleList.getDefault()[0].language)
    }

    @Test
    fun pushingTheSameLanguageKeepsARegionPickedOnTheTvPage() {
        platform.list = LocaleList.forLanguageTags("es-MX")
        appLocale().apply(AppLanguage.SPANISH)
        assertEquals(0, platform.sets)
        assertEquals("es-MX", platform.list.toLanguageTags())
        appLocale().apply(AppLanguage.FRENCH)
        assertEquals("fr", platform.list.toLanguageTags())
    }

    @Test
    fun onlyTheLanguageIsOverridden() {
        val delta = localeOverride(LocaleList.forLanguageTags("ar-u-nu-latn"))
        assertEquals(LocaleList.forLanguageTags("ar-u-nu-latn"), delta.locales)
        assertEquals(View.LAYOUT_DIRECTION_RTL, delta.layoutDirection)
        assertEquals(0f, delta.fontScale)
        assertEquals(Configuration.UI_MODE_TYPE_UNDEFINED, delta.uiMode)
        assertEquals(Configuration.DENSITY_DPI_UNDEFINED, delta.densityDpi)
        assertEquals(Configuration.SCREEN_WIDTH_DP_UNDEFINED, delta.screenWidthDp)
        val localized = context.localized(LocaleList.forLanguageTags("de"))
        assertEquals(context.resources.configuration.fontScale, localized.resources.configuration.fontScale)
        assertEquals(context.resources.configuration.uiMode, localized.resources.configuration.uiMode)
        assertEquals(context.resources.configuration.densityDpi, localized.resources.configuration.densityDpi)
    }

    @Test
    fun nothingPushedAndNothingChosenIsNoChoice() {
        context.getSharedPreferences("app_language", Context.MODE_PRIVATE).edit().clear().commit()
        assertNull(appLocale().systemChoice())
    }

    @Test
    @Config(sdk = [28])
    fun wrapsTheBaseContextBefore13() {
        LanguageMirror(context).write(AppLanguage.GERMAN)
        assertEquals("de", wrapForLanguage(context).resources.configuration.locales[0].language)
        assertSame(context, wrapForLanguage(context, sdk = 34))

        LanguageMirror(context).write(AppLanguage.FOLLOW_TV)
        assertSame(context, wrapForLanguage(context))
    }

    @Test
    @Config(sdk = [28])
    fun noSystemChoiceBefore13() {
        val locale = appLocale()
        locale.apply(AppLanguage.GERMAN)
        platform.list = LocaleList.forLanguageTags("it")
        assertNull(locale.systemChoice())
    }
}
