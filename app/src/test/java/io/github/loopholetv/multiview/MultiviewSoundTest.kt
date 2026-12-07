package io.github.loopholetv.multiview

import android.app.Application
import android.content.Context
import androidx.media3.common.C
import androidx.media3.test.utils.TestExoPlayerBuilder
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@Config(application = Application::class)
@RunWith(RobolectricTestRunner::class)
class MultiviewSoundTest {

    private fun rig(count: Int, cap: Int = 4, body: suspend TestScope.(GridRig) -> Unit) = runTest {
        val r = GridRig(this, cap)
        r.enter(count)
        body(r)
    }

    private val GridRig.heard: List<Boolean> get() = factory.players.map { it.audioFocus }

    @Test fun theFirstPictureHasTheSound() = rig(2) { r ->
        assertEquals(listOf(true, false), r.heard)
        assertEquals(0, r.controller.ui.value.soundTile)
        assertEquals(listOf(true, false), r.controller.ui.value.tiles.map { it.hasSound })
    }

    @Test fun focusMovesMuteTheOldAtOnceAndGiveTheNewSoundAfter250Ms() = rig(2) { r ->
        r.controller.focus(1)
        assertEquals(listOf(false, false), r.heard)
        assertNull(r.controller.ui.value.soundTile)
        advance(MultiviewController.SOUND_REST_MS - 1)
        assertEquals(listOf(false, false), r.heard)
        advance(1)
        assertEquals(listOf(false, true), r.heard)
        assertEquals(1, r.controller.ui.value.soundTile)
        assertEquals(1, r.controller.ui.value.focus)
    }

    @Test fun crossingATileFasterThanTheRestNeverPlaysItsSound() = rig(3) { r ->
        r.controller.focus(1)
        advance(100)
        r.controller.focus(2)
        advance(MultiviewController.SOUND_REST_MS - 1)
        assertFalse(r.factory.players[1].soundCalls.contains(true))
        advance(1)
        assertEquals(listOf(false, false, true), r.heard)
        assertFalse(r.factory.players[1].soundCalls.contains(true))
    }

    @Test fun focusBackOnThePictureThatHadTheSoundGivesItBackAtOnce() = rig(2) { r ->
        r.controller.focus(1)
        advance(100)
        r.controller.focus(0)
        assertEquals(listOf(true, false), r.heard)
        advance(1_000)
        assertEquals(listOf(true, false), r.heard)
    }

    @Test fun aNewPictureStartsMutedBeforeItOpens() = rig(2) { r ->
        val second = r.factory.players[1]
        assertEquals(listOf(false), second.soundCalls)
        assertFalse(second.audioFocus)
    }

