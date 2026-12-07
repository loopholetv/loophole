package io.github.loopholetv.ui.multiview

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import android.view.KeyEvent
import org.robolectric.shadows.ShadowDialog
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.ui.player.QuickChoice
import io.github.loopholetv.ui.player.QuickEntry
import io.github.loopholetv.ui.player.QuickItem
import io.github.loopholetv.ui.player.QuickMenuUi
import io.github.loopholetv.ui.player.QuickPanel
import io.github.loopholetv.ui.theme.LoopholeTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The grid's menu is the quick menu's dialog: Back and Menu reach it as they do in the player. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-mdpi")
class MultiviewMenuDialogTest {
    @get:Rule val compose = createComposeRule()

    private var dismissed = 0
    private var panelsClosed = 0
    private var picked = mutableListOf<QuickItem>()

    private val entries = listOf(
        QuickEntry(QuickItem.REMOVE_PICTURE, UiText.Raw("Remove here"), null),
        QuickEntry(QuickItem.SLEEP, UiText.Raw("Sleep here"), null),
    )

    private fun show(panel: QuickPanel?) {
        val ui = QuickMenuUi(entries, QuickItem.REMOVE_PICTURE, panel)
        compose.setContent {
            LoopholeTheme {
                MultiviewMenu(
                    ui = ui,
                    onPick = { picked += it },
                    onChoice = { _, _ -> },
                    onClosePanel = { panelsClosed++ },
                    onDismiss = { dismissed++ },
                )
            }
        }
        compose.waitForIdle()
    }

    /** Back as the system sends it to the dialog's window. */
    private fun pressBackInDialog() {
        val dialog = ShadowDialog.getLatestDialog()
        compose.runOnUiThread {
            dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
            dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
        }
        compose.waitForIdle()
    }

    @Test fun menuKeyClosesTheMenu() {
        show(panel = null)
        val tile = compose.onNodeWithText("Remove here")
        tile.performKeyInput { pressKey(Key.Menu) }
        compose.waitForIdle()
        assertEquals(1, dismissed)
        assertEquals(0, panelsClosed)
        assertEquals(emptyList<QuickItem>(), picked)
    }

    @Test fun backClosesTheMenu() {
        show(panel = null)
        pressBackInDialog()
        compose.waitForIdle()
        assertEquals(1, dismissed)
        assertEquals(0, panelsClosed)
    }

    @Test fun backWithTheListOpenClosesTheListFirst() {
        show(panel = QuickPanel.Choices(QuickItem.SLEEP, listOf(QuickChoice("off", UiText.Raw("Off row"), true))))
        pressBackInDialog()
        compose.waitForIdle()
        assertEquals(1, panelsClosed)
        assertEquals(0, dismissed)
    }
}
