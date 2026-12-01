package io.github.loopholetv.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import io.github.loopholetv.data.settings.AppTheme

/** One complete colour set. */
@Immutable
data class LoopholeColors(
    val background: Color,
    val surface: Color,
    /** [surface] at 60 % over [background]: programmes that have ended and can't be played. */
    val surfaceDim: Color,
    val surfaceRaised: Color,
    val outline: Color,
    val accent: Color,
    val accentLight: Color,
    val onBackground: Color,
    val muted: Color,
    val error: Color,
    /** Focused items invert to a pill of this colour with [onFocus] content. */
    val focusFill: Color,
    val onFocus: Color,
    val isLight: Boolean = false,
)

object Palettes {
    val DarkTeal = LoopholeColors(
        background = Color(0xFF0B0C0E),
        surface = Color(0xFF16181B),
        surfaceDim = Color(0xFF121316),
        surfaceRaised = Color(0xFF24272C),
        outline = Color(0xFF3A3E45),
        accent = Color(0xFF0ABAB5),
        accentLight = Color(0xFF81D8D0),
        onBackground = Color(0xFFF4F6F7),
        muted = Color(0xFF9AA0A8),
        error = Color(0xFFFF6B6B),
        focusFill = Color(0xFFF4F6F7),
        onFocus = Color(0xFF0B0C0E),
    )

    val SlateBlue = LoopholeColors(
        background = Color(0xFF1A2029),
        surface = Color(0xFF232B36),
        surfaceDim = Color(0xFF1E2530),
        surfaceRaised = Color(0xFF2E3845),
        outline = Color(0xFF44505F),
        accent = Color(0xFF7FA7E0),
        accentLight = Color(0xFFB3CCF0),
        onBackground = Color(0xFFEEF2F6),
        muted = Color(0xFFA3AEBB),
        error = Color(0xFFFF7A7A),
        focusFill = Color(0xFFEEF2F6),
        onFocus = Color(0xFF1A2029),
    )

    val Light = LoopholeColors(
        background = Color(0xFFF2F4F6),
        surface = Color(0xFFFFFFFF),
        surfaceDim = Color(0xFFE9ECEF),
        surfaceRaised = Color(0xFFE3E7EB),
        outline = Color(0xFFC5CBD2),
        accent = Color(0xFF06706C),
        accentLight = Color(0xFF06736F),
        onBackground = Color(0xFF14171A),
        muted = Color(0xFF5A626C),
        error = Color(0xFFC62828),
        focusFill = Color(0xFF14171A),
        onFocus = Color(0xFFF2F4F6),
        isLight = true,
    )

    val Black = LoopholeColors(
        background = Color(0xFF000000),
        surface = Color(0xFF0D0E10),
        surfaceDim = Color(0xFF08090A),
        surfaceRaised = Color(0xFF1A1C1F),
        outline = Color(0xFF2C2F34),
        accent = Color(0xFF0ABAB5),
        accentLight = Color(0xFF81D8D0),
        onBackground = Color(0xFFF4F6F7),
        muted = Color(0xFF9AA0A8),
        error = Color(0xFFFF6B6B),
        focusFill = Color(0xFFF4F6F7),
        onFocus = Color(0xFF000000),
    )

    fun of(theme: AppTheme): LoopholeColors = when (theme) {
        AppTheme.DARK_TEAL -> DarkTeal
        AppTheme.SLATE_BLUE -> SlateBlue
        AppTheme.LIGHT -> Light
        AppTheme.BLACK -> Black
    }
}

/** The colours of the player screens and their dialogs: dark whatever the theme. */
val OverlayColors: LoopholeColors = Palettes.DarkTeal

/** WCAG contrast ratio of two colours: (lighter + 0.05) / (darker + 0.05) over relative luminance. */
internal fun contrastRatio(a: Color, b: Color): Double {
    val la = a.luminance().toDouble()
    val lb = b.luminance().toDouble()
    return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
}
