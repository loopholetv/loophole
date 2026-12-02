package io.github.loopholetv.player

import android.media.MediaCodecList
import android.os.Build
import androidx.annotation.OptIn
import androidx.annotation.StringRes
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderCounters
import androidx.media3.exoplayer.analytics.AnalyticsListener
import io.github.loopholetv.R
import io.github.loopholetv.i18n.Texts
import io.github.loopholetv.i18n.UiText
import java.text.DecimalFormatSymbols
import java.util.Locale

/**
 * What the player is decoding right now, read on the main thread: the decoded formats, the decoder
 * names (null when none ran), dropped video frames and the media buffered ahead (null when unknown).
 */
data class StreamSnapshot(
    val video: Format? = null,
    val audio: Format? = null,
    val videoDecoder: String? = null,
    val audioDecoder: String? = null,
    val droppedFrames: Int? = null,
    val bufferedMs: Long? = null,
)

/** The display's current mode (physical pixels, refresh rate) and the HDR types it reports (`Display.HDR_TYPE_*`). */
data class DisplaySnapshot(val width: Int, val height: Int, val refreshHz: Float, val hdrTypes: List<Int>)

/** One labelled line of the stream info card. */
data class InfoRow(val label: UiText, val value: UiText)

/** The card's sections; identity is the id, never the title shown. */
enum class InfoSectionId { VIDEO, COLOUR, DISPLAY, AUDIO, PLAYBACK }

data class InfoSection(val id: InfoSectionId, val title: UiText, val rows: List<InfoRow>)

/** The stream info card's content, section by section. */
data class StreamInfo(val sections: List<InfoSection>) {
    fun section(id: InfoSectionId): InfoSection? = sections.firstOrNull { it.id == id }
}

private fun res(@StringRes id: Int, vararg args: Any) = UiText.Res(id, args.toList())

private fun raw(text: String) = UiText.Raw(text)

private fun unknown() = res(R.string.player_info_unknown_value)

/**
 * Builds the card from [stream] and [display] (either null when unknown), numbers written for
 * [t]'s locale. [hardware] tells whether a decoder name is hardware accelerated, null when it can't tell.
 */
fun streamInfo(
    t: Texts,
    stream: StreamSnapshot?,
    display: DisplaySnapshot?,
    hardware: (String) -> Boolean? = ::hardwareByName,
): StreamInfo {
    val s = stream ?: StreamSnapshot()
    return StreamInfo(
        listOf(
            videoSection(t, s, hardware),
            colourSection(t, s.video),
            displaySection(t, display),
            audioSection(t, s, hardware),
            InfoSection(
                InfoSectionId.PLAYBACK,
                res(R.string.player_info_playback),
                listOf(
                    InfoRow(
                        res(R.string.player_info_dropped_frames),
                        s.droppedFrames?.takeIf { it >= 0 }?.let { raw(it.toString()) } ?: unknown(),
                    ),
                    InfoRow(
                        res(R.string.player_info_buffered),
                        s.bufferedMs?.takeIf { it >= 0 }?.let { raw(secondsText(t, it)) } ?: unknown(),
                    ),
                ),
            ),
        ),
    )
}

private fun videoSection(t: Texts, s: StreamSnapshot, hardware: (String) -> Boolean?): InfoSection {
    val v = s.video
    return InfoSection(
        InfoSectionId.VIDEO,
        res(R.string.player_video),
        listOf(
            InfoRow(res(R.string.player_info_resolution), v?.let { resolutionText(it.width, it.height) }?.let(::raw) ?: unknown()),
            InfoRow(
                res(R.string.player_info_frame_rate),
                v?.frameRate?.takeIf { it > 0f }?.let { res(R.string.player_info_fps_value, decimalText(it, locale = t.locale)) } ?: unknown(),
            ),
            InfoRow(res(R.string.player_info_codec), codecText(v)),
            InfoRow(res(R.string.player_info_bitrate), v?.let(::bitrateOf)?.let { raw(bitrateText(t, it)) } ?: unknown()),
            InfoRow(res(R.string.player_info_decoder), s.videoDecoder?.let { raw(decoderText(t, it, hardware(it))) } ?: unknown()),
        ),
    )
}

