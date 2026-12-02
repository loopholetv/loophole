package io.github.loopholetv.i18n

import android.content.Context
import android.os.LocaleList
import androidx.test.core.app.ApplicationProvider
import io.github.loopholetv.R
import io.github.loopholetv.data.settings.AppLanguage
import io.github.loopholetv.ui.guide.GuideFormat
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Instant
import java.time.LocalDate
import java.time.MonthDay
import java.time.ZoneOffset
import java.util.Locale

/** Arabic writes every number and date the app formats with 0-9, like the remote's buttons. */
@RunWith(RobolectricTestRunner::class)
class ArabicDigitsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var saved: Locale

    @Before fun save() { saved = Locale.getDefault() }

    @After fun restore() { Locale.setDefault(saved) }

    private fun arabic(): Texts = ResourcesTexts(context.localized(localesFor(AppLanguage.ARABIC, LocaleList.getEmptyLocaleList())).resources)

    /** No Arabic-Indic or extended Arabic-Indic digit, and no Arabic decimal or thousands mark. */
    private fun assertWestern(what: String, text: String) {
        val bad = text.filter { it in '٠'..'٩' || it in '۰'..'۹' || it == '٫' || it == '٬' }
        assertEquals("$what has non-Western digits: $text", "", bad)
        assertTrue("$what has a digit: $text", text.any { it in '0'..'9' })
    }

    private fun following(tags: String): Texts =
        ResourcesTexts(context.localized(localesFor(AppLanguage.FOLLOW_TV, LocaleList.forLanguageTags(tags))).resources)

    @Test fun followingAnArabicTvAsksForLatinDigitsAndLeavesOtherLanguagesAlone() {
        val list = localesFor(AppLanguage.FOLLOW_TV, LocaleList.forLanguageTags("ar-EG,en"))
        assertEquals("latn", list[0].getUnicodeLocaleType("nu"))
        assertEquals("ar", list[0].language)
        assertEquals("EG", list[0].country)
        assertEquals("en", list[1].toLanguageTag())
        assertEquals("latn", localesFor(AppLanguage.FOLLOW_TV, LocaleList.forLanguageTags("ar-SA"))[0].getUnicodeLocaleType("nu"))
        assertEquals("sv-SE,de-DE", localesFor(AppLanguage.FOLLOW_TV, LocaleList.forLanguageTags("sv-SE,de-DE")).toLanguageTags())
    }

    @Test fun followingAnArabicTvWritesWesternDigits() {
        for (tag in listOf("ar", "ar-EG", "ar-SA", "ar-EG-u-nu-arab")) {
            val t = following(tag)
            assertWestern("$tag plural", t.plural(R.plurals.common_minutes_left, 1360))
            assertWestern("$tag number", UiText.Number(1360).resolve(t))
            assertWestern("$tag size", UiText.Size(1_610_612_736L).resolve(t))
        }
    }

    @Test fun theDigitCheckCatchesArabicIndicDigits() {
        val arabicIndic = String.format(Locale.forLanguageTag("ar-EG-u-nu-arab"), "%d", 1360)
        val failed = runCatching { assertWestern("arab", arabicIndic) }.exceptionOrNull()
        assertTrue("the helper must reject $arabicIndic", failed is AssertionError)
    }

    @Test fun beforeAndroid13FollowingAnArabicTvStartsWithWesternDigits() {
        val tv = context.localized(LocaleList.forLanguageTags("ar-EG"))
        val wrapped = wrapForLanguage(tv, sdk = 28)
        assertEquals("latn", wrapped.resources.configuration.locales[0].getUnicodeLocaleType("nu"))
        assertSame(context, wrapForLanguage(context, sdk = 28))
    }

    @Test fun theArabicLocaleAsksForLatinDigits() {
        assertEquals("latn", arabic().locale.getUnicodeLocaleType("nu"))
    }

    @Test fun pluralCountsUseWesternDigits() {
        val t = arabic()
        for (n in listOf(0, 1, 2, 3, 11, 100, 1360)) assertWestern("plural $n", t.plural(R.plurals.common_minutes_left, n))
    }

    @Test fun groupedNumbersUseWesternDigits() {
        val text = UiText.Number(1360).resolve(arabic())
        assertWestern("number", text)
        assertEquals("1,360", text)
    }

    @Test fun sizesUseWesternDigits() {
        val t = arabic()
        for (bytes in listOf(1_610_612_736L, 12_884_901_888L, 735_000_000L, 5_000L)) assertWestern("size $bytes", UiText.Size(bytes).resolve(t))
        assertTrue(UiText.Size(1_610_612_736L).resolve(t).contains("1.5"))
    }

    @Test fun guideTimesAndDatesUseWesternDigits() {
        val t = arabic()
        val at = Instant.parse("2026-12-02T20:45:00Z")
        for (is24 in listOf(true, false)) {
            val format = GuideFormat(is24, ZoneOffset.UTC, t.locale, t.get(R.string.format_day_date))
            assertWestern("time", format.time(at))
            assertWestern("date", format.date(at))
            assertWestern("day", format.headerDay(t, LocalDate.of(2026, 12, 9), LocalDate.of(2026, 12, 2)))
        }
    }

    @Test fun momentsAndDaysUseWesternDigits() {
        val t = arabic()
        assertWestern("moment", UiText.Moment(Instant.parse("2026-12-02T20:45:00Z"), ZoneOffset.UTC, R.string.format_day_date).resolve(t))
        assertWestern("updated", UiText.Moment(Instant.parse("2026-12-02T20:45:00Z"), ZoneOffset.UTC, R.string.format_updated).resolve(t))
        assertWestern("expires", UiText.Moment(Instant.parse("2026-12-02T20:45:00Z"), ZoneOffset.UTC, R.string.format_expires).resolve(t))
        assertWestern("day", UiText.Day(MonthDay.of(12, 2), R.string.format_day_month).resolve(t))
    }

    private fun assertNoExtension(what: String, list: LocaleList) {
        for (i in 0 until list.size()) assertFalse("$what has an extension: ${list[i].toLanguageTag()}", "-u-" in list[i].toLanguageTag())
    }

    @Test fun beforeAndroid9NoLocaleInTheConfigurationHasAnExtension() {
        for (sdk in listOf(25, 26, 27)) {
            val arabic = localesFor(AppLanguage.ARABIC, LocaleList.getEmptyLocaleList(), sdk)
            assertEquals("ar", arabic.toLanguageTags())
            val following = localesFor(AppLanguage.FOLLOW_TV, LocaleList.forLanguageTags("ar-EG,en"), sdk)
            assertEquals("ar-EG,en", following.toLanguageTags())
            assertNoExtension("sdk $sdk arabic", arabic)
            assertNoExtension("sdk $sdk following", following)
        }
    }

    @Test fun fromAndroid9TheWesternDigitsExtensionIsKept() {
        for (sdk in listOf(28, 33)) {
            assertEquals("latn", localesFor(AppLanguage.ARABIC, LocaleList.getEmptyLocaleList(), sdk)[0].getUnicodeLocaleType("nu"))
            assertEquals("latn", localesFor(AppLanguage.FOLLOW_TV, LocaleList.forLanguageTags("ar-EG,en"), sdk)[0].getUnicodeLocaleType("nu"))
        }
    }

    @Test fun textsFormatWithWesternDigitsWhateverTheConfigurationCarries() {
        // The plain locales are what Android 7.1-8.1 gets; the extension ones are Android 9 and later.
        for (tag in listOf("ar", "ar-EG", "ar-u-nu-latn")) {
            val t = ResourcesTexts(context.localized(LocaleList.forLanguageTags(tag)).resources)
            assertWestern("$tag plural", t.plural(R.plurals.common_minutes_left, 1360))
            assertWestern("$tag number", UiText.Number(1360).resolve(t))
            assertWestern("$tag size", UiText.Size(1_610_612_736L).resolve(t))
        }
    }
}
