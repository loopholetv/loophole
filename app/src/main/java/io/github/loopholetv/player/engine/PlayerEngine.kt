@file:OptIn(UnstableApi::class)

package io.github.loopholetv.player.engine

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.metadata.MetadataOutput
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import io.github.loopholetv.data.settings.BufferPreset
import io.github.loopholetv.data.settings.Passthrough
import io.github.loopholetv.player.AudioDelay

/**
 * The switchable parts of the player engine. Changing a policy or the buffer preset applies at the next
 * stream start; [audioDelay] applies to samples read after the change.
 */
class EngineParts(
    val codecPolicy: CodecPolicy = CodecPolicy(),
    val colourPolicy: ColourPolicy = ColourPolicy(),
    val sinkPolicy: SinkPolicy = SinkPolicy(),
    val loadControl: SwitchableLoadControl = SwitchableLoadControl(BufferPreset.NORMAL, 256),
    val audioDelay: AudioDelay = AudioDelay(),
)

/** Whether the FFmpeg native library loaded. False, never an exception, when it is missing or broken. */
fun ffmpegAvailable(): Boolean = try {
    FfmpegLibrary.isAvailable()
} catch (t: Throwable) {
    false
}

/** Whether FFmpeg is loaded and can decode audio of [mime]. False, never an exception, on any failure. */
fun ffmpegSupports(mime: String): Boolean = try {
    FfmpegLibrary.supportsFormat(mime)
} catch (t: Throwable) {
    false
}

/**
 * Builds the app's player around [parts].
 *
 * The FFmpeg audio renderer is added after the MediaCodec one (extension mode ON), so it is used only when
 * MediaCodec cannot handle a track and passthrough stays possible. If its native library is missing the
 * renderer reports every format unsupported and MediaCodec is used as before.
 */
fun buildEnginePlayer(context: Context, parts: EngineParts): ExoPlayer {
    val renderers = EngineRenderersFactory(context.applicationContext, parts.sinkPolicy, parts.colourPolicy)
        .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
        .setEnableDecoderFallback(true)
        .setMediaCodecSelector(PolicyCodecSelector(parts.codecPolicy, ::ffmpegSupports))
    val audio = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
        .build()
    return ExoPlayer.Builder(context.applicationContext, renderers)
        .setLooper(Looper.getMainLooper())
        .setAudioAttributes(audio, /* handleAudioFocus = */ true)
        .setHandleAudioBecomingNoisy(true)
        .setWakeMode(C.WAKE_MODE_NETWORK)
        .setLoadControl(parts.loadControl)
        .build()
}

/**
 * Media3's limit on dropped frames between reports, as its own factory sets it. The builder in
 * [EngineRenderersFactory.buildVideoRenderers] copies Media3 1.11.1's private `createMediaCodecVideoRenderer`;
 * re-check it against that method whenever Media3 is upgraded.
 */
private const val MAX_DROPPED_FRAMES_TO_NOTIFY = 50

/**
 * Wraps the default audio sink in a [PolicyAudioSink]; MediaCodec and FFmpeg renderers share it. The
 * MediaCodec video renderer is replaced by an [EngineVideoRenderer] built the same way.
 */
private class EngineRenderersFactory(
    context: Context,
    private val sinkPolicy: SinkPolicy,
    private val colourPolicy: ColourPolicy,
) : DefaultRenderersFactory(context) {

    override fun buildVideoRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        eventHandler: Handler,
        eventListener: VideoRendererEventListener,
        allowedVideoJoiningTimeMs: Long,
        out: ArrayList<Renderer>,
    ) {
        super.buildVideoRenderers(
            context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback, eventHandler, eventListener,
            allowedVideoJoiningTimeMs, out,
        )
        val index = out.indexOfFirst { it is MediaCodecVideoRenderer }
        if (index < 0) return
        val builder = MediaCodecVideoRenderer.Builder(context)
            .setCodecAdapterFactory(codecAdapterFactory)
            .setMediaCodecSelector(mediaCodecSelector)
            .setAllowedJoiningTimeMs(allowedVideoJoiningTimeMs)
            .setEnableDecoderFallback(enableDecoderFallback)
            .setEventHandler(eventHandler)
            .setEventListener(eventListener)
            .setMaxDroppedFramesToNotify(MAX_DROPPED_FRAMES_TO_NOTIFY)
        out[index] = EngineVideoRenderer(builder, colourPolicy)
    }

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean,
    ): AudioSink? = super.buildAudioSink(context, enableFloatOutput, enableAudioTrackPlaybackParams)
        ?.let { PolicyAudioSink(it, sinkPolicy) }
}