private fun colourSection(t: Texts, video: Format?): InfoSection {
    val c = video?.colorInfo
    return InfoSection(
        InfoSectionId.COLOUR,
        res(R.string.player_info_colour),
        listOf(
            InfoRow(res(R.string.player_info_colour_space), raw(colorSpaceText(t, c?.colorSpace ?: Format.NO_VALUE))),
            InfoRow(res(R.string.player_info_range), raw(colorRangeText(t, c?.colorRange ?: Format.NO_VALUE))),
            InfoRow(res(R.string.player_info_transfer), raw(colorTransferText(t, c?.colorTransfer ?: Format.NO_VALUE))),
            InfoRow(res(R.string.player_info_bit_depth), raw(bitDepthText(t, c))),
            InfoRow(
                res(R.string.player_info_hdr),
                res(if (isHdrTransfer(c?.colorTransfer ?: Format.NO_VALUE)) R.string.common_yes_value else R.string.common_no_value),
            ),
        ),
    )
}

private fun displaySection(t: Texts, d: DisplaySnapshot?): InfoSection = InfoSection(
    InfoSectionId.DISPLAY,
    res(R.string.player_info_display),
    listOf(
        InfoRow(
            res(R.string.player_info_mode),
            d?.let {
                val size = resolutionText(it.width, it.height)
                val hz = it.refreshHz.takeIf { r -> r > 0f }?.let { r -> t.get(R.string.player_info_hz_value, decimalText(r, locale = t.locale)) }
                listOfNotNull(size, hz).joinToString(" @ ").ifEmpty { null }
            }?.let(::raw) ?: unknown(),
        ),
        InfoRow(res(R.string.player_info_hdr_support), d?.let { raw(hdrTypesText(t, it.hdrTypes)) } ?: unknown()),
    ),
)

private fun audioSection(t: Texts, s: StreamSnapshot, hardware: (String) -> Boolean?): InfoSection {
    val a = s.audio
    val decoder = when {
        s.audioDecoder != null -> raw(decoderText(t, s.audioDecoder, hardware(s.audioDecoder)))
        a != null -> res(R.string.player_info_passthrough_value)
        else -> unknown()
    }
    return InfoSection(
        InfoSectionId.AUDIO,
        res(R.string.player_audio),
        listOf(
            InfoRow(res(R.string.player_info_codec), codecText(a)),
            InfoRow(res(R.string.player_info_channels), a?.channelCount?.let { channelsText(t, it) }?.let(::raw) ?: unknown()),
            InfoRow(res(R.string.player_info_sample_rate), a?.sampleRate?.let { sampleRateText(t, it) }?.let(::raw) ?: unknown()),
            InfoRow(res(R.string.player_info_decoder), decoder),
        ),
    )
}

/** `C.COLOR_SPACE_*` in words. */
fun colorSpaceText(t: Texts, space: Int): String = when (space) {
    C.COLOR_SPACE_BT709 -> "BT.709" // not UI text
    C.COLOR_SPACE_BT601 -> "BT.601" // not UI text
    C.COLOR_SPACE_BT2020 -> "BT.2020" // not UI text
    Format.NO_VALUE -> t.get(R.string.player_info_not_tagged_value)
    else -> t.get(R.string.player_info_other_value, space)
}

/** `C.COLOR_RANGE_*` in words. */
fun colorRangeText(t: Texts, range: Int): String = when (range) {
    C.COLOR_RANGE_LIMITED -> t.get(R.string.player_info_range_limited_value)
    C.COLOR_RANGE_FULL -> t.get(R.string.player_info_range_full_value)
    Format.NO_VALUE -> t.get(R.string.player_info_not_tagged_value)
    else -> t.get(R.string.player_info_other_value, range)
}

