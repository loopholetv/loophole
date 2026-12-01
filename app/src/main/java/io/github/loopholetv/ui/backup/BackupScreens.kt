package io.github.loopholetv.ui.backup

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import io.github.loopholetv.LoopholeApp
import io.github.loopholetv.backup.BackupFile
import io.github.loopholetv.backup.BackupRestored
import io.github.loopholetv.backup.BackupSaved
import io.github.loopholetv.backup.BackupSource
import io.github.loopholetv.backup.BackupTarget
import io.github.loopholetv.backup.MAX_BACKUP_PASSWORD
import io.github.loopholetv.data.parental.clearedForTv
import io.github.loopholetv.ui.common.DialogCard
import io.github.loopholetv.ui.common.DialogTitle
import io.github.loopholetv.ui.common.RequestFocusOnOpen
import io.github.loopholetv.setup.discardFiles
import io.github.loopholetv.ui.files.BrowserRowItem
import io.github.loopholetv.ui.files.FileBrowser
import io.github.loopholetv.ui.files.rememberBackupFilePicker
import io.github.loopholetv.ui.files.USB_DRIVE
import io.github.loopholetv.ui.files.rememberTreePicker
import io.github.loopholetv.ui.manage.ChoiceDialog
import io.github.loopholetv.ui.manage.TextEntryDialog
import io.github.loopholetv.ui.onboarding.PillButton
import io.github.loopholetv.ui.parental.LocalPinPrompter
import io.github.loopholetv.ui.theme.Tokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.FileInputStream
import java.io.IOException

private const val PROTECT_TITLE = "Protect with a password?"
private const val NO_PASSWORD = "No password"
private const val NO_PASSWORD_HINT = "Without a password, anyone with the file can read your playlist logins."
private const val ADD_PASSWORD = "Add a password"
private const val CHOOSE_PASSWORD = "Choose a password"
private const val TYPE_AGAIN = "Type it again"
private const val PASSWORD_LABEL = "Password"
private const val TARGETS_TITLE = "Save the backup to"
private const val USB_PICK_DETAIL = "Choose a folder on the drive"
private const val SAVING = "Saving the backup…"
private const val PICK_TITLE = "Choose a backup"

/** Shown in the restore browser when nothing is listed: scoped storage can hide files written elsewhere. */
internal const val RESTORE_BROWSER_HINT = "Can't see your backup? Use Restore backup on the phone page."
internal const val FOLDER_REMOVED_NOTE = "Removed if Loophole is uninstalled"
private const val PASSWORD_TITLE = "Backup password"
private const val CONFIRM_TITLE = "Restore this backup?"
private const val RESTORE = "Restore"
private const val CANCEL = "Cancel"
private const val CHECKING = "Reading the backup…"
private const val RESTORING = "Restoring the backup…"
private const val NO_PICKER = "This TV can't pick a USB drive."

/** Saving to Download needs the write permission before Android 10, until it has been given. */
internal fun downloadNeedsPermission(sdk: Int, granted: Boolean): Boolean = sdk <= 28 && !granted

/** "Protect with a password?": [onNoPassword] or [onAddPassword]; Back calls [onDismiss]. */
@Composable
internal fun ProtectDialog(onNoPassword: () -> Unit, onAddPassword: () -> Unit, onDismiss: () -> Unit) {
    ChoiceDialog(
        title = PROTECT_TITLE,
        options = listOf(NO_PASSWORD, ADD_PASSWORD),
        selected = 1,
        onPick = { if (it == 0) onNoPassword() else onAddPassword() },
        onDismiss = onDismiss,
        supporting = listOf(NO_PASSWORD_HINT, null),
    )
}

/**
 * Where to put the backup: each of [targets] (a stored USB drive first, then Download and the
 * Loophole folder, which shows its path), and, when a drive can be picked and none is stored, a
 * "USB drive" row that calls [onPickUsb].
 */
