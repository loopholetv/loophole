package io.github.loopholetv.ui.vod

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import io.github.loopholetv.data.settings.AppTheme
import io.github.loopholetv.ui.theme.Palettes
import io.github.loopholetv.ui.theme.contrastRatio
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackdropStyleTest {
    /** The page colour where a fully black backdrop sits under the scrim. */
    private fun worstCase(theme: AppTheme): Color {
        val colors = Palettes.of(theme)
        val style = backdropStyle(colors.isLight)
        val dimmed = Color.Black.copy(alpha = style.alpha).compositeOver(colors.background)
        return colors.background.copy(alpha = style.scrim).compositeOver(dimmed)
    }

    @Test fun textOverTheDarkestBackdropStaysReadableInEveryTheme() {
        for (theme in AppTheme.entries) {
            val colors = Palettes.of(theme)
            val page = worstCase(theme)
            assertTrue("$theme muted", contrastRatio(colors.muted, page) >= 4.5)
            assertTrue("$theme text", contrastRatio(colors.onBackground, page) >= 4.5)
        }
    }

    @Test fun darkThemesKeepTheirBackdrop() {
        for (theme in AppTheme.entries.filter { !Palettes.of(it).isLight }) {
            val style = backdropStyle(Palettes.of(theme).isLight)
            assertEquals(0.35f, style.alpha, 0f)
            assertEquals(0f, style.scrim, 0f)
        }
    }
}
