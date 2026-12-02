package io.github.loopholetv.ui.settings

import android.provider.Settings
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import io.github.loopholetv.R
import io.github.loopholetv.data.settings.AppSettings
import io.github.loopholetv.i18n.Texts
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.i18n.rememberTexts
import io.github.loopholetv.i18n.resolve
import io.github.loopholetv.record.REMINDER_LEAD_CHOICES
import io.github.loopholetv.record.storage.StorageKind
import io.github.loopholetv.ui.common.TypingField
import io.github.loopholetv.ui.common.TypingState
import io.github.loopholetv.ui.common.rememberTypingState
import io.github.loopholetv.ui.files.rememberTreePicker
import io.github.loopholetv.ui.theme.Tokens

/** Focus-return key of a Recordings row: the id of its label, never the (translated) text. */
private fun rowKey(@StringRes label: Int) = "rc:$label"

/** Settings → Recordings & reminders: where to record, the reminder and padding choices, and two permissions. */
@Composable
fun RecordingsPage(ui: SettingsUi, vm: SettingsViewModel, focusKey: String?, onFocusConsumed: () -> Unit) {
    val host = rememberChoiceHost()
    var message by remember { mutableStateOf<UiText?>(null) }
    val t = rememberTexts()
    val pickUsb = rememberTreePicker({ vm.setUsbTree(it.toString()) }, { message = UiText.Res(R.string.record_no_usb_picker) }, persist = true)
    LaunchedEffect(Unit) {
        focusSoon(host.requester(focusKey ?: rowKey(R.string.record_where)))
        onFocusConsumed()
    }
    ReadPermissionsOnResume(vm)
    LaunchedEffect(ui.options.recordStorage) { vm.refreshStorageInfo() }
    host.Effects()
    host.spec?.let { ChoiceList(it.title, it.options, it.onPick); return }

    val o = ui.options
    val typing = rememberTypingState()
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        WhereRow(host, ui, vm, t, pickUsb) { message = it }
        message?.let { Text(it.resolve(t), style = MaterialTheme.typography.bodyMedium, color = Tokens.Error) }
        when (o.recordStorage) {
            StorageKind.SMB -> SmbFormRows(o, vm, host, typing)
            StorageKind.NFS -> NfsFormRows(o, vm, host, typing)
            else -> Unit
        }
        ActionRow(
            stringResource(R.string.record_test),
            vm::testStorage,
            Modifier.focusRequester(host.requester(rowKey(R.string.record_test))),
            supporting = if (ui.storageTest.running) stringResource(R.string.record_testing) else ui.storageTest.text?.resolve(t),
            supportingIsError = ui.storageTest.failed,
        )
        ActionRow(stringResource(R.string.record_free), vm::refreshStorageInfo, trailing = freeSpaceText(t, ui.freeBytes))
        ReminderRows(ui, vm, host, t)
        PermissionRows(ui, t)
    }
}

@Composable
private fun WhereRow(host: ChoiceHost, ui: SettingsUi, vm: SettingsViewModel, t: Texts, pickUsb: () -> Unit, say: (UiText?) -> Unit) {
    val o = ui.options
    host.Row(
        stringResource(R.string.record_where),
        RC_WHERE_CHOICES,
        o.recordStorage,
        { storageKindText(t, it, ui.internalFreeBytes) },
        key = rowKey(R.string.record_where),
        supporting = stringResource(R.string.record_not_set_hint).takeIf { o.recordStorage == StorageKind.NONE },
    ) { kind ->
        say(null)
        if (kind == StorageKind.USB) pickUsb() else vm.setStorageKind(kind)
    }
}

/** Drafts are kept here and saved with "Save", so typing does not write the settings on every key. */
@Composable
private fun SmbFormRows(o: AppSettings, vm: SettingsViewModel, host: ChoiceHost, typing: TypingState) {
    var form by remember(o.smbHost, o.smbShare, o.smbFolder, o.smbUser, o.smbPassword, o.smbDomain) { mutableStateOf(o.smbForm()) }
    val fields = listOf<Triple<Int, String, (String) -> Unit>>(
        Triple(RC_SMB_FIELDS[0], form.host) { form = form.copy(host = it) },
        Triple(RC_SMB_FIELDS[1], form.share) { form = form.copy(share = it) },
        Triple(RC_SMB_FIELDS[2], form.folder) { form = form.copy(folder = it) },
        Triple(RC_SMB_FIELDS[3], form.user) { form = form.copy(user = it) },
        Triple(RC_SMB_FIELDS[4], form.password) { form = form.copy(password = it) },
        Triple(RC_SMB_FIELDS[5], form.domain) { form = form.copy(domain = it) },
    )
    fields.forEach { (label, value, change) ->
        FormField(label, value, change, host, typing, masked = label == RC_SMB_FIELDS[4]) { vm.saveSmb(form) }
    }
    SaveButton(typing) { vm.saveSmb(form) }
}

