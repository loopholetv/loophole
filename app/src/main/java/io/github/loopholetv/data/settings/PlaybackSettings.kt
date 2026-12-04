package io.github.loopholetv.data.settings

import androidx.annotation.StringRes
import io.github.loopholetv.R
import io.github.loopholetv.i18n.Texts
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.i18n.resolve
import kotlin.math.abs

private const val MIB = 1024 * 1024

/** Player buffer sizes: durations in milliseconds and the byte cap the buffer never exceeds. */
enum class BufferPreset(
    @StringRes val labelRes: Int,
    val minMs: Int,
    val maxMs: Int,
    val startMs: Int,
    val afterRebufferMs: Int,
    val targetBytes: Int,
) {
    SMALL(R.string.settings_buffer_small_value, 4_000, 12_000, 800, 2_000, 16 * MIB),
    NORMAL(R.string.settings_buffer_normal_value, 12_000, 30_000, 1_500, 3_000, 32 * MIB),
    LARGE(R.string.settings_buffer_large_value, 30_000, 60_000, 2_500, 6_000, 64 * MIB),
}

/** How much of a live channel Pause live TV keeps; a shortage of disk space can shrink it. */
enum class PauseWindow(val minutes: Int, @StringRes val labelRes: Int) {
    TEN(10, R.string.pause_window_ten_value),
    TWENTY(20, R.string.pause_window_twenty_value),
    THIRTY(30, R.string.pause_window_thirty_value),
}

/** Where Pause live TV keeps its buffer. [USB] is the drive chosen for recordings. */
enum class PauseWhere { TV, USB }

/** Which decoders a stream may use. Software falls back to hardware when it can't decode. */
enum class DecoderChoice(@StringRes val labelRes: Int) {
    HARDWARE(R.string.settings_decoder_hardware_value),
    SOFTWARE(R.string.settings_decoder_software_value),
}

/** AUTO passes the stream's colour tags (range, colour space, HDR) to the decoder; STANDARD always uses SDR BT.709 limited range. */
enum class ColourMode(@StringRes val labelRes: Int) {
    AUTO(R.string.common_auto_value),
    STANDARD(R.string.settings_colour_standard_value),
}

/** AUTO sends compressed surround audio to the TV or receiver when it supports it; OFF decodes it here. */
enum class Passthrough(@StringRes val labelRes: Int) {
    AUTO(R.string.common_auto_value),
    OFF(R.string.common_off_value),
}

/** How the picture fills the screen. */
enum class AspectMode(@StringRes val labelRes: Int) {
    FIT(R.string.player_aspect_fit_value),
    STRETCH(R.string.player_aspect_stretch_value),
    ZOOM(R.string.player_aspect_zoom_value),
    RATIO_16_9(R.string.player_aspect_16_9_value),
    RATIO_4_3(R.string.player_aspect_4_3_value),
}

enum class SubtitleSize(@StringRes val labelRes: Int, val scale: Float) {
    SMALL(R.string.settings_subtitle_size_small_value, 0.8f),
    NORMAL(R.string.settings_subtitle_size_normal_value, 1f),
    LARGE(R.string.settings_subtitle_size_large_value, 1.25f),
    EXTRA_LARGE(R.string.settings_subtitle_size_extra_large_value, 1.5f),
}

enum class SubtitleColour(@StringRes val labelRes: Int, val argb: Int) {
    WHITE(R.string.settings_subtitle_colour_white_value, 0xFFFFFFFF.toInt()),
    YELLOW(R.string.settings_subtitle_colour_yellow_value, 0xFFFFE14D.toInt()),
}

enum class SubtitleBackground(@StringRes val labelRes: Int, val argb: Int) {
    NONE(R.string.common_none_value, 0x00000000),
    SEE_THROUGH(R.string.settings_subtitle_background_see_through_value, 0x99000000.toInt()),
    BLACK(R.string.settings_subtitle_background_black_value, 0xFF000000.toInt()),
}

