@file:OptIn(UnstableApi::class)

package io.github.loopholetv.multiview

import android.content.Context
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import io.github.loopholetv.data.settings.normaliseAudioDelay
import io.github.loopholetv.player.AudioDelay
import io.github.loopholetv.player.AudioDelayMediaSource
import io.github.loopholetv.player.ResolvedStream
import io.github.loopholetv.player.engine.ColourPolicy
import io.github.loopholetv.player.engine.buildTilePlayer
import okhttp3.OkHttpClient

/** How a picture without the sound stops making it. One strategy is used for every tile. */
interface AudioMute {
    /** Makes [player] silent ([sound] false) or audible. */
    fun apply(player: ExoPlayer, sound: Boolean)
}

/** Switches the audio track off, so a muted picture holds no audio decoder and no audio output. */
object TrackDisabled : AudioMute {
    override fun apply(player: ExoPlayer, sound: Boolean) {
        disableAudioTrack(player, !sound)
    }
}

/** Turns the volume down and leaves the track on; the fallback for a device where switching the track is slow. */
object VolumeZero : AudioMute {
    override fun apply(player: ExoPlayer, sound: Boolean) {
        player.volume = if (sound) 1f else 0f
    }
}

private fun disableAudioTrack(player: ExoPlayer, disabled: Boolean) {
    val current = player.trackSelectionParameters
    if (current.disabledTrackTypes.contains(C.TRACK_TYPE_AUDIO) == disabled) return
    player.trackSelectionParameters = current.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, disabled).build()
}

private val TILE_AUDIO_ATTRIBUTES = AudioAttributes.Builder()
    .setUsage(C.USAGE_MEDIA)
    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
    .build()

/**
 * A [TilePlayer] on an ExoPlayer that reads through the tiles' own HTTP client. The player starts silent; only the
 * picture with the sound has audio focus, and the lip-sync delay of the settings applies to that picture alone.
 */
class ExoTilePlayer(
    private val exo: ExoPlayer,
    private val http: OkHttpClient,
    private val mute: AudioMute = TrackDisabled,
    private val audioDelayMs: () -> Int = { 0 },
) : TilePlayer {
    override var listener: TilePlayerListener? = null

    override val player: Player get() = exo

    private val delay = AudioDelay(0)

    /** The lip-sync delay this player's picture applies now. */
    internal val appliedDelayMs: Int get() = delay.delayMs

    private val events = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) listener?.onReady()
            if (playbackState == Player.STATE_ENDED) listener?.onEnded()
        }

        override fun onRenderedFirstFrame() {
            listener?.onRenderedFirstFrame()
        }

        override fun onPlayerError(error: PlaybackException) {
            listener?.onError(error)
        }
    }

    init {
        exo.addListener(events)
        mute.apply(exo, false)
    }

    override fun open(stream: ResolvedStream, mediaId: String, asHls: Boolean) {
        val dataSource = OkHttpDataSource.Factory(http)
            .setUserAgent(stream.userAgent)
            .setDefaultRequestProperties(stream.headers)
        val item = MediaItem.Builder().setUri(stream.url.toUri()).setMediaId(mediaId)
            .apply { if (asHls) setMimeType(MimeTypes.APPLICATION_M3U8) }
            .build()
        val source = DefaultMediaSourceFactory(dataSource).createMediaSource(item)
        exo.setMediaSource(AudioDelayMediaSource(source, delay))
        exo.playWhenReady = true
        exo.prepare()
    }

    override fun openRecording(url: String, startMs: Long) {
        val dataSource = OkHttpDataSource.Factory(http)
        val item = MediaItem.fromUri(url.toUri())
        exo.setMediaSource(DefaultMediaSourceFactory(dataSource).createMediaSource(item), startMs)
        exo.playWhenReady = true
        exo.prepare()
    }

    override fun setSound(on: Boolean) {
        // Sound off first, so two players are never heard, or hold audio focus, at once.
        if (!on) exo.setAudioAttributes(TILE_AUDIO_ATTRIBUTES, /* handleAudioFocus = */ false)
        mute.apply(exo, on)
        delay.delayMs = if (on) normaliseAudioDelay(audioDelayMs()) else 0
        if (on) exo.setAudioAttributes(TILE_AUDIO_ATTRIBUTES, /* handleAudioFocus = */ true)
    }

    override fun disableAudio() {
        disableAudioTrack(exo, disabled = true)
    }

    override fun setMaxVideo(width: Int, height: Int) {
        val current = exo.trackSelectionParameters
        if (current.maxVideoWidth == width && current.maxVideoHeight == height) return
        exo.trackSelectionParameters = current.buildUpon()
            .setMaxVideoSize(width, height)
            .setViewportSize(width, height, /* viewportOrientationMayChange = */ false)
            .setForceHighestSupportedBitrate(false)
            .build()
    }

    override fun setPaused(paused: Boolean) {
        exo.playWhenReady = !paused
    }

    override fun positionMs(): Long = exo.currentPosition

    override fun hasVideoTrack(): Boolean = exo.currentTracks.isTypeSupportedOrNot(C.TRACK_TYPE_VIDEO)

    override fun hasSupportedVideoTrack(): Boolean =
        exo.currentTracks.groups.any { it.type == C.TRACK_TYPE_VIDEO && it.isSupported(/* allowExceedsCapabilities = */ true) }

    override fun videoMimeType(): String? =
        exo.currentTracks.groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO }?.takeIf { it.length > 0 }?.getTrackFormat(0)?.sampleMimeType

    override fun wantsToPlay(): Boolean = exo.playWhenReady && !suppressed()

    override fun isRenderingReady(): Boolean = wantsToPlay() && exo.playbackState == Player.STATE_READY

    /** Playback is held back by the system (a transient audio-focus loss, say): the picture is not meant to move. */
    private fun suppressed(): Boolean = exo.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE

    override fun release() {
        exo.removeListener(events)
        exo.release()
    }
}

/** Whether the tracks include one of [type], playable or not: a track the device cannot decode still counts. */
private fun androidx.media3.common.Tracks.isTypeSupportedOrNot(type: Int): Boolean = groups.any { it.type == type }

/**
 * Builds an [ExoTilePlayer] per picture: hardware decoders only, its own buffer of [byteBudget] bytes, and
 * [http] for every request.
 */
class ExoTilePlayerFactory(
    private val context: Context,
    private val http: OkHttpClient,
    private val colourPolicy: ColourPolicy,
    private val audioMute: AudioMute = TrackDisabled,
    private val audioDelayMs: () -> Int = { 0 },
    private val byteBudget: () -> Int,
) : TilePlayerFactory {
    override fun create(): TilePlayer =
        ExoTilePlayer(buildTilePlayer(context, colourPolicy, tileLoadControl(byteBudget())), http, audioMute, audioDelayMs)
}
