package io.github.loopholetv.multiview

import android.app.Application
import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.test.utils.TestExoPlayerBuilder
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What a picture asks of the video its player selects: a cell's worth, never a full screen's. */
@OptIn(ExperimentalCoroutinesApi::class)
@Config(application = Application::class)
@RunWith(RobolectricTestRunner::class)
class TileVideoCapTest {

    private val budget = DecoderBudget(DecoderEnv(4, lowRam = false, heapClassMb = 256, api = 28, coversFullHd30 = null))

    private fun withTile(block: (ExoTilePlayer, ExoPlayer) -> Unit) {
        val context: Context = ApplicationProvider.getApplicationContext()
        val exo = TestExoPlayerBuilder(context).build()
        val tile = ExoTilePlayer(exo, OkHttpClient())
        try {
            block(tile, exo)
        } finally {
            tile.release()
        }
    }

    @Test fun twoPicturesAskForHdAndTheCellViewport() = withTile { tile, exo ->
        val (w, h) = budget.perTileMaxVideo(2)
        tile.setMaxVideo(w, h)
        val p = exo.trackSelectionParameters
        assertEquals(1280, p.maxVideoWidth)
        assertEquals(720, p.maxVideoHeight)
        assertEquals(1280, p.viewportWidth)
        assertEquals(720, p.viewportHeight)
        assertFalse(p.viewportOrientationMayChange)
        assertFalse(p.forceHighestSupportedBitrate)
    }

    @Test fun fourPicturesAskForQhd() = withTile { tile, exo ->
        val (w, h) = budget.perTileMaxVideo(4)
        tile.setMaxVideo(w, h)
        val p = exo.trackSelectionParameters
        assertEquals(960, p.maxVideoWidth)
        assertEquals(540, p.maxVideoHeight)
        assertEquals(960, p.viewportWidth)
        assertEquals(540, p.viewportHeight)
    }

    @Test fun theLimitCanBeLoweredLaterAndKeepsTheMutedAudio() = withTile { tile, exo ->
        tile.setMaxVideo(1280, 720)
        tile.setMaxVideo(960, 540)
        assertEquals(960, exo.trackSelectionParameters.maxVideoWidth)
        assertTrue(exo.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_AUDIO))
    }

    @Test fun aTransientAudioFocusLossMeansThePictureIsNotMeantToPlay() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val real = TestExoPlayerBuilder(context).build()
        var suppression = Player.PLAYBACK_SUPPRESSION_REASON_NONE
        // The same player, reporting what the system does to it: playWhenReady stays true while playback is held back.
        val exo = java.lang.reflect.Proxy.newProxyInstance(
            ExoPlayer::class.java.classLoader, arrayOf(ExoPlayer::class.java),
        ) { _, method, args ->
            if (method.name == "getPlaybackSuppressionReason") {
                suppression
            } else {
                try {
                    method.invoke(real, *(args ?: emptyArray()))
                } catch (e: java.lang.reflect.InvocationTargetException) {
                    throw e.targetException
                }
            }
        } as ExoPlayer
        val tile = ExoTilePlayer(exo, OkHttpClient())
        try {
            exo.playWhenReady = true
            assertTrue(tile.wantsToPlay())
            suppression = Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS
            assertTrue(exo.playWhenReady)
            assertFalse(tile.wantsToPlay())
            assertFalse(tile.isRenderingReady())
            suppression = Player.PLAYBACK_SUPPRESSION_REASON_NONE
            assertTrue(tile.wantsToPlay())
        } finally {
            real.release()
        }
    }

    @Test fun everyPictureStartsWithTheCapBeforeItOpens() = runTest {
        val r = GridRig(this)
        r.enter(2)
        assertTrue(r.factory.players.all { it.maxVideoBeforeOpen.first() })
        assertEquals(listOf(1280 to 720), r.factory.players[1].maxVideoCalls)
    }

    @Test fun addingAThirdPictureLowersTheCapOfThePicturesAlreadyPlaying() = runTest {
        val r = GridRig(this)
        r.enter(2)
        assertEquals(listOf(1280 to 720), r.factory.players[0].maxVideoCalls.distinct())
        r.controller.add(r.live(3))
        runCurrent()
        for (player in r.factory.players.take(2)) assertEquals(960 to 540, player.maxVideoCalls.last())
        assertEquals(960 to 540, r.factory.players[2].maxVideoCalls.first())
        assertTrue(r.factory.players[2].maxVideoBeforeOpen.first())
    }

    @Test fun removingBackToTwoRaisesTheCapAgain() = runTest {
        val r = GridRig(this)
        r.enter(3)
        r.controller.remove(2)
        runCurrent()
        for (player in r.factory.players.take(2)) assertEquals(1280 to 720, player.maxVideoCalls.last())
    }

    @Test fun aCountThatKeepsTheSameCapDoesNotTouchThePlayers() = runTest {
        val r = GridRig(this)
        r.enter(3)
        val before = r.factory.players.map { it.maxVideoCalls.size }
        r.controller.add(r.live(4))
        runCurrent()
        assertEquals(before, r.factory.players.take(3).map { it.maxVideoCalls.size })
    }
}