@Composable
internal fun SaveTargetsList(
    targets: List<BackupTarget>,
    usbPickable: Boolean,
    onChoose: (BackupTarget) -> Unit,
    onPickUsb: () -> Unit,
    onCancel: () -> Unit,
) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    BackHandler(onBack = onCancel)
    val offerUsb = usbPickable && targets.none { it is BackupTarget.UsbTree }
    Box(Modifier.fillMaxSize().background(Tokens.Background).padding(horizontal = 58.dp, vertical = 36.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth(0.6f)) {
            Text(TARGETS_TITLE, style = MaterialTheme.typography.titleLarge, color = Tokens.OnBackground)
            LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (offerUsb) {
                    item("usb") { BrowserRowItem(USB_DRIVE, USB_PICK_DETAIL, Modifier.focusRequester(first), onPickUsb) }
                }
                items(targets, key = { it.label }) { target ->
                    val mod = if (!offerUsb && target === targets.first()) Modifier.focusRequester(first) else Modifier
                    val detail = saveTargetDetail(target)
                    BrowserRowItem(target.label, detail, mod) { onChoose(target) }
                }
            }
        }
    }
}

/** The line under a save destination: the Loophole folder shows its path and that an uninstall removes it. */
internal fun saveTargetDetail(target: BackupTarget): String? =
    (target as? BackupTarget.Folder)?.let { "${it.dir.path}\n$FOLDER_REMOVED_NOTE" }

/** A message with one OK button, in a dialog. */
@Composable
private fun MessageDialog(message: String, onOk: () -> Unit) {
    val ok = remember { FocusRequester() }
    RequestFocusOnOpen(ok)
    DialogCard(onDismiss = onOk, width = 560.dp) {
        Text(message, style = MaterialTheme.typography.bodyLarge, color = Tokens.OnBackground)
        PillButton("OK", selected = false, containerColor = Tokens.Surface, modifier = Modifier.focusRequester(ok), onClick = onOk)
    }
}

/**
 * Saving this TV's setup to a file: the PIN, an optional password, then where to save it. Done and
 * Back leave through [onClose].
 */
@Composable
fun BackupRoute(onClose: () -> Unit) {
    val context = LocalContext.current
    val container = remember(context) { (context.applicationContext as LoopholeApp).container }
    val prompter = LocalPinPrompter.current
    val scope = rememberCoroutineScope()
    // Read off the main thread before the first screen that needs them.
    var places by remember { mutableStateOf<Pair<List<BackupTarget>, Boolean>?>(null) }
    val flow = remember {
        SaveBackupFlow(
            write = { target, password ->
                // The proof is made now, for this write only: a TV that has locked since saves nothing.
                val cleared = container.parentalLock.clearedForTv() ?: return@SaveBackupFlow BackupSaved.Failed(null)
                container.backupService.write(target, password, cleared)
            },
            targets = { places?.first.orEmpty() },
            usbPickable = { places?.second == true },
            scope = scope,
        )
    }
    LaunchedEffect(flow) {
        places = withContext(Dispatchers.IO) {
            container.backupTargets.saveTargets(container.settingsStore.current().usbTreeUri) to
                container.backupTargets.usbPickable()
        }
        flow.pinResult(prompter.ask())
    }
    val closed by flow.closed.collectAsStateWithLifecycle()
    LaunchedEffect(closed) { if (closed) onClose() }
    val step by flow.step.collectAsStateWithLifecycle()
    var attempt by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf<String?>(null) }

    val writePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) flow.choose(BackupTarget.Downloads) else flow.downloadNotAllowed()
    }
    val pickUsb = rememberTreePicker(
        onPicked = { flow.choose(BackupTarget.UsbTree(it, USB_DRIVE)) },
        onNoPicker = { message = NO_PICKER },
        persist = false,
    )
    val choose: (BackupTarget) -> Unit = { target ->
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED
        if (target == BackupTarget.Downloads && downloadNeedsPermission(Build.VERSION.SDK_INT, granted)) {
            writePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            flow.choose(target)
        }
    }

    Box(Modifier.fillMaxSize().background(Tokens.Background)) {
        when (val s = step) {
            SaveStep.AskPin -> Unit
            SaveStep.AskProtect -> ProtectDialog(flow::noPassword, flow::addPassword, flow::close)
            is SaveStep.EnterPassword -> key(s, attempt) {
                TextEntryDialog(
                    title = CHOOSE_PASSWORD,
                    label = PASSWORD_LABEL,
                    initial = "",
                    keyboardType = KeyboardType.Password,
                    onSave = { attempt++; flow.enterPassword(it) },
                    onDismiss = flow::close,
                    accept = { it.isNotEmpty() },
                    maxLength = MAX_BACKUP_PASSWORD,
                    masked = true,
                    error = s.error,
                )
            }
            is SaveStep.ConfirmPassword -> key(s) {
                TextEntryDialog(
                    title = TYPE_AGAIN,
                    label = PASSWORD_LABEL,
                    initial = "",
                    keyboardType = KeyboardType.Password,
                    onSave = flow::confirmPassword,
                    onDismiss = flow::close,
                    accept = { it.isNotEmpty() },
                    maxLength = MAX_BACKUP_PASSWORD,
                    masked = true,
                )
            }
            is SaveStep.ChooseTarget -> {
                SaveTargetsList(s.targets, s.usbPickable, choose, pickUsb, flow::close)
                message?.let { MessageDialog(it) { message = null } }
            }
            SaveStep.Saving -> DialogCard(onDismiss = {}, width = 420.dp) { DialogTitle(SAVING) }
            is SaveStep.Done -> MessageDialog(s.message, flow::close)
        }
    }
}

