package io.github.loopholetv.player

import androidx.media3.common.Format
import io.github.loopholetv.R
import io.github.loopholetv.i18n.UiText
import kotlin.math.roundToInt

/** Short badges for the stream currently playing, e.g. FHD / 50 FPS / STEREO; null when unknown. */
data class StreamTags(val resolution: UiText?, val fps: UiText?, val audio: UiText?) {
    companion object {
        val NONE = StreamTags(null, null, null)
    }
}

fun streamTags(video: Format?, audio: Format?): StreamTags = StreamTags(
    resolution = video?.height?.let(::resolutionTag),
    fps = video?.frameRate?.takeIf { it > 0f }?.let { UiText.Res(R.string.player_tag_fps, listOf(it.roundToInt())) },
    audio = audio?.channelCount?.let(::audioTag),
)

private fun resolutionTag(height: Int): UiText? = when {
    height <= 0 -> null
    height >= 2160 -> UiText.Res(R.string.player_tag_uhd)
    height >= 1080 -> UiText.Res(R.string.player_tag_fhd)
    height >= 720 -> UiText.Res(R.string.player_tag_hd)
    else -> UiText.Res(R.string.player_tag_sd)
}

private fun audioTag(channels: Int): UiText? = when (channels) {
    1 -> UiText.Res(R.string.player_tag_mono)
    2 -> UiText.Res(R.string.player_tag_stereo)
    6 -> UiText.Res(R.string.player_tag_surround_5_1)
    8 -> UiText.Res(R.string.player_tag_surround_7_1)
    else -> null
}
