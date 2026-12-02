package io.github.loopholetv.ui.backup

import io.github.loopholetv.i18n.UiText
import android.net.Uri
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.loopholetv.backup.BackupTarget
import io.github.loopholetv.data.settings.AppSettings
import io.github.loopholetv.ui.manage.TextEntryDialog
import io.github.loopholetv.ui.settings.SystemRows
import androidx.compose.ui.text.input.KeyboardType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import io.github.loopholetv.R
import io.github.loopholetv.i18n.EnglishTexts

@RunWith(AndroidJUnit4::class)
class BackupScreensTest {
    @get:Rule val compose = createComposeRule()

    private val folder = BackupTarget.Folder(File("/storage/emulated/0/Android/data/app/files"))

    @Test fun generalPageHasSystemRowsInOrder() {
        var backUp = 0
        var restore = 0
        compose.setContent {
            SystemRows(
                options = AppSettings(),
                needsOverlay = false,
                onToggleOpenOnBoot = {},
                onToggleOpenOnWake = {},
                onBackUp = { backUp++ },
                onRestore = { restore++ },
            )
        }
        val labels = listOf("Open when the TV starts", "Open when the TV wakes", "Back up to a file", "Restore from a file")
        val tops = labels.map { compose.onNodeWithText(it).apply { assertIsDisplayed() }.fetchSemanticsNode().boundsInRoot.top }
        assertEquals(tops.sorted(), tops)
        compose.onNodeWithText("Back up to a file").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithText("Restore from a file").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(1, backUp)
        assertEquals(1, restore)
    }

    @Test fun askProtectShowsBothChoices() {
        compose.setContent { ProtectDialog(onNoPassword = {}, onAddPassword = {}, onDismiss = {}) }
        compose.onNodeWithText("Protect with a password?").assertIsDisplayed()
        compose.onNodeWithText("No password").assertIsDisplayed()
        compose.onNodeWithText("Add a password").assertIsDisplayed()
        compose.onNodeWithText("Without a password, anyone with the file can read your playlist logins.").assertIsDisplayed()
    }

    @Test fun passwordEntryIsMasked() {
        compose.setContent {
            TextEntryDialog(
                title = "Choose a password", label = "Password", initial = "hunter22",
                keyboardType = KeyboardType.Text, onSave = {}, onDismiss = {}, masked = true,
            )
        }
        compose.onNodeWithText("Choose a password").assertIsDisplayed()
        // A password transformation marks the field as a password field, so its text is drawn as dots.
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password)).assertIsDisplayed()
    }

    /** What "Save" hands over after the state is saved and restored (the dialog's real value). */
    private fun savedAfterRestoration(masked: Boolean, typed: String): String? {
        val tester = StateRestorationTester(compose)
        var saved: String? = null
        // The first composition starts with [typed]; the one after restoration starts empty, so
        // only state that was saved can bring the text back.
        var first = true
        tester.setContent {
            val initial = if (first) typed else ""
            first = false
            TextEntryDialog(
                title = "Entry", label = "Value", initial = initial,
                keyboardType = KeyboardType.Text, onSave = { saved = it }, onDismiss = {}, masked = masked,
            )
        }
        tester.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        compose.onNodeWithText("Save").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        return saved
    }

    @Test fun maskedEntryDoesNotSurviveStateRestoration() {
        assertEquals("", savedAfterRestoration(masked = true, typed = "hunter22"))
    }

    @Test fun plainEntrySurvivesStateRestoration() {
        assertEquals("Lounge", savedAfterRestoration(masked = false, typed = "Lounge"))
    }

    @Test fun plainEntryShowsTheText() {
        compose.setContent {
            TextEntryDialog(
                title = "TV name", label = "TV name", initial = "Lounge",
                keyboardType = KeyboardType.Text, onSave = {}, onDismiss = {},
            )
        }
        compose.onNodeWithText("Lounge").assertIsDisplayed()
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password)).assertCountEquals(0)
    }

    @Test fun targetsListShowsLabels() {
        compose.setContent {
            SaveTargetsList(
                targets = listOf(BackupTarget.Downloads, folder),
                usbPickable = false,
                onChoose = {}, onPickUsb = {}, onCancel = {},
            )
        }
        compose.onNodeWithText("Save the backup to").assertIsDisplayed()
        compose.onNodeWithText("Download").assertIsDisplayed()
        compose.onNodeWithText("Loophole folder").assertIsDisplayed()
        compose.onNodeWithText(folder.dir.path, substring = true).assertIsDisplayed()
        compose.onNodeWithText("Removed if Loophole is uninstalled", substring = true).assertIsDisplayed()
        compose.onAllNodesWithText("USB drive").assertCountEquals(0)
    }

    @Test fun usbRowOffersAPickerWhenNoDriveIsStored() {
        var picked = 0
        compose.setContent {
            SaveTargetsList(
                targets = listOf(BackupTarget.Downloads, folder),
                usbPickable = true,
                onChoose = {}, onPickUsb = { picked++ }, onCancel = {},
            )
        }
        compose.onNodeWithText("Choose a folder on the drive").assertIsDisplayed()
        compose.onNodeWithText("USB drive").performClick()
        assertEquals(1, picked)
    }

    @Test fun storedDriveShowsItsNameAndIsChosen() {
        var chosen: BackupTarget? = null
        val usb = BackupTarget.UsbTree(Uri.parse("content://tree/1"), UiText.Raw("Kingston"))
        compose.setContent {
            SaveTargetsList(
                targets = listOf(usb, BackupTarget.Downloads, folder),
                usbPickable = true,
                onChoose = { chosen = it }, onPickUsb = {}, onCancel = {},
            )
        }
        compose.onAllNodesWithText("USB drive").assertCountEquals(0)
        compose.onNodeWithText("Kingston").performClick()
        assertEquals(usb, chosen)
    }

    @Test fun onlyTheLoopholeFolderWarnsAboutUninstall() {
        assertEquals("${folder.dir.path}\nRemoved if Loophole is uninstalled", saveTargetDetail(EnglishTexts, folder))
        assertEquals(null, saveTargetDetail(EnglishTexts, BackupTarget.Downloads))
        assertEquals(null, saveTargetDetail(EnglishTexts, BackupTarget.UsbTree(Uri.parse("content://tree/1"), UiText.Raw("Kingston"))))
    }

    @Test fun restoreBrowserPointsToThePhonePage() {
        assertEquals("Can't see your backup? Use Restore backup on the phone page.", EnglishTexts.get(R.string.backup_browser_hint))
    }
}

class DownloadPermissionTest {
    @org.junit.Test fun onlyOlderAndroidWithoutTheGrantNeedsToAsk() {
        assertTrue(downloadNeedsPermission(28, granted = false))
        assertFalse(downloadNeedsPermission(28, granted = true))
        assertFalse(downloadNeedsPermission(29, granted = false))
    }
}
