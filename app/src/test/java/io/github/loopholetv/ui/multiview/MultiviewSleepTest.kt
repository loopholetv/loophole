package io.github.loopholetv.ui.multiview

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import io.github.loopholetv.R
import io.github.loopholetv.data.db.ChannelScope
import io.github.loopholetv.multiview.GridRig
import io.github.loopholetv.multiview.MultiviewController
import io.github.loopholetv.multiview.advance
import io.github.loopholetv.multiview.sleepExpiry
import io.github.loopholetv.player.PreviewHold
import io.github.loopholetv.player.SleepState
import io.github.loopholetv.player.SleepTimer
import io.github.loopholetv.ui.theme.LoopholeTheme
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The sleep timer on the grid: the warning card takes any key, and running out ends the grid. */
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MultiviewSleepTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun text(id: Int, vararg args: Any) = ApplicationProvider.getApplicationContext<Application>().getString(id, *args)

    private val sleep = MutableStateFlow<SleepState>(SleepState.Off)
    private var kept = 0
    private val tileKeys = mutableListOf<KeyEventType>()

    private fun show() {
        compose.setContent {
            LoopholeTheme {
                SleepWarningOverGrid(
                    sleep = sleep,
                    keepWatching = {
                        // As the view model does: only a warning takes the key.
                        (sleep.value is SleepState.Warning).also { if (it) kept++ }
                    },
                ) {
                    Box(
                        Modifier.size(100.dp).testTag("tile").onKeyEvent { tileKeys += it.type; true }.focusable(),
                    )
                }
            }
        }
        compose.onNodeWithTag("tile").requestFocus()
    }

    @Test fun warningCardShowsOnTheGridAndAnyKeyKeepsTheTvAwake() {
        show()
        compose.onNodeWithTag("tile").performKeyInput { pressKey(Key.DirectionRight) }
        // No warning: the key reaches the picture as before.
        assertEquals(listOf(KeyEventType.KeyDown, KeyEventType.KeyUp), tileKeys)
        assertEquals(0, kept)
        tileKeys.clear()

        sleep.value = SleepState.Warning(15, 42)
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.player_sleep_warning, "0:42")).assertExists()

        compose.onNodeWithTag("tile").performKeyInput { pressKey(Key.DirectionRight) }
        // The key kept the TV awake and was consumed: neither its press nor its release reached the picture.
        assertEquals(1, kept)
        assertTrue(tileKeys.isEmpty())
    }

    @Test fun theCardGoesWhenTheWarningEnds() {
        show()
        sleep.value = SleepState.Warning(15, 42)
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.player_sleep_warning, "0:42")).assertExists()
        sleep.value = SleepState.Running(15, 900_000)
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithTextCount(text(R.string.player_sleep_warning, "0:42")) == 0)
    }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithTextCount(t: String): Int =
        onAllNodes(androidx.compose.ui.test.hasText(t)).fetchSemanticsNodes().size

    private class SleepRig(val test: TestScope) {
        val grid = GridRig(test, limit = 3)
        val hold = PreviewHold()
        val timer = SleepTimer(
            test.backgroundScope,
            onExpire = sleepExpiry(grid.playback) { grid.controller },
            elapsed = { test.testScheduler.currentTime },
            tickMs = 1_000,
        )
        val vm = MultiviewViewModel(
            grid.controller, { grid.channels[it] }, 1, ChannelScope.All, test.backgroundScope,
            sleepTimer = timer, previewHold = hold,
        )
        val exits = mutableListOf<MultiviewExit>()

        init {
            test.backgroundScope.launch { vm.exits.collect { exits += it } }
            vm.start()
            test.testScheduler.runCurrent()
            for (id in 2L..3L) {
                vm.onOk(null)
                vm.pick(grid.live(id))
                test.testScheduler.runCurrent()
            }
        }
    }

    @Test fun theViewModelTakesAKeyOnlyDuringTheWarning() = runTest {
        val r = SleepRig(this)
        assertFalse(r.vm.consumeSleepWarning())
        r.timer.start(15)
        advance(14 * 60_000L + 30_000L)
        assertTrue(r.timer.state.value is SleepState.Warning)
        assertTrue(r.vm.consumeSleepWarning())
        // Keeping watching started the same duration again.
        assertTrue(r.timer.state.value is SleepState.Running)
        assertFalse(r.vm.consumeSleepWarning())
        r.timer.cancel()
    }

    @Test fun expiryReleasesEveryTileForgetsTheGridAndGoesToTheGuide() = runTest {
        val r = SleepRig(this)
        assertEquals(3, r.grid.provider.openNow(r.grid.host))
        val stops = r.grid.events.count { it == "stop" }

        r.timer.start(15)
        advance(15 * 60_000L)

        assertEquals(stops + 1, r.grid.events.count { it == "stop" })
        assertEquals(0, r.grid.provider.openNow(r.grid.host))
        assertTrue(r.grid.factory.players.all { it.released })
        assertTrue(r.grid.controller.ui.value.tiles.isEmpty())
        // Forgotten, not resting: nothing comes back when the app next starts.
        assertFalse(r.grid.controller.ui.value.resting)
        assertEquals(listOf<MultiviewExit>(MultiviewExit.ToGuide), r.exits)
        // The guide keeps off its preview, as it does after the player's expiry.
        assertTrue(r.hold.consume())
        r.vm.entryStarted()
        runCurrent()
        assertTrue(r.grid.controller.ui.value.tiles.isEmpty())
        // The idle connections are cleared as well.
        assertTrue(r.grid.events.contains("evictTile"))
    }

    @Test fun expiryWithNoGridBuiltDoesNothingExtra() = runTest {
        var stops = 0
        var reads = 0
        val playback = object : io.github.loopholetv.player.Playback {
            override val player get() = error("not used")
            override val state = MutableStateFlow<io.github.loopholetv.player.PlaybackState>(io.github.loopholetv.player.PlaybackState.Idle)
            override fun play(channel: io.github.loopholetv.data.db.ChannelEntity) = Unit
            override fun stop() {
                stops++
            }
            override suspend fun endBuffer() = Unit
        }
        val expire = sleepExpiry(playback) {
            reads++
            null as MultiviewController?
        }
        expire()
        assertEquals(1, stops)
        // The optional accessor is read, and nothing is built to ask it.
        assertEquals(1, reads)
    }

    @Test fun theMenuClosesWhenTheWarningStarts() = runTest {
        val r = SleepRig(this)
        // The add tile's menu stays open whatever the pictures do meanwhile.
        r.vm.onOptions(null)
        runCurrent()
        assertTrue(r.vm.menu.value != null)
        r.timer.start(15)
        advance(13 * 60_000L)
        // Still more than a minute left: the menu stays.
        assertTrue(r.vm.menu.value != null)
        advance(90_000L)
        assertTrue(r.timer.state.value is SleepState.Warning)
        assertTrue(r.vm.menu.value == null)
        r.timer.cancel()
    }
}
