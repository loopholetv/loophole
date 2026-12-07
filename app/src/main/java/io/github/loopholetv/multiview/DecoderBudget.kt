@file:OptIn(UnstableApi::class)

package io.github.loopholetv.multiview

import android.app.ActivityManager
import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo.VideoCapabilities.PerformancePoint
import android.os.Build
import androidx.annotation.OptIn
import androidx.annotation.RequiresApi
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil

/** What this device reports about its video decoders, read once per session. */
data class DecoderEnv(
    /** The hardware decoders' `getMaxSupportedInstances` for the tile format; null when none is known. */
    val maxInstancesForMime: Int?,
    val lowRam: Boolean,
    /** The per-app heap size in MB (`ActivityManager.memoryClass`). */
    val heapClassMb: Int,
    val api: Int,
    /** Whether a hardware decoder's performance points cover 1080p30; null when there is no information. */
    val coversFullHd30: Boolean?,
)

private const val MAX_PICTURES = 4
private const val WEAK_DEVICE_PICTURES = 2
private const val SMALL_HEAP_MB = 192
private const val PERFORMANCE_POINTS_API = 29
private const val FULL_HD_WIDTH = 1920
private const val FULL_HD_HEIGHT = 1080
private const val FULL_HD_FPS = 30

/**
 * How many pictures this device is offered, and the lower value it learns when a decoder fails.
 *
 * The decoder instance count is an upper bound, not a promise; performance points describe one instance, so
 * they can lower the estimate but never size a grid alone.
 */
class DecoderBudget(env: DecoderEnv) {

    /** The estimate made from [env], 1 to 4. */
    val estimate: Int = run {
        var pictures = env.maxInstancesForMime ?: MAX_PICTURES
        if (env.lowRam || env.heapClassMb < SMALL_HEAP_MB) pictures = minOf(pictures, WEAK_DEVICE_PICTURES)
        if (env.api >= PERFORMANCE_POINTS_API && env.coversFullHd30 == false) {
            pictures = minOf(pictures, WEAK_DEVICE_PICTURES)
        }
        pictures.coerceIn(1, MAX_PICTURES)
    }

    /** The number of pictures allowed for the rest of this session. */
    @Volatile
    var cap: Int = estimate
        private set

    /**
     * A decoder failed while [decoderHoldingTiles] tiles held one, the failed tile included: [decoderHoldingTiles] - 1
     * pictures were working. The cap only ever goes down, and never below 1.
     */
    @Synchronized
    fun learnFailure(decoderHoldingTiles: Int) {
        cap = minOf(cap, maxOf(1, decoderHoldingTiles - 1))
    }

    /** Whether one more decoder-holding tile may be added to [decoderHoldingTiles] existing ones. */
    fun mayAdd(decoderHoldingTiles: Int): Boolean = decoderHoldingTiles < cap

    /** The largest video a tile asks for, width and height, in a grid of [pictures]. */
    val perTileMaxVideo: (pictures: Int) -> Pair<Int, Int> = { pictures ->
        if (pictures <= 2) HD_TILE else SD_TILE
    }

    private companion object {
        val HD_TILE = 1280 to 720
        val SD_TILE = 960 to 540
    }
}

/** What the first hardware decoder for a format reports. */
data class DecoderFacts(val maxInstances: Int?, val coversFullHd30: Boolean?)

/**
 * The facts of the first hardware video decoder Media3 would pick for [mime], or null when there is none or the
 * query fails. Performance points are read only on API 29 and above.
 */
fun firstHardwareDecoderFacts(mime: String): DecoderFacts? {
    val first = try {
        MediaCodecUtil.getDecoderInfos(mime, /* requiresSecureDecoder = */ false, /* requiresTunnelingDecoder = */ false)
            .firstOrNull { it.hardwareAccelerated && !it.softwareOnly }
    } catch (e: MediaCodecUtil.DecoderQueryException) {
        null
    } ?: return null
    return DecoderFacts(
        maxInstances = first.capabilities?.maxSupportedInstances,
        coversFullHd30 = if (Build.VERSION.SDK_INT >= PERFORMANCE_POINTS_API) coversFullHd(first) else null,
    )
}

/**
 * Reads the decoder environment for [mime] (AVC when the tile format is not yet known). The instance count and
 * performance points come from the decoder [lookup] returns, by default the first hardware one.
 */