/**
 * Restoring a backup on this TV: choose the file, its password if it has one, the PIN, then a
 * confirmation. Back and Cancel leave through [onClose]; OK after a restore goes to [onRestored].
 */
@Composable
fun RestoreRoute(onClose: () -> Unit, onRestored: () -> Unit) {
    val context = LocalContext.current
    val container = remember(context) { (context.applicationContext as LoopholeApp).container }
    val prompter = LocalPinPrompter.current
    val scope = rememberCoroutineScope()
    val flow = remember {
        RestoreBackupFlow(
            inspect = container.backupService::inspect,
            read = container.backupService::read,
            restore = { contents ->
                // The proof is made now, for this restore only: a TV that has locked since replaces nothing.
                val cleared = container.parentalLock.clearedForTv()
                if (cleared == null) {
                    contents.bundle.discardFiles()
                    BackupRestored.Failed
                } else {
                    container.backupService.restore(contents, cleared)
                }
            },
            askPin = { prompter.ask() },
            zone = java.time.ZoneId::systemDefault,
            scope = scope,
        )
    }
    var browsing by rememberSaveable { mutableStateOf(false) }
    val choose = rememberBackupFilePicker(
        onPicked = { uri ->
            flow.picked { context.contentResolver.openInputStream(uri) ?: throw IOException("No stream") }
        },
        onUnavailable = { browsing = true },
        onCancelled = flow::cancel,
    )
    var started by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!started) {
            started = true
            choose()
        }
    }
    val closed by flow.closed.collectAsStateWithLifecycle()
    LaunchedEffect(closed) { if (closed) onClose() }
    val step by flow.step.collectAsStateWithLifecycle()
    var attempt by remember { mutableIntStateOf(0) }

    Box(Modifier.fillMaxSize().background(Tokens.Background)) {
        when (val s = step) {
            RestoreStep.Pick -> {
                if (browsing) {
                    FileBrowser(
                        onPick = { path -> flow.picked { FileInputStream(path) } },
                        onCancel = flow::cancel,
                        title = PICK_TITLE,
                        extensions = setOf(BackupFile.EXTENSION),
                        emptyHint = RESTORE_BROWSER_HINT,
                        unreadableHint = RESTORE_BROWSER_HINT,
                    )
                } else {
                    // The system picker is showing; Back from this empty screen leaves.
                    BackHandler(onBack = flow::cancel)
                }
            }
            RestoreStep.Checking -> DialogCard(onDismiss = flow::cancel, width = 420.dp) { DialogTitle(CHECKING) }
            is RestoreStep.Password -> key(s, attempt) {
                TextEntryDialog(
                    title = PASSWORD_TITLE,
                    label = PASSWORD_LABEL,
                    initial = "",
                    keyboardType = KeyboardType.Password,
                    onSave = { attempt++; flow.password(it) },
                    onDismiss = flow::cancel,
                    accept = { it.isNotEmpty() },
                    maxLength = MAX_BACKUP_PASSWORD,
                    masked = true,
                    error = s.error,
                )
            }
            is RestoreStep.Confirm -> ChoiceDialog(
                title = CONFIRM_TITLE,
                options = listOf(RESTORE, CANCEL),
                selected = 1,
                onPick = { if (it == 0) flow.confirm() else flow.cancel() },
                onDismiss = flow::cancel,
                note = s.body,
            )
            RestoreStep.Restoring -> DialogCard(onDismiss = {}, width = 420.dp) { DialogTitle(RESTORING) }
            is RestoreStep.Done -> MessageDialog(s.message) { if (s.restored) onRestored() else flow.cancel() }
        }
    }
}
