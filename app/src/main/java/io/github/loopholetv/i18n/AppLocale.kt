package io.github.loopholetv.i18n

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import io.github.loopholetv.data.settings.AppLanguage
import java.util.Locale

/**
 * Wraps [base] in the chosen language as it attaches, before Android 13 (where the system has no
 * per-app language). From 13 on, and when following the TV, [base] is returned as it is. Only the
 * starting language: live reads go through [AppLocale].
 */
fun wrapForLanguage(base: Context, sdk: Int = Build.VERSION.SDK_INT): Context {
    if (sdk >= Build.VERSION_CODES.TIRAMISU) return base
    val language = LanguageMirror(base).read()
    val current = base.resources.configuration.locales
    val wanted = localesFor(language, current, sdk)
    // Following the TV changes nothing, unless the TV is Arabic and its digits need to be Western.
    if (language == AppLanguage.FOLLOW_TV && wanted == current) return base
    return base.localized(wanted)
}

/**
 * The app's language, applied everywhere outside the screen: the process default, the system's
 * per-app language, and localized contexts for services, notifications and Views. Starts from
 * [mirror], so it is right before the settings have loaded.
 */
class AppLocale(
    private val app: Context,
    private val mirror: LanguageMirror,
    private val platform: SystemAppLocales,
    private val systemLocales: () -> LocaleList = { Resources.getSystem().configuration.locales },
) {
    @Volatile
    private var current: AppLanguage = mirror.read()

    @Volatile
    private var cached: CachedContext? = null

    private class CachedContext(val base: Context, val baseConfig: Configuration, val locales: LocaleList, val context: Context)

    val language: AppLanguage get() = current

    fun locales(): LocaleList = localesFor(current, systemLocales())

    fun locale(): Locale = westernDigits(locales()[0] ?: Locale.getDefault())

    /** [base] in the app's language; reused while the base, its configuration and the locales stay the same. */
    fun context(base: Context = app): Context {
        val locales = locales()
        val baseConfig = base.resources.configuration
        cached?.let { if (it.base === base && it.baseConfig == baseConfig && it.locales == locales) return it.context }
        return base.localized(locales).also { cached = CachedContext(base, Configuration(baseConfig), locales, it) }
    }

    /** The app's text in its language now; read it when the text is built, not before. */
    fun texts(): Texts = ResourcesTexts(context().resources)

    /**
     * Sets the process default to the app's locales again. Before Android 13 the framework resets it
     * to the application's starting locale on every configuration change.
     */
    fun restoreDefault() {
        val locales = locales()
        if (!locales.isEmpty) LocaleList.setDefault(locales)
    }

    fun apply(language: AppLanguage) {
        current = language
        mirror.write(language)
        restoreDefault()
        val target = if (language == AppLanguage.FOLLOW_TV) LocaleList.getEmptyLocaleList() else locales()
        // Recorded first: the system's change comes back as a configuration change that reads it.
        mirror.pushed = target.toLanguageTags()
        // A regional pick from the TV's own page (es-MX) stays when the same language is pushed (es).
        if (!sameLanguages(platform.get(), target)) platform.set(target)
    }

    /**
     * On Android 13 and later, the language chosen on the TV's own app-language page when it
     * differs from what was last pushed and from the current setting (an empty list is
     * [AppLanguage.FOLLOW_TV]); otherwise null.
     */
    fun systemChoice(): AppLanguage? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        val now = platform.get()
        if (now.toLanguageTags() == (mirror.pushed ?: "")) return null
        val chosen = if (now.isEmpty) AppLanguage.FOLLOW_TV else AppLanguage.fromLocale(now[0])
        return chosen.takeIf { it != current }
    }
}

/** Whether [a] and [b] list the same languages in the same order, whatever their regions or extensions. */
private fun sameLanguages(a: LocaleList, b: LocaleList): Boolean =
    a.size() == b.size() && (0 until a.size()).all { a[it].language == b[it].language }