fun readDecoderEnv(
    context: Context,
    mime: String = MimeTypes.VIDEO_H264,
    lookup: (String) -> DecoderFacts? = ::firstHardwareDecoderFacts,
): DecoderEnv {
    val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    val facts = lookup(mime)
    return DecoderEnv(
        maxInstancesForMime = facts?.maxInstances,
        lowRam = activityManager.isLowRamDevice,
        heapClassMb = activityManager.memoryClass,
        api = Build.VERSION.SDK_INT,
        coversFullHd30 = if (Build.VERSION.SDK_INT >= PERFORMANCE_POINTS_API) facts?.coversFullHd30 else null,
    )
}

@RequiresApi(PERFORMANCE_POINTS_API)
private fun coversFullHd(info: MediaCodecInfo): Boolean? {
    val points = info.capabilities?.videoCapabilities?.supportedPerformancePoints
    if (points.isNullOrEmpty()) return null
    val target = PerformancePoint(FULL_HD_WIDTH, FULL_HD_HEIGHT, FULL_HD_FPS)
    return points.any { it.covers(target) }
}

/** Why a tile's player failed, by kind. Carries no address, name or message. */
sealed interface TileFailure {
    /** Whether this failure shows the device cannot hold as many decoders as it was trying to. */
    val lowersTheCap: Boolean get() = false

    /** A decoder could not start, be queried, decode, or was taken back for another. */
    data object DecoderFailure : TileFailure {
        override val lowersTheCap: Boolean get() = true
    }

    /** The provider refused the connection with [code]. */
    data class ProviderRefused(val code: Int) : TileFailure

    data object Network : TileFailure

    /** An audio decoder failed; the picture keeps playing without sound and the cap is not lowered. */
    data object AudioFailure : TileFailure

    /** No decoder can show this picture's format; the cap is not lowered. */
    data object FormatUnsupported : TileFailure

    data object Other : TileFailure
}

/**
 * Classifies [error] by Media3's named error codes and by its causes, never by number or message.
 */
fun classifyTileFailure(error: PlaybackException): TileFailure {
    val audio = failedOnNonVideo(error)
    when (error.errorCode) {
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ->
            return if (audio) TileFailure.AudioFailure else TileFailure.FormatUnsupported
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
        -> return if (audio) TileFailure.AudioFailure else TileFailure.DecoderFailure
    }
    var cause: Throwable? = error.cause
    var depth = 0
    while (cause != null && depth < MAX_CAUSE_DEPTH) {
        when (cause) {
            is MediaCodecRenderer.DecoderInitializationException,
            is MediaCodec.CodecException,
            -> return if (audio) TileFailure.AudioFailure else TileFailure.DecoderFailure
            is HttpDataSource.InvalidResponseCodeException ->
                return if (cause.responseCode in TileHttp.BUSY_CODES) {
                    TileFailure.ProviderRefused(cause.responseCode)
                } else {
                    TileFailure.Other
                }
        }
        cause = cause.cause
        depth++
    }
    return when (error.errorCode) {
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        -> TileFailure.Network
        else -> TileFailure.Other
    }
}

private const val MAX_CAUSE_DEPTH = 8

/** Whether [error] came from a renderer whose format is known and is not video. */
private fun failedOnNonVideo(error: PlaybackException): Boolean {
    val mime = (error as? ExoPlaybackException)
        ?.takeIf { it.type == ExoPlaybackException.TYPE_RENDERER }
        ?.rendererFormat?.sampleMimeType
    return mime != null && !MimeTypes.isVideo(mime)
}

/**
 * Whether [error] says no decoder existed for the format at all, as opposed to one that failed to start: the
 * initialisation failure that carries neither a decoder nor a cause of its own.
 */
fun hasNoDecoder(error: PlaybackException): Boolean {
    var cause: Throwable? = error.cause
    var depth = 0
    while (cause != null && depth < MAX_CAUSE_DEPTH) {
        if (cause is MediaCodecRenderer.DecoderInitializationException && cause.codecInfo == null && cause.cause == null) return true
        cause = cause.cause
        depth++
    }
    return false
}

/** The MIME type of the format a renderer failed on, when [error] came from a renderer that knows it. */
fun rendererMimeType(error: PlaybackException): String? =
    (error as? ExoPlaybackException)?.takeIf { it.type == ExoPlaybackException.TYPE_RENDERER }?.rendererFormat?.sampleMimeType

/**
 * Whether the device has a video decoder for [mime] that tiles refuse because it is not a hardware one (the
 * full-screen player may still use it). False when there is none, or the query fails.
 */
fun softwareDecoderExists(mime: String): Boolean = try {
    MediaCodecUtil.getDecoderInfos(mime, /* requiresSecureDecoder = */ false, /* requiresTunnelingDecoder = */ false)
        .any { !it.hardwareAccelerated || it.softwareOnly }
} catch (e: MediaCodecUtil.DecoderQueryException) {
    false
}
