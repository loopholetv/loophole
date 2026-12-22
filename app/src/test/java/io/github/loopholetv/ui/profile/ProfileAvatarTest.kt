package io.github.loopholetv.ui.profile

import androidx.compose.ui.graphics.Color
import io.github.loopholetv.data.profile.ProfileName
import io.github.loopholetv.data.settings.AppTheme
import io.github.loopholetv.ui.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import androidx.compose.ui.graphics.luminance

class ProfileAvatarTest {
    private fun contrast(a: Color, b: Color): Double {
        val la = a.luminance().toDouble()
        val lb = b.luminance().toDouble()
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    @Test fun firstGraphemeIsShownWholeForAccentedAndArabicNames() {
        assertEquals("É", ProfileName.initial("élodie"))
        assertEquals("Å", ProfileName.initial("ånna"))
        assertEquals("س", ProfileName.initial("سارة"))
        assertEquals("😀", ProfileName.initial("😀 party"))
        assertEquals("I", ProfileName.initial("ilker"))
        assertEquals("", ProfileName.initial("  "))
    }

    @Test fun eightColoursAreDistinct() {
        assertEquals(8, ProfileColours.all.toSet().size)
        assertEquals(8, ProfileColours.names.size)
    }

    @Test fun theLetterContrastsWithEveryColourOnEveryTheme() {
        for (c in ProfileColours.all) {
            assertTrue("letter on $c", contrast(ProfileColours.letter, c) >= 4.5)
            for (theme in AppTheme.entries) {
                val bg = Palettes.of(theme)
                assertTrue("circle $c on $theme background", contrast(c, bg.background) >= 3.0)
            }
        }
    }
}
