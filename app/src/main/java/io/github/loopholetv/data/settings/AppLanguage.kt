package io.github.loopholetv.data.settings

import androidx.annotation.StringRes
import io.github.loopholetv.R
import java.util.Locale

/** The language the app shows its text in: the TV's own, or one chosen here. [tag] is a BCP 47 language. */
enum class AppLanguage(val tag: String?, @StringRes val nameRes: Int) {
    FOLLOW_TV(null, R.string.language_follow_tv),
    ENGLISH("en", R.string.language_name_en),
    SPANISH("es", R.string.language_name_es),
    FRENCH("fr", R.string.language_name_fr),
    GERMAN("de", R.string.language_name_de),
    ITALIAN("it", R.string.language_name_it),
    PORTUGUESE("pt", R.string.language_name_pt),
    DUTCH("nl", R.string.language_name_nl),
    POLISH("pl", R.string.language_name_pl),
    TURKISH("tr", R.string.language_name_tr),
    ARABIC("ar", R.string.language_name_ar),
    ;

    companion object {
        /** The language matching [locale]'s language subtag (region and extensions ignored); [FOLLOW_TV] if none. */
        fun fromLocale(locale: Locale?): AppLanguage {
            val language = locale?.language?.takeIf { it.isNotEmpty() } ?: return FOLLOW_TV
            return entries.firstOrNull { it.tag == language } ?: FOLLOW_TV
        }
    }
}
