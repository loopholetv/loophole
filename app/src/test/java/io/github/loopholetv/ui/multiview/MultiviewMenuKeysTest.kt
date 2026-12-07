package io.github.loopholetv.ui.multiview

import android.app.Application
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import io.github.loopholetv.data.db.ChannelScope
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.multiview.GridRig
import io.github.loopholetv.multiview.MultiviewUi
import io.github.loopholetv.multiview.TileSource
import io.github.loopholetv.multiview.TileStatus
import io.github.loopholetv.multiview.TileUi
import io.github.loopholetv.multiview.recordingInfo
import io.github.loopholetv.ui.theme.LoopholeTheme
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MultiviewMenuKeysTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val options = mutableListOf<Int?>()
    private val oks = mutableListOf<Int?>()
    private var playPauses = 0
    private var backs = 0

    private fun tile(i: Int) = TileUi(
        id = i, source = TileSource.Live(i.toLong(), 1), status = TileStatus.Playing,
        name = UiText.Raw("Channel $i"), hasSound = i == 1, recording = false,
    )

    private fun show() {
        val ui = MultiviewUi(listOf(tile(1), tile(2)), 0, 0, 4, null)
        compose.setContent {
            LoopholeTheme {
                MultiviewScreen(
                    ui = ui,
                    onFocus = {},
                    onOk = { oks += it },
                    onOptions = { options += it },
                    onBack = { backs++ },
                    onPlayPause = { playPauses++ },
                )
            }
        }
        compose.waitForIdle()
    }

    private fun press(key: Key) {
        compose.onNodeWithTag(MULTIVIEW_ROOT_TAG).requestFocus()
        compose.onNodeWithTag(MULTIVIEW_ROOT_TAG).performKeyInput { pressKey(key) }
        compose.waitForIdle()
    }

    @Test fun holdOkAndMenuOpenIt() {
        show()
        compose.onNodeWithTag(MULTIVIEW_ROOT_TAG).requestFocus()
        // Held: the first key-down, then the auto-repeat that Android sends while it stays down.
        compose.runOnUiThread {
            val root = compose.activity.window.decorView
            val t = android.os.SystemClock.uptimeMillis()
            root.dispatchKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, 0))
            root.dispatchKeyEvent(KeyEvent(t, t + 600, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, 1))
            root.dispatchKeyEvent(KeyEvent(t, t + 700, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER, 0))
        }
        compose.waitForIdle()
        assertEquals(listOf<Int?>(0), options)
        assertTrue("a held OK is not a short OK", oks.isEmpty())
        press(Key.Menu)
        assertEquals(listOf<Int?>(0, 0), options)
    }

    @Test fun shortOkIsFullScreen() {
        show()
        press(Key.Enter)
        assertEquals(listOf<Int?>(0), oks)
        assertTrue(options.isEmpty())
    }

    @Test fun playPauseKeyReachesTheScreenModel() {
        show()
        press(Key.MediaPlayPause)
        assertEquals(1, playPauses)
    }

    @Test fun playPauseKeyTogglesOnlyAFocusedRecordingPicture() = runTest {
        val r = rig()
        r.grid.enter(1)
        r.grid.addRecording(5, recordingInfo())
        val recording = r.grid.factory.players.last()
        r.grid.controller.focus(1)
        r.vm.onPlayPause()
        assertEquals(listOf(true), recording.pauseCalls)
        r.vm.onPlayPause()
        assertEquals(listOf(true, false), recording.pauseCalls)
    }

    @Test fun playPauseKeyDoesNothingOnALivePicture() = runTest {
        val r = rig()
        r.grid.enter(2)
        val live = r.grid.factory.players
        r.grid.controller.focus(0)
        r.vm.onPlayPause()
        assertTrue(live.all { it.pauseCalls.isEmpty() })
    }

    @Test fun backWithTheMenuOpenClosesOnlyTheMenu() = runTest {
        val r = rig()
        r.grid.enter(2)
        r.vm.onOptions(0)
        testScheduler.runCurrent()
        assertTrue(r.vm.menu.value != null)
        r.vm.onBack()
        testScheduler.runCurrent()
        assertTrue(r.vm.menu.value == null)
    }

    private class VmRig(val grid: GridRig, val vm: MultiviewViewModel)

    private fun kotlinx.coroutines.test.TestScope.rig(): VmRig {
        val grid = GridRig(this)
        val vm = MultiviewViewModel(
            grid = grid.controller,
            channelOf = { grid.channels[it] },
            enteringChannelId = 1,
            scope = ChannelScope.All,
            viewScope = backgroundScope,
        )
        return VmRig(grid, vm)
    }
}
