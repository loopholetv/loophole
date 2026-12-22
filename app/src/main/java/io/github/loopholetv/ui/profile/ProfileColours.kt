package io.github.loopholetv.ui.profile

import androidx.compose.ui.graphics.Color
import io.github.loopholetv.R

/**
 * The eight colours a profile can have, by the number stored with it. They are mid-tones that stand out from
 * every theme's background and carry a white letter at a readable contrast, so they do not change with the theme.
 */
object ProfileColours {
    val all: List<Color> = listOf(
        Color(0xFF2563EB),
        Color(0xFF9333EA),
        Color(0xFFDB2777),
        Color(0xFFDC2626),
        Color(0xFFC2410C),
        Color(0xFFA16207),
        Color(0xFF15803D),
        Color(0xFF0E7490),
    )

    /** The letter drawn on every colour. */
    val letter: Color = Color.White

    /** The names read out for the colours, in the same order. */
    val names: List<Int> = listOf(
        R.string.profile_colour_0_value,
        R.string.profile_colour_1_value,
        R.string.profile_colour_2_value,
        R.string.profile_colour_3_value,
        R.string.profile_colour_4_value,
        R.string.settings_subtitle_colour_yellow_value,
        R.string.profile_colour_6_value,
        R.string.profile_colour_7_value,
    )

    /** The colour numbered [index]; a number outside 0..7 reads as the nearest end. */
    fun of(index: Int): Color = all[index.coerceIn(all.indices)]
}
