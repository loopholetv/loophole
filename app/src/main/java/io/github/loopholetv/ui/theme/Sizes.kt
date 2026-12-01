package io.github.loopholetv.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.loopholetv.data.settings.AppearanceSettings

/** A guide row's height at Normal text and Normal rows. */
val GUIDE_ROW_BASE = 37.dp

/**
 * The size settings: [textScale] multiplies the font scale (and fixed heights that hold text, via
 * [text]); [guideRow] is a guide row's height, the row-height factor times the text factor.
 */
@Immutable
data class LoopholeSizes(val textScale: Float, val guideRow: Dp) {
    /** [base], a fixed height that holds text, grown with the text. */
    fun text(base: Dp): Dp = base * textScale
}

fun sizesFor(a: AppearanceSettings): LoopholeSizes =
    LoopholeSizes(a.textSize.factor, GUIDE_ROW_BASE * a.rowHeight.factor * a.textSize.factor)

/** Read once per list (and passed down in a style object), never per guide cell. */
val LocalSizes = staticCompositionLocalOf { LoopholeSizes(1f, GUIDE_ROW_BASE) }

/**
 * Applies [LocalSizes]' text scale to [content]'s font scale. The density is built from the
 * display and the configuration, never from the current [LocalDensity], so applying it again
 * inside a dialog (whose window resets the density) can't scale twice. Its sp conversions apply
 * Android's non-linear font scaling for the combined scale, as the window's own density does, so
 * at the normal text size text is exactly as the window would draw it.
 */
@Composable
fun ProvideTextScale(content: @Composable () -> Unit) {
    val resources = LocalContext.current.resources
    val density = Density(resources.displayMetrics.density, LocalConfiguration.current.fontScale * LocalSizes.current.textScale)
    CompositionLocalProvider(LocalDensity provides density, content = content)
}