/** `C.COLOR_TRANSFER_*` in words. */
fun colorTransferText(t: Texts, transfer: Int): String = when (transfer) {
    C.COLOR_TRANSFER_SDR -> "SDR" // not UI text
    C.COLOR_TRANSFER_SRGB -> "sRGB"
    C.COLOR_TRANSFER_ST2084 -> "PQ (HDR10)" // not UI text
    C.COLOR_TRANSFER_HLG -> "HLG" // not UI text
    C.COLOR_TRANSFER_GAMMA_2_2 -> t.get(R.string.player_info_transfer_gamma_value)
    C.COLOR_TRANSFER_LINEAR -> t.get(R.string.player_info_transfer_linear_value)
    Format.NO_VALUE -> t.get(R.string.player_info_not_tagged_value)
    else -> t.get(R.string.player_info_other_value, transfer)
}

/** Whether [transfer] is an HDR one (PQ or HLG). */
fun isHdrTransfer(transfer: Int): Boolean = transfer == C.COLOR_TRANSFER_ST2084 || transfer == C.COLOR_TRANSFER_HLG

/** "10-bit"; luma and chroma both when they differ. */
fun bitDepthText(t: Texts, c: ColorInfo?): String {
    val luma = c?.lumaBitdepth?.takeIf { it > 0 }
    val chroma = c?.chromaBitdepth?.takeIf { it > 0 }
    return when {
        luma != null && chroma != null && luma != chroma -> t.get(R.string.player_info_bit_luma_chroma_value, luma, chroma)
        luma != null -> t.get(R.string.player_info_bit_value, luma)
        chroma != null -> t.get(R.string.player_info_bit_value, chroma)
        else -> t.get(R.string.player_info_not_tagged_value)
    }
}

/** `Display.HDR_TYPE_*` values in words; "None" for an empty list. */
fun hdrTypesText(t: Texts, types: List<Int>): String =
    types.distinct().sorted().map {
        when (it) {
            HDR_TYPE_DOLBY_VISION -> "Dolby Vision" // not UI text
            HDR_TYPE_HDR10 -> "HDR10" // not UI text
            HDR_TYPE_HLG -> "HLG" // not UI text
            HDR_TYPE_HDR10_PLUS -> "HDR10+"
            else -> t.get(R.string.player_info_hdr_type_value, it)
        }
    }.joinToString(", ").ifEmpty { t.get(R.string.common_none_value) }

// android.view.Display.HdrCapabilities values, kept here so the mapping is testable off-device.
private const val HDR_TYPE_DOLBY_VISION = 1
private const val HDR_TYPE_HDR10 = 2
private const val HDR_TYPE_HLG = 3
private const val HDR_TYPE_HDR10_PLUS = 4

/** "1920×1080"; null when either side is unknown. */
fun resolutionText(width: Int, height: Int): String? =
    if (width > 0 && height > 0) "$width×$height" else null

/** The sample MIME type and, when given, the codecs string: "video/avc · avc1.640028". */
fun codecText(format: Format?): UiText {
    val mime = format?.sampleMimeType
    val codecs = format?.codecs?.takeIf { it.isNotBlank() }
    return listOfNotNull(mime, codecs).joinToString(" · ").ifEmpty { null }?.let(::raw) ?: unknown()
}

private fun bitrateOf(f: Format): Int? =
    listOf(f.bitrate, f.averageBitrate, f.peakBitrate).firstOrNull { it > 0 }

/** "4.5 Mbps", "128 kbps". */
fun bitrateText(t: Texts, bitsPerSecond: Int): String =
    if (bitsPerSecond >= 1_000_000) t.get(R.string.player_info_mbps_value, decimalText(bitsPerSecond / 1_000_000f, 1, t.locale))
    else t.get(R.string.player_info_kbps_value, (bitsPerSecond + 500) / 1_000)

/** "Stereo", "5.1"; the count otherwise. */
fun channelsText(t: Texts, channels: Int): String? = when {
    channels <= 0 -> null
    channels == 1 -> t.get(R.string.player_info_mono_value)
    channels == 2 -> t.get(R.string.player_info_stereo_value)
    channels == 6 -> "5.1"
    channels == 8 -> "7.1"
    else -> t.plural(R.plurals.player_info_channel_count_value, channels)
}

