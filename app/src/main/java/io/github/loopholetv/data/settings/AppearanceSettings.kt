package io.github.loopholetv.data.settings

import androidx.annotation.StringRes
import io.github.loopholetv.R

/** The colour set the app draws with. */
enum class AppTheme(@StringRes val labelRes: Int) {
    DARK_TEAL(R.string.settings_theme_dark_teal_value),
    SLATE_BLUE(R.string.settings_theme_slate_blue_value),
    LIGHT(R.string.settings_theme_light_value),
    BLACK(R.string.settings_theme_black_value),
}

/** Scales all text; [factor] multiplies the system font scale. */
enum class TextSize(@StringRes val labelRes: Int, val factor: Float) {
    SMALL(R.string.settings_text_size_small_value, 0.9f),
    NORMAL(R.string.settings_text_size_normal_value, 1f),
    LARGE(R.string.settings_text_size_large_value, 1.15f),
    EXTRA_LARGE(R.string.settings_text_size_extra_large_value, 1.3f),
}

/** Scales the height of a guide row; [factor] multiplies the normal height. */
enum class GuideRowHeight(@StringRes val labelRes: Int, val factor: Float) {
    COMPACT(R.string.settings_row_height_compact_value, 0.82f),
    NORMAL(R.string.settings_row_height_normal_value, 1f),
    LARGE(R.string.settings_row_height_large_value, 1.25f),
}

/** How see-through the player panels are. */
enum class PanelOpacity(@StringRes val labelRes: Int) {
    SOLID(R.string.settings_panel_solid_value),
    LIGHT(R.string.settings_panel_light_value),
    MEDIUM(R.string.settings_panel_medium_value),
    STRONG(R.string.settings_panel_strong_value),
}

/** Seconds the player panel stays up before it hides. */
val PANEL_HIDE_SECONDS = listOf(3, 5, 8, 15)

const val DEFAULT_PANEL_HIDE_SECONDS = 5

/** How the app looks. The defaults are the original look. */
data class AppearanceSettings(
    val theme: AppTheme = AppTheme.DARK_TEAL,
    val textSize: TextSize = TextSize.NORMAL,
    val rowHeight: GuideRowHeight = GuideRowHeight.NORMAL,
    val showLogos: Boolean = true,
    val showNumbers: Boolean = true,
    val panelOpacity: PanelOpacity = PanelOpacity.LIGHT,
    /** One of [PANEL_HIDE_SECONDS]. */
    val panelHideSeconds: Int = DEFAULT_PANEL_HIDE_SECONDS,
    val language: AppLanguage = AppLanguage.FOLLOW_TV,
) {
    val panelHideMs: Long get() = panelHideSeconds * 1000L
}
