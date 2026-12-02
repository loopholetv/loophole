package io.github.loopholetv.i18n

import io.github.loopholetv.data.settings.AppLanguage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Applies the language setting now and whenever it changes. A language chosen on the TV's own
 * app-language page since the last start is adopted into the setting first ([store]), so the stored
 * one does not overwrite it. [onApplied] runs after each change.
 */
class LanguageFollower(
    private val scope: CoroutineScope,
    private val appLocale: AppLocale,
    private val language: Flow<AppLanguage>,
    private val store: suspend (AppLanguage) -> Unit,
    private val onApplied: () -> Unit = {},
) {
    fun start() {
        val chosen = appLocale.systemChoice()
        scope.launch {
            // If it can't be stored, the stored language still applies below.
            if (chosen != null) store(chosen)
            language.distinctUntilChanged().collect {
                appLocale.apply(it)
                onApplied()
            }
        }
    }
}
