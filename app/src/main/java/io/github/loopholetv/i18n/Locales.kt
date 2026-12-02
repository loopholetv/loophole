package io.github.loopholetv.i18n

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import android.view.View
import androidx.core.text.layoutDirection
import io.github.loopholetv.data.settings.AppLanguage
import java.util.Locale

/** Arabic with Western digits, so numbers match the remote's buttons. */
private const val ARABIC_WESTERN_DIGITS = "ar-u-nu-latn"

/**
 * The first Android that reads the `-u-` extension when it matches a configuration's locale to a
 * resource folder. Before it, the extension is packed as a region and script (`ar-Latn-NU`) and
 * `values-ar` never matches, so a Configuration must carry plain locales there.
 */
private const val FIRST_SDK_WITH_UNICODE_EXTENSION = Build.VERSION_CODES.P

/**
 * The locales the app uses for [language]. Following the TV passes the TV's whole list on, so
 * Android's own matching picks the first language the app has; any Arabic in it is written with
 * Western digits too.
 */
fun localesFor(language: AppLanguage, system: LocaleList, sdk: Int = Build.VERSION.SDK_INT): LocaleList = when (language) {
    AppLanguage.FOLLOW_TV -> withWesternArabicDigits(system, sdk)
    AppLanguage.ARABIC ->
        LocaleList.forLanguageTags(if (sdk >= FIRST_SDK_WITH_UNICODE_EXTENSION) ARABIC_WESTERN_DIGITS else "ar")
    else -> LocaleList.forLanguageTags(language.tag)
}

/**
 * [locales] with every Arabic one asking for Western digits (0-9); other languages are unchanged.
 * Before Android 9 they are returned as they are (see [FIRST_SDK_WITH_UNICODE_EXTENSION]); text is
 * formatted with [westernDigits] there instead.
 */
fun withWesternArabicDigits(locales: LocaleList, sdk: Int = Build.VERSION.SDK_INT): LocaleList {
    if (sdk < FIRST_SDK_WITH_UNICODE_EXTENSION) return locales
    if ((0 until locales.size()).none { locales[it].language == "ar" && locales[it].getUnicodeLocaleType("nu") != "latn" }) return locales
    val mapped = Array(locales.size()) { i ->
        val l = locales[i]
        if (l.language == "ar") Locale.Builder().setLocale(l).setUnicodeLocaleKeyword("nu", "latn").build() else l
    }
    return LocaleList(*mapped)
}

/**
 * A context whose resources use [locales], with the layout direction of the first. Only those are
 * overridden, so the context keeps following the base's font scale, UI mode and density.
 */
fun Context.localized(locales: LocaleList): Context = createConfigurationContext(localeOverride(locales))

/** An override that sets only [locales] and their layout direction; every other field is left undefined. */
fun localeOverride(locales: LocaleList): Configuration = Configuration().apply {
    // A new Configuration is already undefined throughout; 0 is the undefined font scale, set explicitly.
    fontScale = 0f
    setLocales(locales)
    setLayoutDirection(locales[0])
}

/** [locale] with Western digits when it is Arabic; any other locale is returned as it is. */
fun westernDigits(locale: Locale): Locale =
    if (locale.language == "ar" && locale.getUnicodeLocaleType("nu") != "latn") {
        Locale.Builder().setLocale(locale).setUnicodeLocaleKeyword("nu", "latn").build()
    } else {
        locale
    }

fun isRtl(locale: Locale): Boolean = locale.layoutDirection == View.LAYOUT_DIRECTION_RTL
