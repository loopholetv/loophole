package io.github.loopholetv.ui.theme

import io.github.loopholetv.data.settings.PanelOpacity
import org.junit.Assert.assertEquals
import org.junit.Test

class PanelAlphasTest {
    @Test fun lightIsToday() {
        assertEquals(PanelAlphas(0.75f, 0.9f, 0.92f), panelAlphas(PanelOpacity.LIGHT))
    }

    @Test fun levels() {
        assertEquals(PanelAlphas(1f, 1f, 1f), panelAlphas(PanelOpacity.SOLID))
        assertEquals(PanelAlphas(0.6f, 0.6f, 0.6f), panelAlphas(PanelOpacity.MEDIUM))
        assertEquals(PanelAlphas(0.4f, 0.4f, 0.4f), panelAlphas(PanelOpacity.STRONG))
    }

    @Test fun focusedTileStaysSolid() {
        val strong = panelAlphas(PanelOpacity.STRONG)
        assertEquals(1f, tileFill(true, OverlayColors, strong).alpha, 0.001f)
        assertEquals(0.4f, tileFill(false, OverlayColors, strong).alpha, 0.001f)
    }
}
