package io.github.loopholetv.data.settings

/** The colour set the app draws with. */
enum class AppTheme(val label: String) {
    DARK_TEAL("Dark teal"),
    SLATE_BLUE("Slate blue"),
    LIGHT("Light"),
    BLACK("Black"),
}

/** Scales all text; [factor] multiplies the system font scale. */
enum class TextSize(val label: String, val factor: Float) {
    SMALL("Small", 0.9f),
    NORMAL("Normal", 1f),
    LARGE("Large", 1.15f),
    EXTRA_LARGE("Extra large", 1.3f),
}

/** Scales the height of a guide row; [factor] multiplies the normal height. */
enum class GuideRowHeight(val label: String, val factor: Float) {
    COMPACT("Compact", 0.82f),
    NORMAL("Normal", 1f),
    LARGE("Large", 1.25f),
}

/** How see-through the player panels are. */
enum class PanelOpacity(val label: String) {
    SOLID("Solid"),
    LIGHT("Light"),
    MEDIUM("Medium"),
    STRONG("Strong"),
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
) {
    val panelHideMs: Long get() = panelHideSeconds * 1000L
}