    @Test fun mutedTilesHaveTheirAudioTrackDisabled() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val exo = TestExoPlayerBuilder(context).build()
        val tile = ExoTilePlayer(exo, OkHttpClient())
        try {
            assertTrue(exo.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_AUDIO))
            tile.setSound(true)
            assertFalse(exo.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_AUDIO))
            tile.setSound(false)
            assertTrue(exo.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_AUDIO))
        } finally {
            tile.release()
        }
    }

    @Test fun theVolumeStrategyIsOneSwitchAway() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val exo = TestExoPlayerBuilder(context).build()
        val tile = ExoTilePlayer(exo, OkHttpClient(), mute = VolumeZero)
        try {
            assertEquals(0f, exo.volume, 0f)
            assertFalse(exo.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_AUDIO))
            tile.setSound(true)
            assertEquals(1f, exo.volume, 0f)
        } finally {
            tile.release()
        }
    }

    @Test fun aPictureWhoseAudioFailedStaysSilentWhateverTheStrategy() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val exo = TestExoPlayerBuilder(context).build()
        val tile = ExoTilePlayer(exo, OkHttpClient(), mute = VolumeZero)
        try {
            tile.disableAudio()
            tile.setSound(true)
            assertTrue(exo.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_AUDIO))
        } finally {
            tile.release()
        }
    }

    @Test fun onlyTheSoundTileHoldsAudioFocus() = rig(3) { r ->
        r.controller.focus(1)
        advance(300)
        r.controller.focus(2)
        advance(100)
        r.controller.focus(0)
        advance(300)
        r.controller.focus(2)
        advance(300)
        r.controller.focus(null)
        advance(300)
        assertTrue("two pictures held focus at once", r.factory.maxFocusHolders <= 1)
        assertEquals(1, r.heard.count { it })
        assertEquals(listOf(false, false, true), r.heard)
    }

    @Test fun focusOnTheAddTileKeepsTheSound() = rig(2) { r ->
        r.controller.focus(1)
        advance(300)
        assertEquals(listOf(false, true), r.heard)
        r.controller.focus(null)
        advance(1_000)
        assertEquals(listOf(false, true), r.heard)
        assertEquals(1, r.controller.ui.value.soundTile)
        assertNull(r.controller.ui.value.focus)
    }

    @Test fun focusOnTheAddTileWhileTheSoundIsMovingGivesItBackToTheLastPicture() = rig(2) { r ->
        r.controller.focus(1)
        advance(100)
        r.controller.focus(null)
        assertEquals(listOf(true, false), r.heard)
        advance(1_000)
        assertEquals(listOf(true, false), r.heard)
    }

    @Test fun focusOnAMessageTileKeepsTheSoundOnTheLastPlayingPicture() = runTest {
        val r = GridRig(this)
        r.factory.script += Outcome.Ready
        r.factory.script += Outcome.Fail(refusalError(404))
        r.enter(2)
        assertTrue(r.statuses[1] is TileStatus.Message)
        r.controller.focus(1)
        advance(1_000)
        assertEquals(listOf(true), r.factory.players.filter { !it.released }.map { it.audioFocus })
        assertEquals(0, r.controller.ui.value.soundTile)
    }

    @Test fun removingTheSoundTileMovesSoundToTheFocusedOne() = rig(3) { r ->
        r.controller.focus(1)
        advance(300)
        r.controller.focus(2)
        // The sound is on its way to picture 3 when picture 2, which has it, goes.
        r.controller.remove(1)
        assertEquals(1, r.controller.ui.value.soundTile)
        assertTrue(r.factory.players[2].audioFocus)
        assertFalse(r.factory.players[0].audioFocus)
    }

    @Test fun removingTheSoundTileWithTheFocusOnTheAddTileGivesItToTheFirstPicture() = rig(3) { r ->
        r.controller.focus(2)
        advance(300)
        r.controller.focus(null)
        r.controller.remove(2)
        assertEquals(0, r.controller.ui.value.soundTile)
        assertTrue(r.factory.players[0].audioFocus)
    }

    @Test fun aSoundTileThatFailsPassesTheSoundOn() = rig(2) { r ->
        r.factory.players[0].fireError(decoderError())
        runCurrent()
        assertTrue(r.statuses[0] is TileStatus.Message)
        assertEquals(1, r.controller.ui.value.soundTile)
        assertTrue(r.factory.players[1].audioFocus)
    }

    @Test fun theGlobalAudioDelayAppliesOnlyToTheSoundTile() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val first = TestExoPlayerBuilder(context).build()
        val second = TestExoPlayerBuilder(context).build()
        val a = ExoTilePlayer(first, OkHttpClient(), audioDelayMs = { 150 })
        val b = ExoTilePlayer(second, OkHttpClient(), audioDelayMs = { 150 })
        try {
            a.setSound(true)
            b.setSound(false)
            assertEquals(150, a.appliedDelayMs)
            assertEquals(0, b.appliedDelayMs)
            a.setSound(false)
            b.setSound(true)
            assertEquals(0, a.appliedDelayMs)
            assertEquals(150, b.appliedDelayMs)
        } finally {
            a.release()
            b.release()
        }
    }
}
