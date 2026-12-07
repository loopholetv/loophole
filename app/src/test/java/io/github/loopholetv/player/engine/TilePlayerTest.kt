package io.github.loopholetv.player.engine

import android.content.Context
import android.media.AudioManager
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.test.utils.FakeMediaSource
import androidx.media3.test.utils.robolectric.RobolectricUtil
import androidx.test.core.app.ApplicationProvider
import io.github.loopholetv.data.settings.BufferPreset
import io.github.loopholetv.data.settings.Passthrough
import io.github.loopholetv.multiview.tileLoadControl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class TilePlayerTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun tile(): ExoPlayer =
        buildTilePlayer(context, ColourPolicy(), tileLoadControl(8 * 1024 * 1024))

    @Test fun tilePlayerDoesNotHandleAudioFocus() {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val player = tile()
        try {
            player.setMediaSource(FakeMediaSource())
            player.prepare()
            player.playWhenReady = true
            RobolectricUtil.runMainLooperUntil { player.playbackState == Player.STATE_READY }
            assertNull(shadowOf(audio).lastAudioFocusRequest)
        } finally {
            player.release()
        }
        // The shared player does ask for focus, so the check above can fail.
        val shared = buildEnginePlayer(context, EngineParts(loadControl = SwitchableLoadControl(BufferPreset.SMALL, 256)))
        try {
            shared.setMediaSource(FakeMediaSource())
            shared.prepare()
            shared.playWhenReady = true
            RobolectricUtil.runMainLooperUntil { shared.playbackState == Player.STATE_READY }
            assertNotNull(shadowOf(audio).lastAudioFocusRequest)
        } finally {
            shared.release()
        }
    }

    @Test fun tilePlayerHasNoTunnellingOrPassthroughConfigured() {
        val player = tile()
        try {
            assertFalse((player.trackSelector as androidx.media3.exoplayer.trackselection.DefaultTrackSelector).parameters.tunnelingEnabled)
            assertFalse(player.trackSelectionParameters.audioOffloadPreferences.isGaplessSupportRequired)
            assertEquals(
                androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED,
                player.trackSelectionParameters.audioOffloadPreferences.audioOffloadMode,
            )
        } finally {
            player.release()
        }
        val policy = tileSinkPolicy()
        assertEquals(Passthrough.OFF, policy.passthrough)
        assertTrue(policy.decodeDtsToPcm)
    }

    @Test fun tilePlayerUsesTheHardwareOnlySelector() {
        val player = tile()
        try {
            val renderer = (0 until player.rendererCount).map { player.getRenderer(it) }
                .filterIsInstance<MediaCodecVideoRenderer>().single()
            // Media3 keeps the selector in a private field of MediaCodecRenderer.
            val field = androidx.media3.exoplayer.mediacodec.MediaCodecRenderer::class.java
                .getDeclaredField("mediaCodecSelector")
            field.isAccessible = true
            assertTrue(field.get(renderer) is TileCodecSelector)
        } finally {
            player.release()
        }
    }

    @Test fun tilePlayerIgnoresBecomingNoisy() {
        val noisy = android.content.Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        val tilePlayer = tile()
        try {
            tilePlayer.setMediaSource(FakeMediaSource())
            tilePlayer.prepare()
            tilePlayer.playWhenReady = true
            RobolectricUtil.runMainLooperUntil { tilePlayer.playbackState == Player.STATE_READY }
            context.sendBroadcast(noisy)
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            assertTrue(tilePlayer.playWhenReady)
        } finally {
            tilePlayer.release()
        }
        // The shared player does both, so the checks above can fail.
        val shared = buildEnginePlayer(context, EngineParts(loadControl = SwitchableLoadControl(BufferPreset.SMALL, 256)))
        try {
            shared.setMediaSource(FakeMediaSource())
            shared.prepare()
            shared.playWhenReady = true
            RobolectricUtil.runMainLooperUntil { shared.playbackState == Player.STATE_READY }
            context.sendBroadcast(noisy)
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            assertFalse(shared.playWhenReady)
        } finally {
            shared.release()
        }
    }

    @Test fun tilePlayerKeepsOnlyCodecVideoRenderers() {
        val player = tile()
        try {
            val video = (0 until player.rendererCount).filter { player.getRendererType(it) == C.TRACK_TYPE_VIDEO }
            assertEquals(1, video.size)
            assertTrue(player.getRenderer(video.single()) is MediaCodecVideoRenderer)
            assertTrue((0 until player.rendererCount).none { player.getRendererType(it) == C.TRACK_TYPE_TEXT })
        } finally {
            player.release()
        }
    }

    private fun info(name: String, hardware: Boolean, software: Boolean) = MediaCodecInfo.newInstance(
        name, MimeTypes.VIDEO_H264, MimeTypes.VIDEO_H264, null, hardware, software,
        /* vendor = */ !software, /* forceDisableAdaptive = */ false, /* forceSecure = */ false,
    )

    @Test fun hardwareOnlySelectorDropsSoftwareDecoders() {
        assertTrue(isTileCodec(hardwareAccelerated = true, softwareOnly = false))
        assertFalse(isTileCodec(hardwareAccelerated = false, softwareOnly = false))
        assertFalse(isTileCodec(hardwareAccelerated = true, softwareOnly = true))
        assertFalse(isTileCodec(hardwareAccelerated = false, softwareOnly = true))

        val hw = info("hw", hardware = true, software = false)
        val sw = info("sw", hardware = false, software = true)
        val plain = info("plain", hardware = false, software = false)
        val base = MediaCodecSelector { _, _, _ -> listOf(sw, plain, hw) }
        val selected = TileCodecSelector(base).getDecoderInfos(MimeTypes.VIDEO_H264, false, false)
        assertEquals(listOf(hw), selected)
    }

    @Test fun audioDecodersAreLeftAlone() {
        val sw = info("sw", hardware = false, software = true)
        val base = MediaCodecSelector { _, _, _ -> listOf(sw) }
        assertEquals(listOf(sw), TileCodecSelector(base).getDecoderInfos(MimeTypes.AUDIO_AAC, false, false))
    }

    @Test fun aSoftwareOnlyCodecLeavesNoDecoder() {
        val sw = info("sw", hardware = false, software = true)
        val base = MediaCodecSelector { _, _, _ -> listOf(sw) }
        assertTrue(TileCodecSelector(base).getDecoderInfos(MimeTypes.VIDEO_H264, false, false).isEmpty())
    }

    @Test fun eachTilePlayerIsItsOwnInstance() {
        val a = tile()
        val b = tile()
        try {
            assertNotSame(a, b)
        } finally {
            a.release()
            b.release()
        }
    }

    @Test fun releasingOneTilePlayerLeavesAnother() {
        val a = tile()
        val b = tile()
        try {
            a.release()
            assertTrue(a.isReleased)
            assertFalse(b.isReleased)
            b.setMediaSource(FakeMediaSource())
            b.prepare()
            RobolectricUtil.runMainLooperUntil { b.playbackState == Player.STATE_READY }
        } finally {
            b.release()
        }
    }

    @Test fun playerEngineIsOnlyAdded() {
        val engine = Class.forName("io.github.loopholetv.player.engine.PlayerEngineKt")
        val build = engine.declaredMethods.single { it.name == "buildEnginePlayer" }
        assertEquals(listOf(Context::class.java, EngineParts::class.java), build.parameterTypes.toList())
        assertEquals(ExoPlayer::class.java, build.returnType)
        val constructor = EngineParts::class.java.declaredConstructors.first { it.parameterTypes.size == 5 }
        assertEquals(
            listOf(
                CodecPolicy::class.java, ColourPolicy::class.java, SinkPolicy::class.java,
                SwitchableLoadControl::class.java, io.github.loopholetv.player.AudioDelay::class.java,
            ),
            constructor.parameterTypes.toList(),
        )
    }
}