/** Whether a video decoder may be used in a picture tile: hardware accelerated and not software-only. */
fun isTileCodec(hardwareAccelerated: Boolean, softwareOnly: Boolean): Boolean = hardwareAccelerated && !softwareOnly

/**
 * Drops video decoders that [isTileCodec] refuses, so a software decoder never takes the CPU from the other
 * pictures. Audio lists pass through. With no decoder left the renderer reports an unsupported format.
 */
class TileCodecSelector(private val base: MediaCodecSelector) : MediaCodecSelector {
    override fun getDecoderInfos(
        mimeType: String,
        requiresSecureDecoder: Boolean,
        requiresTunnelingDecoder: Boolean,
    ): List<MediaCodecInfo> {
        val infos = base.getDecoderInfos(mimeType, requiresSecureDecoder, requiresTunnelingDecoder)
        return if (MimeTypes.isVideo(mimeType)) infos.filter { isTileCodec(it.hardwareAccelerated, it.softwareOnly) } else infos
    }
}

/** The sink policy of a tile player: compressed audio is always decoded, never passed through. */
fun tileSinkPolicy(): SinkPolicy = SinkPolicy().apply {
    passthrough = Passthrough.OFF
    decodeDtsToPcm = true
}

/** Keeps the MediaCodec video renderer and drops extension video and text renderers, which a tile never needs. */
private class TileRenderersFactory(private val inner: RenderersFactory) : RenderersFactory {
    override fun createRenderers(
        eventHandler: Handler,
        videoRendererEventListener: VideoRendererEventListener,
        audioRendererEventListener: AudioRendererEventListener,
        textRendererOutput: TextOutput,
        metadataRendererOutput: MetadataOutput,
    ): Array<Renderer> = inner.createRenderers(
        eventHandler, videoRendererEventListener, audioRendererEventListener, textRendererOutput, metadataRendererOutput,
    ).filter {
        when (it.trackType) {
            C.TRACK_TYPE_VIDEO -> it is MediaCodecVideoRenderer
            C.TRACK_TYPE_TEXT -> false
            else -> true
        }
    }.toTypedArray()
}

/**
 * Builds the player of one picture tile. It shares [buildEnginePlayer]'s renderers (a new decoder per output
 * surface is kept) with hardware-only video decoders, no tunnelling, no frame-rate matching, no audio focus
 * of its own (the grid gives it to the picture with sound), no wake lock and [loadControl] for buffering.
 * Its audio sink always follows [tileSinkPolicy]; a caller cannot change it.
 */
fun buildTilePlayer(
    context: Context,
    colourPolicy: ColourPolicy,
    loadControl: LoadControl,
): ExoPlayer {
    val renderers = EngineRenderersFactory(context.applicationContext, tileSinkPolicy(), colourPolicy)
        .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
        .setEnableDecoderFallback(true)
        .setMediaCodecSelector(TileCodecSelector(PolicyCodecSelector(CodecPolicy(), ::ffmpegSupports)))
    val audio = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
        .build()
    return ExoPlayer.Builder(context.applicationContext, TileRenderersFactory(renderers))
        .setLooper(Looper.getMainLooper())
        .setAudioAttributes(audio, /* handleAudioFocus = */ false)
        .setHandleAudioBecomingNoisy(false)
        .setLoadControl(loadControl)
        .build()
}
