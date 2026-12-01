package io.github.loopholetv.ui.theme

import androidx.compose.ui.graphics.Color
import io.github.loopholetv.data.settings.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PaletteContrastTest {
    private fun c(rgb: Long) = Color(0xFF000000 or rgb)

    private val named: List<Pair<String, LoopholeColors>> =
        AppTheme.values().map { it.name to Palettes.of(it) } + ("OVERLAY" to OverlayColors)

    private fun expect(p: LoopholeColors, bg: Long, surface: Long, dim: Long, raised: Long, outline: Long,
        accent: Long, accentLight: Long, on: Long, muted: Long, error: Long, focus: Long, onFocus: Long) {
        assertEquals(c(bg), p.background)
        assertEquals(c(surface), p.surface)
        assertEquals(c(dim), p.surfaceDim)
        assertEquals(c(raised), p.surfaceRaised)
        assertEquals(c(outline), p.outline)
        assertEquals(c(accent), p.accent)
        assertEquals(c(accentLight), p.accentLight)
        assertEquals(c(on), p.onBackground)
        assertEquals(c(muted), p.muted)
        assertEquals(c(error), p.error)
        assertEquals(c(focus), p.focusFill)
        assertEquals(c(onFocus), p.onFocus)
    }

    @Test fun palettesMatchTheDesign() {
        expect(Palettes.SlateBlue, 0x1A2029, 0x232B36, 0x1E2530, 0x2E3845, 0x44505F,
            0x7FA7E0, 0xB3CCF0, 0xEEF2F6, 0xA3AEBB, 0xFF7A7A, 0xEEF2F6, 0x1A2029)
        expect(Palettes.Light, 0xF2F4F6, 0xFFFFFF, 0xE9ECEF, 0xE3E7EB, 0xC5CBD2,
            0x06706C, 0x06736F, 0x14171A, 0x5A626C, 0xC62828, 0x14171A, 0xF2F4F6)
        expect(Palettes.Black, 0x000000, 0x0D0E10, 0x08090A, 0x1A1C1F, 0x2C2F34,
            0x0ABAB5, 0x81D8D0, 0xF4F6F7, 0x9AA0A8, 0xFF6B6B, 0xF4F6F7, 0x000000)
        assertEquals(Palettes.SlateBlue, Palettes.of(AppTheme.SLATE_BLUE))
        assertEquals(Palettes.Light, Palettes.of(AppTheme.LIGHT))
        assertEquals(Palettes.Black, Palettes.of(AppTheme.BLACK))
        assertEquals(Palettes.DarkTeal, Palettes.of(AppTheme.DARK_TEAL))
    }

    @Test fun textMeetsAaOnEverySurface() {
        for ((name, p) in named) {
            val surfaces = listOf("background" to p.background, "surface" to p.surface,
                "surfaceDim" to p.surfaceDim, "surfaceRaised" to p.surfaceRaised)
            val texts = listOf("onBackground" to p.onBackground, "muted" to p.muted, "accent" to p.accent,
                "accentLight" to p.accentLight, "error" to p.error)
            for ((tn, t) in texts) for ((sn, s) in surfaces) {
                val r = contrastRatio(t, s)
                assertTrue("$name: $tn on $sn is ${"%.2f".format(r)}:1, needs 4.5", r >= 4.5)
            }
        }
    }

    @Test fun focusPillMeetsAa() {
        for ((name, p) in named) {
            val onFill = contrastRatio(p.onFocus, p.focusFill)
            assertTrue("$name: onFocus on focusFill is ${"%.2f".format(onFill)}:1, needs 4.5", onFill >= 4.5)
            val onAccent = contrastRatio(p.onFocus, p.accent)
            assertTrue("$name: onFocus on accent is ${"%.2f".format(onAccent)}:1, needs 4.5", onAccent >= 4.5)
        }
    }

    @Test fun focusStandsOut() {
        for ((name, p) in named) {
            for ((sn, s) in listOf("background" to p.background, "surface" to p.surface)) {
                val r = contrastRatio(p.focusFill, s)
                assertTrue("$name: focusFill against $sn is ${"%.2f".format(r)}:1, needs 3", r >= 3.0)
            }
        }
    }

    @Test fun onlyLightUsesALightScheme() {
        for (t in AppTheme.values()) assertEquals(t.name, t == AppTheme.LIGHT, Palettes.of(t).isLight)
        assertFalse(OverlayColors.isLight)
        assertTrue(Palettes.Light.isLight)
        assertTrue(colorSchemeOf(Palettes.Light).background == Palettes.Light.background)
        // A light scheme differs from a dark one in its inverse colours.
        assertTrue(colorSchemeOf(Palettes.Light).toString() != colorSchemeOf(Palettes.Light.copy(isLight = false)).toString())
    }
}
