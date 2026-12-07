package io.github.loopholetv.multiview

import android.media.MediaCodec
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.mediacodec.MediaCodecRenderer
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TileFailureTest {

    private fun error(code: Int, cause: Throwable? = null, message: String? = null) =
        PlaybackException(message, cause, code)

    @Test fun initFailedLowersTheCap() =
        assertEquals(TileFailure.DecoderFailure, classifyTileFailure(error(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED)))

    @Test fun queryFailedLowersTheCap() =
        assertEquals(TileFailure.DecoderFailure, classifyTileFailure(error(PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED)))

    @Test fun decodingFailedLowersTheCap() =
        assertEquals(TileFailure.DecoderFailure, classifyTileFailure(error(PlaybackException.ERROR_CODE_DECODING_FAILED)))

    @Test fun formatExceedsCapabilitiesLowersTheCap() = assertEquals(
        TileFailure.DecoderFailure,
        classifyTileFailure(error(PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES)),
    )

    @Test fun formatUnsupportedDoesNotLowerTheCap() {
        val failure = classifyTileFailure(error(PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED))
        assertEquals(TileFailure.FormatUnsupported, failure)
        assertFalse(failure.lowersTheCap)
        assertTrue(TileFailure.DecoderFailure.lowersTheCap)
    }

    @Test fun formatUnsupportedWinsOverItsInitCause() {
        val cause = MediaCodecRenderer.DecoderInitializationException(
            Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build(),
            null,
            false,
            /* errorCode = */ -49999,
        )
        val failure = classifyTileFailure(error(PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED, cause))
        assertEquals(TileFailure.FormatUnsupported, failure)
    }

    private fun renderer(code: Int, mime: String) = androidx.media3.exoplayer.ExoPlaybackException.createForRenderer(
        RuntimeException("codec"), "renderer", 0, Format.Builder().setSampleMimeType(mime).build(),
        androidx.media3.common.C.FORMAT_HANDLED, null, false, code,
    )

    @Test fun anAudioDecoderFailureDoesNotLowerTheCap() {
        for (code in listOf(
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        )) {
            val failure = classifyTileFailure(renderer(code, MimeTypes.AUDIO_AC3))
            assertEquals(TileFailure.AudioFailure, failure)
            assertFalse(failure.lowersTheCap)
        }
    }

    @Test fun anAudioCodecExceptionDoesNotLowerTheCap() {
        val cause = codecException(MediaCodec.CodecException.ERROR_RECLAIMED)
        val error = androidx.media3.exoplayer.ExoPlaybackException.createForRenderer(
            cause, "renderer", 0, Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).build(),
            androidx.media3.common.C.FORMAT_HANDLED, null, false, PlaybackException.ERROR_CODE_UNSPECIFIED,
        )
        assertEquals(TileFailure.AudioFailure, classifyTileFailure(error))
    }

    @Test fun aVideoRendererDecoderFailureLowersTheCap() {
        for (code in listOf(
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        )) {
            val failure = classifyTileFailure(renderer(code, MimeTypes.VIDEO_H264))
            assertEquals(TileFailure.DecoderFailure, failure)
            assertTrue(failure.lowersTheCap)
        }
    }

    @Test fun aRendererFailureWithNoFormatIsTreatedAsVideo() {
        val error = androidx.media3.exoplayer.ExoPlaybackException.createForRenderer(
            RuntimeException("codec"), "renderer", 0, null, androidx.media3.common.C.FORMAT_HANDLED, null, false,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
        )
        assertEquals(TileFailure.DecoderFailure, classifyTileFailure(error))
    }

    // MediaCodec.CodecException has no public constructor and Robolectric has no builder for it, so the
    // test reaches its framework constructor by reflection.
    private fun codecException(errorCode: Int): MediaCodec.CodecException {
        val ctor = MediaCodec.CodecException::class.java.declaredConstructors
            .first { it.parameterTypes.size >= 3 && it.parameterTypes[0] == Int::class.javaPrimitiveType }
        ctor.isAccessible = true
        val args = ctor.parameterTypes.mapIndexed { i, type ->
            when {
                i == 0 -> errorCode
                type == Int::class.javaPrimitiveType -> 0
                else -> null
            }
        }
        return ctor.newInstance(*args.toTypedArray()) as MediaCodec.CodecException
    }

    @Test fun insufficientResourceCodecExceptionIsADecoderFailure() {
        val cause = codecException(MediaCodec.CodecException.ERROR_INSUFFICIENT_RESOURCE)
        assertEquals(
            TileFailure.DecoderFailure,
            classifyTileFailure(error(PlaybackException.ERROR_CODE_UNSPECIFIED, cause)),
        )
    }

    @Test fun reclaimedCodecExceptionIsADecoderFailure() {
        val cause = codecException(MediaCodec.CodecException.ERROR_RECLAIMED)
        assertEquals(
            TileFailure.DecoderFailure,
            classifyTileFailure(error(PlaybackException.ERROR_CODE_UNSPECIFIED, RuntimeException("wrapped", cause))),
        )
    }

    @Test fun decoderInitializationExceptionIsADecoderFailure() {
        val cause = MediaCodecRenderer.DecoderInitializationException(
            Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build(),
            RuntimeException("init"),
            false,
            /* errorCode = */ -49998,
        )
        assertEquals(
            TileFailure.DecoderFailure,
            classifyTileFailure(error(PlaybackException.ERROR_CODE_UNSPECIFIED, cause)),
        )
    }

    private fun http(status: Int): PlaybackException {
        val cause = HttpDataSource.InvalidResponseCodeException(
            status, null, null, emptyMap(), DataSpec.Builder().setUri("http://example.invalid/x").build(), ByteArray(0),
        )
        return error(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, cause)
    }

    @Test fun httpBusyCodesAreProviderRefusals() {
        for (code in listOf(403, 429, 503, 509, 458)) {
            assertEquals(TileFailure.ProviderRefused(code), classifyTileFailure(http(code)))
        }
    }

    @Test fun http404And500AreNotBusy() {
        assertEquals(TileFailure.Other, classifyTileFailure(http(404)))
        assertEquals(TileFailure.Other, classifyTileFailure(http(500)))
    }

    @Test fun ioErrorIsNetwork() {
        assertEquals(
            TileFailure.Network,
            classifyTileFailure(error(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, IOException("x"))),
        )
        assertEquals(
            TileFailure.Network,
            classifyTileFailure(error(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT)),
        )
    }

    @Test fun classificationNeverReadsTheErrorMessage() {
        val address = "http://203.0.113.9:8080/live/user/secret/1.ts"
        val withAddress = classifyTileFailure(error(PlaybackException.ERROR_CODE_DECODING_FAILED, message = address))
        val without = classifyTileFailure(error(PlaybackException.ERROR_CODE_DECODING_FAILED))
        assertEquals(without, withAddress)
        val other = classifyTileFailure(error(PlaybackException.ERROR_CODE_UNSPECIFIED, message = "Decoder failed $address"))
        assertEquals(TileFailure.Other, other)
        for (result in listOf(withAddress, other, classifyTileFailure(http(503)))) {
            assertFalse(result.toString().contains("203.0.113"))
            assertFalse(result.toString().contains("secret"))
        }
    }
}
