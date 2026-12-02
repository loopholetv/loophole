package io.github.loopholetv.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.tv.material3.ColorScheme
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Typography
import androidx.tv.material3.darkColorScheme
import androidx.tv.material3.lightColorScheme
import io.github.loopholetv.data.settings.AppearanceSettings
import io.github.loopholetv.i18n.ProvideAppLocale

val LocalLoopholeColors = staticCompositionLocalOf { Palettes.DarkTeal }

val LocalAppearance = staticCompositionLocalOf { AppearanceSettings() }

/** The colours of the current theme, read from the composition. */
object Tokens {
    val Background: Color @Composable @ReadOnlyComposable get() = LocalLoopholeColors.current.background
    val Surface: Color @Composable @ReadOnlyComposable get() = LocalLoopholeColors.current.surface
    val SurfaceDim: Color @Composable @ReadOnlyComposable get() = LocalLoopholeColors.current.surfaceDim
    val SurfaceRaised: Color @Composable @ReadOnlyComposable get() = LocalLoopholeColors.current.surfaceRaised
    val Outline: Color @Composable @ReadOnlyComposable get() = LocalLoopholeColors.current.outline
    val Accent: Color @Composable @ReadOnlyComposable get() = LocalLoopholeColors.current.accent
    val AccentLight: Color @Composable @ReadOnlyComposable get() = LocalLoopholeColors.current.accentLight
    val OnBackground: Color @Composable @ReadOnlyComposable get() = LocalLoopholeColors.current.onBackground
    val Error: Color @Composable @ReadOnlyComposable get() = LocalLoopholeColors.current.error
    val Muted: Color @Composable @ReadOnlyComposable get() = LocalLoopholeColors.current.muted
    val FocusFill: Color @Composable @ReadOnlyComposable get() = LocalLoopholeColors.current.focusFill
    val OnFocus: Color @Composable @ReadOnlyComposable get() = LocalLoopholeColors.current.onFocus
}

internal fun colorSchemeOf(c: LoopholeColors): ColorScheme =
    if (c.isLight) {
        lightColorScheme(
            primary = c.accent,
            onPrimary = c.onFocus,
            secondary = c.accentLight,
            background = c.background,
            onBackground = c.onBackground,
            surface = c.surface,
            onSurface = c.onBackground,
            surfaceVariant = c.surfaceRaised,
            onSurfaceVariant = c.muted,
            border = c.outline,
        )
    } else {
        darkColorScheme(
            primary = c.accent,
            onPrimary = c.onFocus,
            secondary = c.accentLight,
            background = c.background,
            onBackground = c.onBackground,
            surface = c.surface,
            onSurface = c.onBackground,
            surfaceVariant = c.surfaceRaised,
            onSurfaceVariant = c.muted,
            border = c.outline,
        )
    }

/** Provides [colors] to [Tokens] and to the Material scheme. */
@Composable
fun ProvideColors(colors: LoopholeColors, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalLoopholeColors provides colors) {
        // tv-material3 defaults already meet TV minimums (title >= 20sp, body >= 14sp).
        MaterialTheme(colorScheme = remember(colors) { colorSchemeOf(colors) }, typography = Typography(), content = content)
    }
}

/** The dark colours the player screens keep in every theme. */
@Composable
fun OverlayTheme(content: @Composable () -> Unit) = ProvideColors(OverlayColors, content)

/** The app's look and language: [appearance]'s language is applied first, so everything inside reads it. */
@Composable
fun LoopholeTheme(appearance: AppearanceSettings = AppearanceSettings(), content: @Composable () -> Unit) {
    ProvideAppLocale(appearance.language) {
        CompositionLocalProvider(LocalAppearance provides appearance, LocalSizes provides sizesFor(appearance)) {
            ProvideTextScale { ProvideColors(Palettes.of(appearance.theme), content) }
        }
    }
}
