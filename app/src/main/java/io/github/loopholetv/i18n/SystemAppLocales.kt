package io.github.loopholetv.i18n

import android.app.LocaleManager
import android.content.Context
import android.os.Build
import android.os.LocaleList

/** The system's per-app language, which the TV's own app-language page shows and changes. */
interface SystemAppLocales {
    fun get(): LocaleList

    fun set(locales: LocaleList)
}

/** [LocaleManager] on Android 13 and later; before that there is no per-app language (empty, no-op). */
class PlatformAppLocales(context: Context) : SystemAppLocales {
    private val app = context.applicationContext

    override fun get(): LocaleList =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            app.getSystemService(LocaleManager::class.java)?.applicationLocales ?: LocaleList.getEmptyLocaleList()
        } else {
            LocaleList.getEmptyLocaleList()
        }

    override fun set(locales: LocaleList) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            app.getSystemService(LocaleManager::class.java)?.applicationLocales = locales
        }
    }
}
