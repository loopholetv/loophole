package io.github.loopholetv.player

import java.util.Locale
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.i18n.Texts
import io.github.loopholetv.i18n.resolve
import io.github.loopholetv.i18n.EnglishTexts
import io.github.loopholetv.R
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.DecoderCounters
import androidx.media3.exoplayer.analytics.AnalyticsListener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamInfoTest {
    private val t = EnglishTexts

    private fun StreamInfo.value(section: InfoSectionId, label: String) =
        section(section)!!.rows.first { it.label.resolve(t) == label }.value.resolve(t)

    private val unknown = t.get(R.string.player_info_unknown_value)
    private val notTagged = t.get(R.string.player_info_not_tagged_value)
    private val passthrough = t.get(R.string.player_info_passthrough_value)

    private fun video(color: ColorInfo? = null) = Format.Builder()
        .setSampleMimeType(MimeTypes.VIDEO_H264)
        .setCodecs("avc1.640028")
        .setWidth(1920)
        .setHeight(1080)
        .setFrameRate(25f)
        .setAverageBitrate(4_500_000)
        .setColorInfo(color)
        .build()

    private val audio = Format.Builder()
        .setSampleMimeType(MimeTypes.AUDIO_AAC)
        .setCodecs("mp4a.40.2")
        .setChannelCount(2)
        .setSampleRate(48_000)
        .build()

    @Test fun colourConstantsInWords() {
        assertEquals("BT.709", colorSpaceText(t, C.COLOR_SPACE_BT709))
        assertEquals("BT.601", colorSpaceText(t, C.COLOR_SPACE_BT601))
        assertEquals("BT.2020", colorSpaceText(t, C.COLOR_SPACE_BT2020))
        assertEquals(notTagged, colorSpaceText(t, Format.NO_VALUE))
        assertEquals("Limited", colorRangeText(t, C.COLOR_RANGE_LIMITED))
        assertEquals("Full", colorRangeText(t, C.COLOR_RANGE_FULL))
        assertEquals(notTagged, colorRangeText(t, Format.NO_VALUE))
        assertEquals("SDR", colorTransferText(t, C.COLOR_TRANSFER_SDR))
        assertEquals("sRGB", colorTransferText(t, C.COLOR_TRANSFER_SRGB))
        assertEquals("PQ (HDR10)", colorTransferText(t, C.COLOR_TRANSFER_ST2084))
        assertEquals("HLG", colorTransferText(t, C.COLOR_TRANSFER_HLG))
        assertEquals("Gamma 2.2", colorTransferText(t, C.COLOR_TRANSFER_GAMMA_2_2))
        assertEquals(notTagged, colorTransferText(t, Format.NO_VALUE))
        assertEquals("Other (99)", colorTransferText(t, 99))
        assertTrue(isHdrTransfer(C.COLOR_TRANSFER_ST2084))
        assertTrue(isHdrTransfer(C.COLOR_TRANSFER_HLG))
        assertFalse(isHdrTransfer(C.COLOR_TRANSFER_SDR))
        assertFalse(isHdrTransfer(Format.NO_VALUE))
    }

    @Test fun bitDepth() {
        assertEquals(notTagged, bitDepthText(t, null))
        assertEquals("10-bit", bitDepthText(t, ColorInfo.Builder().setLumaBitdepth(10).setChromaBitdepth(10).build()))
        assertEquals("8-bit", bitDepthText(t, ColorInfo.Builder().setLumaBitdepth(8).build()))
        assertEquals(
            "8-bit luma, 10-bit chroma",
            bitDepthText(t, ColorInfo.Builder().setLumaBitdepth(8).setChromaBitdepth(10).build()),
        )
    }

    @Test fun fullRangeHdrStream() {
        val color = ColorInfo.Builder()
            .setColorSpace(C.COLOR_SPACE_BT2020)
            .setColorRange(C.COLOR_RANGE_FULL)
            .setColorTransfer(C.COLOR_TRANSFER_ST2084)
            .setLumaBitdepth(10)
            .setChromaBitdepth(10)
            .build()
        val info = streamInfo(t, StreamSnapshot(video = video(color)), null)
        assertEquals("BT.2020", info.value(InfoSectionId.COLOUR, "Colour space"))
        assertEquals("Full", info.value(InfoSectionId.COLOUR, "Range"))
        assertEquals("PQ (HDR10)", info.value(InfoSectionId.COLOUR, "Transfer"))
        assertEquals("10-bit", info.value(InfoSectionId.COLOUR, "Bit depth"))
        assertEquals("Yes", info.value(InfoSectionId.COLOUR, "HDR"))
    }

    @Test fun untaggedColour() {
        val info = streamInfo(t, StreamSnapshot(video = video(null)), null)
        listOf("Colour space", "Range", "Transfer", "Bit depth").forEach {
            assertEquals(it, notTagged, info.value(InfoSectionId.COLOUR, it))
        }
        assertEquals("No", info.value(InfoSectionId.COLOUR, "HDR"))
        // A partly tagged stream: only the missing fields read Not tagged.
        val partial = ColorInfo.Builder().setColorSpace(C.COLOR_SPACE_BT709).build()
        val p = streamInfo(t, StreamSnapshot(video = video(partial)), null)
        assertEquals("BT.709", p.value(InfoSectionId.COLOUR, "Colour space"))
        assertEquals(notTagged, p.value(InfoSectionId.COLOUR, "Range"))
    }

    @Test fun videoAudioAndPlayback() {
        val snapshot = StreamSnapshot(
            video = video(),
            audio = audio,
            videoDecoder = "c2.vendor.avc.decoder",
            audioDecoder = "c2.android.aac.decoder",
            droppedFrames = 7,
            bufferedMs = 12_340,
        )
        val info = streamInfo(t, snapshot, null) { if (it.startsWith("c2.vendor")) true else hardwareByName(it) }
        assertEquals(
            listOf("Video", "Colour", "Display", "Audio", "Playback"),
            info.sections.map { it.title.resolve(t) },
        )
        assertEquals("1920×1080", info.value(InfoSectionId.VIDEO, "Resolution"))
        assertEquals("25 fps", info.value(InfoSectionId.VIDEO, "Frame rate"))
        assertEquals("video/avc · avc1.640028", info.value(InfoSectionId.VIDEO, "Codec"))
        assertEquals("4.5 Mbps", info.value(InfoSectionId.VIDEO, "Bitrate"))
        assertEquals("c2.vendor.avc.decoder (hardware)", info.value(InfoSectionId.VIDEO, "Decoder"))
        assertEquals("audio/mp4a-latm · mp4a.40.2", info.value(InfoSectionId.AUDIO, "Codec"))
        assertEquals("Stereo", info.value(InfoSectionId.AUDIO, "Channels"))
        assertEquals("48 kHz", info.value(InfoSectionId.AUDIO, "Sample rate"))
        assertEquals("c2.android.aac.decoder (software)", info.value(InfoSectionId.AUDIO, "Decoder"))
        assertEquals("7", info.value(InfoSectionId.PLAYBACK, "Dropped frames"))
        assertEquals("12.3 s", info.value(InfoSectionId.PLAYBACK, "Buffered"))
    }

    @Test fun audioWithoutADecoderIsPassthrough() {
        val info = streamInfo(t, StreamSnapshot(audio = audio.buildUpon().setSampleMimeType(MimeTypes.AUDIO_E_AC3).build()), null)
        assertEquals(passthrough, info.value(InfoSectionId.AUDIO, "Decoder"))
    }

    @Test fun nothingKnownReadsUnknown() {
        val info = streamInfo(t, null, null)
        listOf(InfoSectionId.VIDEO, InfoSectionId.AUDIO, InfoSectionId.DISPLAY, InfoSectionId.PLAYBACK).forEach { s ->
            info.section(s)!!.rows.forEach { assertEquals("$s ${it.label.resolve(t)}", unknown, it.value.resolve(t)) }
        }
        val noFields = streamInfo(t, StreamSnapshot(video = Format.Builder().build(), audio = Format.Builder().build()), null)
        assertEquals(unknown, noFields.value(InfoSectionId.VIDEO, "Resolution"))
        assertEquals(unknown, noFields.value(InfoSectionId.VIDEO, "Frame rate"))
        assertEquals(unknown, noFields.value(InfoSectionId.VIDEO, "Codec"))
        assertEquals(unknown, noFields.value(InfoSectionId.VIDEO, "Bitrate"))
        assertEquals(unknown, noFields.value(InfoSectionId.AUDIO, "Channels"))
        assertEquals(unknown, noFields.value(InfoSectionId.AUDIO, "Sample rate"))
    }

    @Test fun display() {
        val info = streamInfo(t, null, DisplaySnapshot(3840, 2160, 59.94f, listOf(2, 3, 1)))
        assertEquals("3840×2160 @ 59.94 Hz", info.value(InfoSectionId.DISPLAY, "Mode"))
        assertEquals("Dolby Vision, HDR10, HLG", info.value(InfoSectionId.DISPLAY, "HDR support"))
        assertEquals("None", hdrTypesText(t, emptyList()))
        assertEquals("HDR10+, Type 9", hdrTypesText(t, listOf(9, 4)))
        assertEquals("1920×1080 @ 50 Hz", streamInfo(t, null, DisplaySnapshot(1920, 1080, 50f, emptyList())).value(InfoSectionId.DISPLAY, "Mode"))
    }

    @Test fun numberFormats() {
        assertEquals("29.97", decimalText(29.97f))
        assertEquals("50", decimalText(50f))
        assertEquals("128 kbps", bitrateText(t, 128_000))
        assertEquals("12 Mbps", bitrateText(t, 12_000_000))
        assertEquals("44.1 kHz", sampleRateText(t, 44_100))
        assertEquals("5.1", channelsText(t, 6))
        assertEquals("3 channels", channelsText(t, 3))
        assertEquals("0 s", secondsText(t, 0))
    }

    @Test fun numbersFollowTheTextLocale() {
        val german = object : Texts by EnglishTexts {
            override val locale: Locale = Locale.GERMAN
        }
        assertEquals("29,97", decimalText(29.97f, locale = Locale.GERMAN))
        assertEquals("50", decimalText(50f, locale = Locale.GERMAN))
        assertEquals("4,5 Mbps", bitrateText(german, 4_500_000))
        assertEquals("44,1 kHz", sampleRateText(german, 44_100))
    }

    @Test fun rowsKeepResourcesUntilDrawn() {
        val info = streamInfo(t, null, null)
        assertEquals(UiText.Res(R.string.player_video), info.section(InfoSectionId.VIDEO)!!.title)
        assertEquals(UiText.Res(R.string.player_info_resolution), info.section(InfoSectionId.VIDEO)!!.rows.first().label)
        assertEquals(UiText.Res(R.string.player_info_unknown_value), info.section(InfoSectionId.VIDEO)!!.rows.first().value)
    }

    @Test fun decoderKindByName() {
        assertEquals(false, hardwareByName("OMX.google.h264.decoder"))
        assertEquals(false, hardwareByName("c2.android.avc.decoder"))
        assertEquals(false, hardwareByName("ffmpegLib"))
        assertNull(hardwareByName("OMX.amlogic.avc.decoder.awesome"))
        assertEquals("x", decoderText(t, "x", null))
    }

    @Test fun decoderNamesFollowTheRenderers() {
        val names = DecoderNames()
        val t = AnalyticsListener.EventTime(0, Timeline.EMPTY, 0, null, 0, Timeline.EMPTY, 0, null, 0, 0)
        names.onVideoDecoderInitialized(t, "v1", 0, 0)
        names.onAudioDecoderInitialized(t, "a1", 0, 0)
        assertEquals("v1", names.video)
        assertEquals("a1", names.audio)
        // A stale release of an earlier decoder keeps the current name.
        names.onVideoDecoderReleased(t, "v0")
        assertEquals("v1", names.video)
        names.onVideoDecoderReleased(t, "v1")
        assertNull(names.video)
        names.onAudioDisabled(t, DecoderCounters())
        assertNull(names.audio)
        names.onVideoDecoderInitialized(t, "v2", 0, 0)
        names.onVideoDisabled(t, DecoderCounters())
        assertNull(names.video)
    }
}