@Composable
private fun NfsFormRows(o: AppSettings, vm: SettingsViewModel, host: ChoiceHost, typing: TypingState) {
    var form by remember(o.nfsHost, o.nfsExport, o.nfsFolder) { mutableStateOf(o.nfsForm()) }
    FormField(RC_NFS_FIELDS[0], form.host, { form = form.copy(host = it) }, host, typing) { vm.saveNfs(form) }
    FormField(RC_NFS_FIELDS[1], form.export, { form = form.copy(export = it) }, host, typing) { vm.saveNfs(form) }
    FormField(RC_NFS_FIELDS[2], form.folder, { form = form.copy(folder = it) }, host, typing) { vm.saveNfs(form) }
    SaveButton(typing) { vm.saveNfs(form) }
}

private const val MAX_FIELD_LENGTH = 200

@Composable
private fun FormField(
    @StringRes label: Int,
    value: String,
    onChange: (String) -> Unit,
    host: ChoiceHost,
    typing: TypingState,
    masked: Boolean = false,
    onDone: () -> Unit,
) = TypingField(
    state = typing,
    label = stringResource(label),
    value = value,
    onChange = { onChange(it.take(MAX_FIELD_LENGTH)) },
    modifier = Modifier.focusRequester(host.requester(rowKey(label))),
    keyboardType = if (masked) KeyboardType.Password else KeyboardType.Text,
    masked = masked,
    onDone = onDone,
    ltr = true,
)

@Composable
private fun SaveButton(typing: TypingState, onSave: () -> Unit) {
    Spacer(Modifier.height(2.dp))
    PillButton(stringResource(R.string.common_save_action), onFocus = typing::stop, onClick = { typing.stop(); onSave() })
    Spacer(Modifier.height(2.dp))
}

@Composable
private fun ReminderRows(ui: SettingsUi, vm: SettingsViewModel, host: ChoiceHost, t: Texts) {
    val o = ui.options
    host.Row(stringResource(R.string.record_remind), REMINDER_LEAD_CHOICES, o.reminderLeadMin, { reminderLeadText(t, it) }, rowKey(R.string.record_remind)) { v ->
        vm.setOption { it.copy(reminderLeadMin = v) }
    }
    ToggleRow(
        stringResource(R.string.record_auto_switch),
        o.reminderAutoSwitch,
        { vm.setOption { it.copy(reminderAutoSwitch = !it.reminderAutoSwitch) } },
        Modifier.focusRequester(host.requester(rowKey(R.string.record_auto_switch))),
        supporting = stringResource(R.string.record_auto_switch_hint).takeIf { !ui.permissions.overlay },
    )
    host.Row(stringResource(R.string.record_pad_before), AppSettings.PAD_CHOICES, o.padBeforeMin, { padText(t, it) }, rowKey(R.string.record_pad_before)) { v ->
        vm.setOption { it.copy(padBeforeMin = v) }
    }
    host.Row(stringResource(R.string.record_pad_after), AppSettings.PAD_CHOICES, o.padAfterMin, { padText(t, it) }, rowKey(R.string.record_pad_after)) { v ->
        vm.setOption { it.copy(padAfterMin = v) }
    }
}

@Composable
private fun PermissionRows(ui: SettingsUi, t: Texts) {
    val context = LocalContext.current
    var message by remember { mutableStateOf<UiText?>(null) }
    ActionRow(
        stringResource(R.string.record_popups),
        { message = openScreen(context, Settings.ACTION_MANAGE_OVERLAY_PERMISSION) },
        trailing = allowedText(t, ui.permissions.overlay),
    )
    ActionRow(
        stringResource(R.string.record_standby),
        { message = openScreen(context, Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS) },
        trailing = allowedText(t, ui.permissions.batteryUnrestricted),
    )
    message?.let { Text(it.resolve(t), style = MaterialTheme.typography.bodyMedium, color = Tokens.Error) }
}
