package io.github.loopholetv.i18n

import android.content.Context
import androidx.core.content.edit
import io.github.loopholetv.data.settings.AppLanguage

/**
 * A synchronous copy of the language setting, readable before the settings store has loaded
 * (while the app, an activity or a service attaches, or for a reminder raised at boot). The
 * settings store stays the source of truth; this is rewritten whenever the language is applied.
 */
class LanguageMirror(context: Context) {
    private val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun read(): AppLanguage {
        val name = prefs.getString(KEY_LANGUAGE, null) ?: return AppLanguage.FOLLOW_TV
        return AppLanguage.entries.firstOrNull { it.name == name } ?: AppLanguage.FOLLOW_TV
    }

    fun write(language: AppLanguage) {
        prefs.edit { putString(KEY_LANGUAGE, language.name) }
    }

    /** The language tags last given to the system's per-app language (empty for none); null if never. */
    var pushed: String?
        get() = prefs.getString(KEY_PUSHED, null)
        set(value) {
            prefs.edit { putString(KEY_PUSHED, value) }
        }

    private companion object {
        const val FILE = "app_language"
        const val KEY_LANGUAGE = "language"
        const val KEY_PUSHED = "pushed"
    }
}
