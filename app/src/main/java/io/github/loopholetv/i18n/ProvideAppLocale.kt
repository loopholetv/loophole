package io.github.loopholetv.i18n

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.unit.LayoutDirection
import io.github.loopholetv.data.settings.AppLanguage
import java.util.Locale

/**
 * [base] with [res] as its resources. Everything else is [base]'s, so the activity is still found
 * through [baseContext] and [getApplicationContext] is still the app.
 */
class LocaleContext(base: Context, private val res: Resources) : ContextWrapper(base) {
    override fun getResources(): Resources = res
}

private class Localized(val context: Context, val configuration: Configuration, val resources: Resources, val direction: LayoutDirection)

/**
 * Shows [content] in [language] at once: the context, configuration, resources and layout direction
 * all switch in the same frame, so every text redraws without recreating the activity. Following
 * the TV uses the TV's whole language list.
 */
@Composable
fun ProvideAppLocale(language: AppLanguage, content: @Composable () -> Unit) {
    val host = LocalContext.current
    val hostConfig = LocalConfiguration.current
    val localized = remember(language, hostConfig, host) {
        val locales = localesFor(language, Resources.getSystem().configuration.locales).takeUnless { it.isEmpty } ?: hostConfig.locales
        val config = Configuration(hostConfig).apply {
            setLocales(locales)
            setLayoutDirection(locales[0])
        }
        val res = host.createConfigurationContext(config).resources
        val direction = if (isRtl(locales[0])) LayoutDirection.Rtl else LayoutDirection.Ltr
        Localized(LocaleContext(host, res), config, res, direction)
    }
    CompositionLocalProvider(
        LocalContext provides localized.context,
        LocalConfiguration provides localized.configuration,
        LocalResources provides localized.resources,
        LocalLayoutDirection provides localized.direction,
        content = content,
    )
}

/** The locale the composition shows text in, for dates and numbers drawn beside it. */
@Composable
@ReadOnlyComposable
fun appLocale(): Locale = westernDigits(LocalConfiguration.current.locales[0])