/** "48 kHz", "44.1 kHz". */
fun sampleRateText(t: Texts, hz: Int): String? =
    if (hz > 0) t.get(R.string.player_info_khz_value, decimalText(hz / 1_000f, 1, t.locale)) else null

/** "12.3 s". */
fun secondsText(t: Texts, ms: Long): String = t.get(R.string.player_info_seconds_value, decimalText(ms / 1_000f, 1, t.locale))

/** The decoder name with "(hardware)" or "(software)" when known. */
fun decoderText(t: Texts, name: String, hardware: Boolean?): String = when (hardware) {
    true -> t.get(R.string.player_info_hardware_value, name)
    false -> t.get(R.string.player_info_software_value, name)
    null -> name
}

/**
 * Whether a decoder is hardware accelerated, judged by its name alone: Android's and Google's
 * software codecs and the bundled extension decoders are software; null for any other name.
 */
fun hardwareByName(name: String): Boolean? {
    val n = name.lowercase(Locale.ROOT)
    return if (SOFTWARE_PREFIXES.any { n.startsWith(it) }) false else null
}

private val SOFTWARE_PREFIXES = listOf("omx.google.", "c2.android.", "c2.google.", "ffmpeg", "lib")

/** [value] with up to [maxDecimals] decimals in [locale], trailing zeros dropped: 25, 29.97, 59.94. */
internal fun decimalText(value: Float, maxDecimals: Int = 3, locale: Locale = Locale.ROOT): String {
    val separator = DecimalFormatSymbols.getInstance(locale).decimalSeparator
    val s = String.format(locale, "%.${maxDecimals}f", value)
    return if (separator in s) s.trimEnd('0').trimEnd(separator) else s
}

/**
 * Remembers the names of the video and audio decoders in use (null when none runs: audio passed
 * through undecoded, or nothing playing). Add it to the player with `addAnalyticsListener`.
 */
@OptIn(UnstableApi::class)
class DecoderNames : AnalyticsListener {
    var video: String? = null
        private set
    var audio: String? = null
        private set

    override fun onVideoDecoderInitialized(
        eventTime: AnalyticsListener.EventTime,
        decoderName: String,
        initializedTimestampMs: Long,
        initializationDurationMs: Long,
    ) {
        video = decoderName
    }

    override fun onVideoDecoderReleased(eventTime: AnalyticsListener.EventTime, decoderName: String) {
        if (video == decoderName) video = null
    }

    override fun onVideoDisabled(eventTime: AnalyticsListener.EventTime, decoderCounters: DecoderCounters) {
        video = null
    }

    override fun onAudioDecoderInitialized(
        eventTime: AnalyticsListener.EventTime,
        decoderName: String,
        initializedTimestampMs: Long,
        initializationDurationMs: Long,
    ) {
        audio = decoderName
    }

    override fun onAudioDecoderReleased(eventTime: AnalyticsListener.EventTime, decoderName: String) {
        if (audio == decoderName) audio = null
    }

    override fun onAudioDisabled(eventTime: AnalyticsListener.EventTime, decoderCounters: DecoderCounters) {
        audio = null
    }
}

/**
 * Whether a decoder is hardware accelerated: the platform's answer on Android 10+, else (or for a
 * name the platform does not list, such as an extension decoder) [hardwareByName]. Answers are
 * cached; the first lookup reads the codec list, so call it off the main thread.
 */
class DecoderKinds {
    private val cache = HashMap<String, Boolean?>()
    private val platform: Map<String, Boolean> by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos
                    .filterNot { it.isEncoder }
                    .associate { it.name to it.isHardwareAccelerated }
            } catch (_: RuntimeException) {
                emptyMap()
            }
        } else {
            emptyMap()
        }
    }

    @Synchronized
    fun isHardware(name: String): Boolean? = cache.getOrPut(name) { platform[name] ?: hardwareByName(name) }
}
