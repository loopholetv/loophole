package io.github.loopholetv.ui.settings

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.loopholetv.R
import io.github.loopholetv.data.settings.GuideAction
import io.github.loopholetv.data.settings.PlayerAction
import io.github.loopholetv.data.settings.keyName
import io.github.loopholetv.i18n.Texts
import io.github.loopholetv.i18n.rememberTexts
import kotlinx.coroutines.delay
import java.text.Collator

private const val ADD_KEY = "rb:add"
private const val REJECTED_MS = 2_000L

/** Focus-return key of a Remote control row: the id of its label, never the (translated) text. */
internal fun remoteRowKey(@StringRes label: Int) = "rc:$label"

private fun bindingKey(code: Int) = "rb:$code"

/** Remote control: the catch-up switches, then the button lists and "Reset buttons". */
@Composable
fun RemotePage(ui: SettingsUi, vm: SettingsViewModel, focusKey: String?, onFocusConsumed: () -> Unit, onOpen: (BindingContext) -> Unit) {
    val host = rememberChoiceHost()
    val asking by vm.resetPrompt.collectAsStateWithLifecycle()
    var wasAsking by remember { mutableStateOf(false) }
    LaunchedEffect(asking) {
        if (asking) {
            wasAsking = true
        } else {
            focusSoon(host.requester(if (wasAsking) remoteRowKey(R.string.settings_remote_reset) else focusKey ?: remoteRowKey(R.string.settings_remote_media_keys)))
            wasAsking = false
            onFocusConsumed()
        }
    }
    BackHandler(enabled = asking) { vm.cancelResetBindings() }
    // Leaving the page (or closing the panel) never leaves the question waiting.
    DisposableEffect(Unit) { onDispose { vm.cancelResetBindings() } }

    if (asking) {
        Confirm(stringResource(R.string.settings_remote_reset_prompt), stringResource(R.string.settings_remote_reset_action), onAction = vm::confirmResetBindings, onCancel = vm::cancelResetBindings)
        return
    }

    val r = ui.options.remote
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        fun key(@StringRes label: Int) = Modifier.focusRequester(host.requester(remoteRowKey(label)))
        val mediaKeys = R.string.settings_remote_media_keys
        val rwLive = R.string.settings_remote_rw_live
        val leftRight = R.string.settings_remote_left_right
        val leftLive = R.string.settings_remote_left_live
        val reset = R.string.settings_remote_reset
        ToggleRow(stringResource(mediaKeys), r.mediaKeysSeek, { vm.setRemote { it.copy(mediaKeysSeek = !it.mediaKeysSeek) } }, key(mediaKeys))
        ToggleRow(stringResource(rwLive), r.rwRewindsLive, { vm.setRemote { it.copy(rwRewindsLive = !it.rwRewindsLive) } }, key(rwLive))
        ToggleRow(stringResource(leftRight), r.leftRightSeek, { vm.setRemote { it.copy(leftRightSeek = !it.leftRightSeek) } }, key(leftRight))
        ToggleRow(stringResource(leftLive), r.leftRewindsLive, { vm.setRemote { it.copy(leftRewindsLive = !it.leftRewindsLive) } }, key(leftLive))
        BindingContext.entries.forEach { c -> ActionRow(stringResource(c.titleRes), { onOpen(c) }, key(c.titleRes)) }
        ActionRow(stringResource(reset), vm::requestResetBindings, key(reset))
    }
}

/** One row per button of [context], sorted by button name, after "Add a button". */
@Composable
fun RemoteButtonsPage(context: BindingContext, ui: SettingsUi, vm: SettingsViewModel, focusKey: String?, onFocusConsumed: () -> Unit) {
    val host = rememberChoiceHost()
    val t = rememberTexts()
    var capturing by remember { mutableStateOf(false) }
    var rejected by remember { mutableStateOf(false) }
    var rejectedCount by remember { mutableIntStateOf(0) }
    var started by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        focusSoon(host.requester(focusKey ?: ADD_KEY))
        onFocusConsumed()
        started = true
    }
    // The capture view is gone after a cancel: put focus back on "Add a button".
    LaunchedEffect(capturing) {
        if (!capturing && started) focusSoon(host.requester(ADD_KEY))
    }
    LaunchedEffect(rejectedCount) {
        if (rejectedCount == 0) return@LaunchedEffect
        rejected = true
        delay(REJECTED_MS)
        rejected = false
    }
    host.Effects()
    BackHandler(enabled = capturing) { capturing = false }
    host.spec?.let { ChoiceList(it.title, it.options, it.onPick); return }

    if (capturing) {
        KeyCaptureDialog(
            onKey = { code ->
                if (vm.captureKey(context, code)) {
                    capturing = false
                    rejected = false
                    host.open(ADD_KEY, host.actionSpec(t, context, code, ui, vm, newKey = true))
                } else {
                    rejectedCount++
                }
            },
            onCancel = { capturing = false; rejected = false },
            message = if (rejected) stringResource(R.string.settings_capture_rejected) else null,
        )
        return
    }

    val b = ui.options.remote.bindings
    val rows: List<Pair<Int, String>> = when (context) {
        BindingContext.PLAYER -> b.player.map { (code, a) -> code to bindingRowText(t, code, a) }
        BindingContext.GUIDE -> b.guide.map { (code, a) -> code to bindingRowText(t, code, a) }
    }.sortedWith(compareBy<Pair<Int, String>, String>(Collator.getInstance(t.locale)) { keyName(t, it.first) }.thenBy { it.first })
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        ActionRow(stringResource(R.string.settings_remote_add), { capturing = true }, Modifier.focusRequester(host.requester(ADD_KEY)))
        rows.forEach { (code, text) ->
            ActionRow(
                text,
                { host.open(bindingKey(code), host.actionSpec(t, context, code, ui, vm)) },
                Modifier.focusRequester(host.requester(bindingKey(code))),
            )
        }
    }
}

/**
 * The list of actions for button [code]; the current one (if any) is ticked. Picking applies it and
 * closes the list; for a [newKey] focus then goes to its new row.
 */
private fun ChoiceHost.actionSpec(t: Texts, context: BindingContext, code: Int, ui: SettingsUi, vm: SettingsViewModel, newKey: Boolean = false): ChoiceSpec {
    val b = ui.options.remote.bindings
    return when (context) {
        BindingContext.PLAYER -> {
            val current = b.player(code)
            ChoiceSpec(keyName(t, code), PlayerAction.entries.map { t.get(it.labelRes) to (it == current) }) { i ->
                val action = PlayerAction.entries[i]
                vm.setBinding(code, action)
                if (newKey && action != PlayerAction.NONE) returnTo(bindingKey(code))
                close()
            }
        }
        BindingContext.GUIDE -> {
            val current = b.guide(code)
            ChoiceSpec(keyName(t, code), GuideAction.entries.map { t.get(it.labelRes) to (it == current) }) { i ->
                val action = GuideAction.entries[i]
                vm.setBinding(code, action)
                if (newKey && action != GuideAction.NONE) returnTo(bindingKey(code))
                close()
            }
        }
    }
}
