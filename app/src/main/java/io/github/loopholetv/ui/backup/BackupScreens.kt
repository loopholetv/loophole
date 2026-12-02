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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import io.github.loopholetv.LoopholeApp
import io.github.loopholetv.R
import io.github.loopholetv.backup.BackupFile
import io.github.loopholetv.backup.BackupRestored
import io.github.loopholetv.backup.BackupSaved
import io.github.loopholetv.backup.BackupSource
import io.github.loopholetv.backup.BackupTarget
import io.github.loopholetv.backup.MAX_BACKUP_PASSWORD
import io.github.loopholetv.data.parental.clearedForTv
import io.github.loopholetv.i18n.Texts
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.i18n.rememberTexts
import io.github.loopholetv.i18n.resolve
import io.github.loopholetv.ui.common.DialogCard
import io.github.loopholetv.ui.common.DialogTitle
import io.github.loopholetv.ui.common.RequestFocusOnOpen
import io.github.loopholetv.setup.discardFiles
import io.github.loopholetv.ui.files.BrowserRowItem
import io.github.loopholetv.ui.files.FileBrowser
import io.github.loopholetv.ui.files.rememberBackupFilePicker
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

/** Saving to Download needs the write permission before Android 10, until it has been given. */
internal fun downloadNeedsPermission(sdk: Int, granted: Boolean): Boolean = sdk <= 28 && !granted

/** "Protect with a password?": [onNoPassword] or [onAddPassword]; Back calls [onDismiss]. */
@Composable
internal fun ProtectDialog(onNoPassword: () -> Unit, onAddPassword: () -> Unit, onDismiss: () -> Unit) {
    ChoiceDialog(
        title = stringResource(R.string.backup_protect_title),
        options = listOf(stringResource(R.string.backup_no_password_action), stringResource(R.string.backup_add_password_action)),
        selected = 1,
        onPick = { if (it == 0) onNoPassword() else onAddPassword() },
        onDismiss = onDismiss,
        supporting = listOf(stringResource(R.string.backup_no_password_hint), null),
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
    val texts = rememberTexts()
    Box(Modifier.fillMaxSize().background(Tokens.Background).padding(horizontal = 58.dp, vertical = 36.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth(0.6f)) {
            Text(stringResource(R.string.backup_targets_title), style = MaterialTheme.typography.titleLarge, color = Tokens.OnBackground)
            LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (offerUsb) {
                    item("usb") {
                        BrowserRowItem(stringResource(R.string.files_usb_drive), stringResource(R.string.backup_usb_pick_detail), Modifier.focusRequester(first), onPickUsb)
                    }
                }
                items(targets, key = ::targetKey) { target ->
                    val mod = if (!offerUsb && target === targets.first()) Modifier.focusRequester(first) else Modifier
                    val detail = saveTargetDetail(texts, target)
                    BrowserRowItem(target.label.resolve(texts), detail, mod) { onChoose(target) }
                }
            }
        }
    }
}

/** A row's identity in the list: never the label, which changes with the language. */
private fun targetKey(target: BackupTarget): String = when (target) {
    is BackupTarget.UsbTree -> "usb:${target.uri}"
    BackupTarget.Downloads -> "downloads"
    is BackupTarget.Folder -> "folder:${target.dir.path}"
}

/** The line under a save destination: the Loophole folder shows its path and that an uninstall removes it. */
internal fun saveTargetDetail(t: Texts, target: BackupTarget): String? =
    (target as? BackupTarget.Folder)?.let { "${it.dir.path}\n${t.get(R.string.backup_folder_removed_note)}" }

/** A message with one OK button, in a dialog. */
@Composable
private fun MessageDialog(message: String, onOk: () -> Unit) {
    val ok = remember { FocusRequester() }
    RequestFocusOnOpen(ok)
    DialogCard(onDismiss = onOk, width = 560.dp) {
        Text(message, style = MaterialTheme.typography.bodyLarge, color = Tokens.OnBackground)
        PillButton(stringResource(R.string.common_ok_action), selected = false, containerColor = Tokens.Surface, modifier = Modifier.focusRequester(ok), onClick = onOk)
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
    var message by remember { mutableStateOf<UiText?>(null) }

    val writePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) flow.choose(BackupTarget.Downloads) else flow.downloadNotAllowed()
    }
    val pickUsb = rememberTreePicker(
        onPicked = { flow.choose(BackupTarget.UsbTree(it, UiText.Res(R.string.files_usb_drive))) },
        onNoPicker = { message = UiText.Res(R.string.backup_no_picker) },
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
                    title = stringResource(R.string.backup_choose_password_title),
                    label = stringResource(R.string.backup_password_label),
                    initial = "",
                    keyboardType = KeyboardType.Password,
                    onSave = { attempt++; flow.enterPassword(it) },
                    onDismiss = flow::close,
                    accept = { it.isNotEmpty() },
                    maxLength = MAX_BACKUP_PASSWORD,
                    masked = true,
                    error = s.error?.resolve(),
                )
            }
            is SaveStep.ConfirmPassword -> key(s) {
                TextEntryDialog(
                    title = stringResource(R.string.common_type_again),
                    label = stringResource(R.string.backup_password_label),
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
                message?.let { MessageDialog(it.resolve()) { message = null } }
            }
            SaveStep.Saving -> DialogCard(onDismiss = {}, width = 420.dp) { DialogTitle(stringResource(R.string.backup_saving)) }
            is SaveStep.Done -> MessageDialog(s.message.resolve(), flow::close)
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
            flow.picked {
                context.contentResolver.openInputStream(uri) ?: throw IOException("No stream") // not UI text
            }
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
                        title = stringResource(R.string.backup_pick_title),
                        extensions = setOf(BackupFile.EXTENSION),
                        emptyHint = UiText.Res(R.string.backup_browser_hint),
                        unreadableHint = UiText.Res(R.string.backup_browser_hint),
                    )
                } else {
                    // The system picker is showing; Back from this empty screen leaves.
                    BackHandler(onBack = flow::cancel)
                }
            }
            RestoreStep.Checking -> DialogCard(onDismiss = flow::cancel, width = 420.dp) { DialogTitle(stringResource(R.string.backup_checking)) }
            is RestoreStep.Password -> key(s, attempt) {
                TextEntryDialog(
                    title = stringResource(R.string.backup_password_title),
                    label = stringResource(R.string.backup_password_label),
                    initial = "",
                    keyboardType = KeyboardType.Password,
                    onSave = { attempt++; flow.password(it) },
                    onDismiss = flow::cancel,
                    accept = { it.isNotEmpty() },
                    maxLength = MAX_BACKUP_PASSWORD,
                    masked = true,
                    error = s.error?.resolve(),
                )
            }
            is RestoreStep.Confirm -> ChoiceDialog(
                title = stringResource(R.string.backup_confirm_title),
                options = listOf(stringResource(R.string.backup_restore_action), stringResource(R.string.common_cancel_action)),
                selected = 1,
                onPick = { if (it == 0) flow.confirm() else flow.cancel() },
                onDismiss = flow::cancel,
                note = s.body.resolve(),
            )
            RestoreStep.Restoring -> DialogCard(onDismiss = {}, width = 420.dp) { DialogTitle(stringResource(R.string.backup_restoring)) }
            is RestoreStep.Done -> MessageDialog(s.message.resolve()) { if (s.restored) onRestored() else flow.cancel() }
        }
    }
}
