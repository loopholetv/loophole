package io.github.loopholetv.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import io.github.loopholetv.data.settings.PanelOpacity

/** How opaque the player panels are: the black gradients behind the bars and the unfocused tiles. */
@Immutable
data class PanelAlphas(val topGradient: Float, val bottomGradient: Float, val tile: Float)

fun panelAlphas(level: PanelOpacity): PanelAlphas = when (level) {
    PanelOpacity.SOLID -> PanelAlphas(1f, 1f, 1f)
    PanelOpacity.LIGHT -> PanelAlphas(0.75f, 0.9f, 0.92f)
    PanelOpacity.MEDIUM -> PanelAlphas(0.6f, 0.6f, 0.6f)
    PanelOpacity.STRONG -> PanelAlphas(0.4f, 0.4f, 0.4f)
}

/** A tile's fill: solid when focused, else the surface at the panel's tile opacity. */
fun tileFill(focused: Boolean, colors: LoopholeColors, alphas: PanelAlphas): Color =
    if (focused) colors.focusFill else colors.surface.copy(alpha = alphas.tile)
