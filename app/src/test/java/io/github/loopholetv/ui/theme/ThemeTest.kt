package io.github.loopholetv.ui.theme

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertTrue
import org.robolectric.annotation.Config
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import io.github.loopholetv.data.settings.TextSize
import io.github.loopholetv.data.settings.AppearanceSettings
import io.github.loopholetv.ui.guide.rememberStripStyle
import java.time.Instant
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import io.github.loopholetv.ui.recordings.CANT_PLAY_RECORDING
import io.github.loopholetv.ui.recordings.Unavailable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.darkColorScheme
import io.github.loopholetv.data.settings.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ThemeTest {
    @get:Rule val compose = createComposeRule()

    private fun c(rgb: Long) = Color(0xFF000000 or rgb)

    private class Read(
        val background: Color, val surface: Color, val surfaceDim: Color, val surfaceRaised: Color,
        val outline: Color, val accent: Color, val accentLight: Color, val onBackground: Color,
        val muted: Color, val error: Color, val focusFill: Color, val onFocus: Color,
    )

    @androidx.compose.runtime.Composable
    private fun readTokens() = Read(
        Tokens.Background, Tokens.Surface, Tokens.SurfaceDim, Tokens.SurfaceRaised, Tokens.Outline,
        Tokens.Accent, Tokens.AccentLight, Tokens.OnBackground, Tokens.Muted, Tokens.Error,
        Tokens.FocusFill, Tokens.OnFocus,
    )

    private fun assertIsDarkTeal(r: Read) {
        val d = Palettes.DarkTeal
        assertEquals(d.background, r.background)
        assertEquals(d.surface, r.surface)
        assertEquals(d.surfaceDim, r.surfaceDim)
        assertEquals(d.surfaceRaised, r.surfaceRaised)
        assertEquals(d.outline, r.outline)
        assertEquals(d.accent, r.accent)
        assertEquals(d.accentLight, r.accentLight)
        assertEquals(d.onBackground, r.onBackground)
        assertEquals(d.muted, r.muted)
        assertEquals(d.error, r.error)
        assertEquals(d.focusFill, r.focusFill)
        assertEquals(d.onFocus, r.onFocus)
    }

    @Test fun darkTealIsTodaysLook() {
        val d = Palettes.DarkTeal
        assertEquals(c(0x0B0C0E), d.background)
        assertEquals(c(0x16181B), d.surface)
        assertEquals(c(0x121316), d.surfaceDim)
        assertEquals(c(0x24272C), d.surfaceRaised)
        assertEquals(c(0x3A3E45), d.outline)
        assertEquals(c(0x0ABAB5), d.accent)
        assertEquals(c(0x81D8D0), d.accentLight)
        assertEquals(c(0xF4F6F7), d.onBackground)
        assertEquals(c(0x9AA0A8), d.muted)
        assertEquals(c(0xFF6B6B), d.error)
        assertEquals(c(0xF4F6F7), d.focusFill)
        assertEquals(c(0x0B0C0E), d.onFocus)
        assertFalse(d.isLight)
        assertEquals(d, Palettes.of(AppTheme.DARK_TEAL))
    }

    @Test fun tokensReadTheProvidedColors() {
        var themed: Read? = null
        var bare: Read? = null
        compose.setContent {
            LoopholeTheme { themed = readTokens() }
            bare = readTokens()
        }
        compose.waitForIdle()
        assertIsDarkTeal(themed!!)
        assertIsDarkTeal(bare!!)
    }

    @Test fun colorSchemeIsUnchanged() {
        val d = Palettes.DarkTeal
        val today = darkColorScheme(
            primary = Color(0xFF0ABAB5), onPrimary = Color(0xFF0B0C0E), secondary = Color(0xFF81D8D0),
            background = Color(0xFF0B0C0E), onBackground = Color(0xFFF4F6F7),
            surface = Color(0xFF16181B), onSurface = Color(0xFFF4F6F7),
            surfaceVariant = Color(0xFF24272C), onSurfaceVariant = Color(0xFF9AA0A8),
            border = Color(0xFF3A3E45),
        )
        // ColorScheme has no equals; its string form lists every field.
        assertEquals(today.toString(), colorSchemeOf(d).toString())
    }

    @Test fun unavailableRecordingReadsTheOverlayPalette() {
        val red = Color.Red
        val allRed = LoopholeColors(red, red, red, red, red, red, red, red, red, red, red, red)
        compose.setContent { ProvideColors(allRed) { Unavailable(onExit = {}) } }
        compose.onNodeWithText(CANT_PLAY_RECORDING).assertIsDisplayed()
        // The text's colour is the overlay's: read it back through the semantics' text layout.
        val result = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(CANT_PLAY_RECORDING).fetchSemanticsNode().config
            .getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(result)
        assertEquals(OverlayColors.onBackground, result.single().layoutInput.style.color)
    }

    @Test fun overlayThemeIgnoresTheOuterPalette() {
        val red = Color.Red
        val allRed = LoopholeColors(red, red, red, red, red, red, red, red, red, red, red, red)
        var onBackground: Color? = null
        var surface: Color? = null
        compose.setContent {
            ProvideColors(allRed) {
                OverlayTheme {
                    onBackground = Tokens.OnBackground
                    surface = MaterialTheme.colorScheme.surface
                }
            }
        }
        compose.waitForIdle()
        assertEquals(OverlayColors.onBackground, onBackground)
        assertEquals(OverlayColors.surface, surface)
    }

    @Test fun stripStyleFollowsThemeChange() {
        var theme by mutableStateOf(AppTheme.DARK_TEAL)
        var text: Int? = null
        compose.setContent {
            LoopholeTheme(AppearanceSettings(theme = theme)) {
                text = rememberStripStyle(remember { mutableStateOf<Instant?>(null) }).textColor
            }
        }
        compose.waitForIdle()
        assertEquals(0xFFF4F6F7.toInt(), text)
        theme = AppTheme.LIGHT
        compose.waitForIdle()
        assertEquals(0xFF14171A.toInt(), text)
    }

    @Test fun overlaysStayDarkInLight() {
        var onBackground: Color? = null
        var surface: Color? = null
        var background: Color? = null
        compose.setContent {
            LoopholeTheme(AppearanceSettings(theme = AppTheme.LIGHT)) {
                OverlayTheme {
                    LoopholeDialog(onDismissRequest = {}) {
                        onBackground = Tokens.OnBackground
                        surface = Tokens.Surface
                        background = MaterialTheme.colorScheme.background
                    }
                }
            }
        }
        compose.waitForIdle()
        assertEquals(OverlayColors.onBackground, onBackground)
        assertEquals(OverlayColors.surface, surface)
        assertEquals(OverlayColors.background, background)
    }

    @Test fun textScaleReachesDialogsOnce() {
        var size by mutableStateOf(TextSize.LARGE)
        var base: Float? = null
        var outside: Float? = null
        var inDialog: Float? = null
        var inNavDialog: Float? = null
        compose.setContent {
            base = LocalConfiguration.current.fontScale
            LoopholeTheme(AppearanceSettings(textSize = size)) {
                outside = LocalDensity.current.fontScale
                LoopholeDialog(onDismissRequest = {}) { inDialog = LocalDensity.current.fontScale }
                val nav = rememberNavController()
                NavHost(nav, startDestination = "screen") {
                    composable("screen") { LaunchedEffect(Unit) { nav.navigate("dialog") } }
                    appDialog("dialog") { inNavDialog = LocalDensity.current.fontScale }
                }
            }
        }
        compose.waitForIdle()
        val b = base!!
        // Applied at the root and again in each dialog, but scaled once: 1.15, not 1.15 × 1.15.
        assertEquals(b * 1.15f, outside!!, 1e-4f)
        assertEquals(b * 1.15f, inDialog!!, 1e-4f)
        assertEquals(b * 1.15f, inNavDialog!!, 1e-4f)
        size = TextSize.EXTRA_LARGE
        compose.waitForIdle()
        assertEquals(b * 1.3f, outside!!, 1e-4f)
        assertEquals(b * 1.3f, inDialog!!, 1e-4f)
        assertEquals(b * 1.3f, inNavDialog!!, 1e-4f)
    }

    @Config(fontScale = 1.3f)
    @Test fun normalTextKeepsTheSystemsNonLinearScale() {
        var systemScale: Float? = null
        var window: Float? = null
        var themed: Float? = null
        compose.setContent {
            systemScale = LocalConfiguration.current.fontScale
            // What the window gives without the theme: Android's own (non-linear) font scaling.
            window = with(Density(LocalContext.current)) { 24.sp.toDp().value }
            LoopholeTheme { themed = with(LocalDensity.current) { 24.sp.toDp().value } }
        }
        compose.waitForIdle()
        assertEquals(1.3f, systemScale!!, 1e-4f)
        // Large text is scaled less than linearly at this font scale.
        assertTrue("window $window", window!! < 24f * 1.3f - 0.5f)
        assertEquals(window!!, themed!!, 1e-3f)
    }
}