enum class SubtitleEdge(@StringRes val labelRes: Int) {
    OUTLINE(R.string.settings_subtitle_edge_outline_value),
    SHADOW(R.string.settings_subtitle_edge_shadow_value),
    NONE(R.string.common_none_value),
}

/** The user's subtitle style; it replaces the stream's own subtitle colours and sizes. */
data class SubtitleStyle(
    val size: SubtitleSize = SubtitleSize.NORMAL,
    val colour: SubtitleColour = SubtitleColour.WHITE,
    val background: SubtitleBackground = SubtitleBackground.NONE,
    val edge: SubtitleEdge = SubtitleEdge.OUTLINE,
)

/** Player settings. Language codes are ISO 639-1 from [PLAYBACK_LANGUAGES]; null means none chosen. */
data class PlaybackSettings(
    val bufferPreset: BufferPreset = BufferPreset.NORMAL,
    val videoDecoder: DecoderChoice = DecoderChoice.HARDWARE,
    val colourMode: ColourMode = ColourMode.AUTO,
    val audioDecoder: DecoderChoice = DecoderChoice.HARDWARE,
    val autoFrameRate: Boolean = false,
    val preferSurround: Boolean = true,
    val passthrough: Passthrough = Passthrough.AUTO,
    val decodeDtsToPcm: Boolean = false,
    val tunneling: Boolean = false,
    /** Preferred audio language; null follows the stream's default track. */
    val audioLanguage: String? = null,
    /** Subtitle language turned on automatically when present; null means subtitles off. */
    val subtitleLanguage: String? = null,
    /** Audio delay in milliseconds; always a value [normaliseAudioDelay] returns. */
    val audioDelayMs: Int = 0,
    val subtitleStyle: SubtitleStyle = SubtitleStyle(),
    /** Whether the Home button opens picture-in-picture from the player. */
    val pipOnHome: Boolean = false,
    /** Whether an episode that ends starts the next one (with a Still watching check). */
    val autoPlayNext: Boolean = true,
    /** Whether live channels without catch-up keep a disk buffer so they can be paused and rewound. */
    val pauseLive: Boolean = false,
    val pauseMinutes: PauseWindow = PauseWindow.THIRTY,
    val pauseWhere: PauseWhere = PauseWhere.TV,
)

const val AUDIO_DELAY_STEP_MS = 50

val AUDIO_DELAY_RANGE_MS: IntRange = -1000..1000

/** Clamps [ms] to [AUDIO_DELAY_RANGE_MS], then rounds to the nearest step (halves away from zero). */
fun normaliseAudioDelay(ms: Int): Int {
    val clamped = ms.coerceIn(AUDIO_DELAY_RANGE_MS)
    val steps = (abs(clamped) + AUDIO_DELAY_STEP_MS / 2) / AUDIO_DELAY_STEP_MS
    val rounded = steps * AUDIO_DELAY_STEP_MS
    return if (clamped < 0) -rounded else rounded
}

/** "Off" for 0, otherwise a signed value such as "+150 ms" or "−50 ms" (with a real minus sign). */
fun audioDelayUiText(ms: Int): UiText = when {
    ms == 0 -> UiText.Res(R.string.common_off_value)
    ms > 0 -> UiText.Res(R.string.settings_audio_delay_ahead_value, listOf(ms))
    else -> UiText.Res(R.string.settings_audio_delay_behind_value, listOf(-ms))
}

fun audioDelayText(t: Texts, ms: Int): String = audioDelayUiText(ms).resolve(t)

/** A language offered for audio and subtitle preferences; its name is written in the language shown (see `languageName`). */
data class Language(val code: String)

/** Languages offered for audio and subtitle preferences, in display order. */
val PLAYBACK_LANGUAGES: List<Language> = listOf(
    Language("en"),
    Language("es"),
    Language("fr"),
    Language("de"),
    Language("it"),
    Language("pt"),
    Language("nl"),
    Language("sv"),
    Language("da"),
    Language("no"),
    Language("fi"),
    Language("pl"),
    Language("el"),
    Language("tr"),
    Language("ru"),
    Language("ar"),
    Language("hi"),
    Language("zh"),
    Language("ja"),
    Language("ko"),
)
