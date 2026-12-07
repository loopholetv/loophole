package io.github.loopholetv.ui.player

import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.media3.common.Player
import io.github.loopholetv.data.db.ChannelEntity
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.player.Playback
import io.github.loopholetv.player.PlaybackState
import io.github.loopholetv.player.StreamTags
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The screen also stays on while a Multiview picture plays; the player's own rule is the one it was. */
@RunWith(RobolectricTestRunner::class)
class KeepScreenOnMultiviewTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private class FakePlayback(initial: PlaybackState = PlaybackState.Idle) : Playback {
        val flow = MutableStateFlow(initial)
        override val player: Player get() = error("not used")
        override val state: StateFlow<PlaybackState> = flow
        override fun play(channel: ChannelEntity) = Unit
        override fun stop() = Unit
        override suspend fun endBuffer() = Unit
    }

    private val tiles = MutableStateFlow(false)
    private val playback = FakePlayback()
    private var kept = { false }

    private fun show() {
        compose.setContent {
            val view = LocalView.current
            kept = { view.keepScreenOn }
            KeepScreenOnWhilePlaying(playback, tiles)
        }
        compose.waitForIdle()
    }

    @Test fun screenStaysOnWhileATileIsPlaying() {
        show()
        assertFalse(kept())
        tiles.value = true
        compose.waitForIdle()
        assertTrue(kept())
    }

    @Test fun screenIsFreeAgainWhenNoTilePlays() {
        tiles.value = true
        show()
        assertTrue(kept())
        tiles.value = false
        compose.waitForIdle()
        assertFalse(kept())
    }

    @Test fun playerOnlyBehaviourIsUnchanged() {
        show()
        playback.flow.value = PlaybackState.Playing(1, StreamTags(null, null, null))
        compose.waitForIdle()
        assertTrue(kept())
        playback.flow.value = PlaybackState.Error(1, UiText.Raw("x"))
        compose.waitForIdle()
        assertFalse(kept())
        playback.flow.value = PlaybackState.Buffering(1)
        compose.waitForIdle()
        assertTrue(kept())
        // Either one is enough, and neither blocks the other from letting go.
        tiles.value = true
        playback.flow.value = PlaybackState.Idle
        compose.waitForIdle()
        assertTrue(kept())
        tiles.value = false
        compose.waitForIdle()
        assertFalse(kept())
    }

    @Test fun theFunctionKeepsItsOldAnswerWithoutTiles() {
        assertTrue(shouldKeepScreenOn(PlaybackState.Buffering(1)))
        assertFalse(shouldKeepScreenOn(PlaybackState.Idle))
        assertTrue(shouldKeepScreenOn(PlaybackState.Idle, tilesPlaying = true))
        assertEquals(false, shouldKeepScreenOn(PlaybackState.Error(1, UiText.Raw("x")), tilesPlaying = false))
    }
}
