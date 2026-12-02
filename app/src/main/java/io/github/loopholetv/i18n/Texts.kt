package io.github.loopholetv.i18n

import android.content.res.Resources
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalResources
import java.util.Locale

/** The app's text in one language, for code that is not a composable (or builds text for later). */
interface Texts {
    /** The locale for dates and numbers that go with this text (Arabic with Western digits). */
    val locale: Locale

    fun get(@StringRes id: Int, vararg args: Any): String

    /** The form of [id] for [count]; with no [args], [count] itself is the only argument. */
    fun plural(@PluralsRes id: Int, count: Int, vararg args: Any): String
}

/** [Texts] read from [res], in whatever language [res] is configured for. */
class ResourcesTexts(val res: Resources) : Texts {
    override val locale: Locale get() = westernDigits(res.configuration.locales[0] ?: Locale.ROOT)

    // Arguments are formatted here with [locale], not by Resources with the configuration's own
    // locale: before Android 9 that one cannot carry the Western-digits extension.
    override fun get(@StringRes id: Int, vararg args: Any): String =
        if (args.isEmpty()) res.getString(id) else String.format(locale, res.getString(id), *args)

    override fun plural(@PluralsRes id: Int, count: Int, vararg args: Any): String =
        String.format(locale, res.getQuantityString(id, count), *(if (args.isEmpty()) arrayOf<Any>(count) else args))
}

/** The [Texts] of the composition's language; changes when the language does. */
@Composable
fun rememberTexts(): Texts {
    val res = LocalResources.current
    return remember(res) { ResourcesTexts(res) }
}
