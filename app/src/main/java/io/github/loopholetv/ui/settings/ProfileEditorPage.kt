package io.github.loopholetv.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import io.github.loopholetv.R
import io.github.loopholetv.data.profile.ProfileId
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.i18n.resolve
import io.github.loopholetv.ui.common.rememberTypingState
import io.github.loopholetv.ui.parental.LocalPinPrompter
import io.github.loopholetv.ui.parental.PinPurpose
import io.github.loopholetv.ui.profile.ProfileAvatar
import io.github.loopholetv.ui.profile.ProfileColours
import io.github.loopholetv.ui.theme.Tokens
import kotlinx.coroutines.launch

/**
 * The page of one profile: rename, colour, the Kids switch and delete. The page asks the PIN whenever one exists, from
 * any profile (see [needsPin]); it is never reached from a Kids profile. [onGone] runs when the profile no longer
 * exists (deleted here or on another TV); [onBack] returns to the list, to the row to focus there.
 */
@Composable
fun ProfileEditorPage(
    id: ProfileId,
    vm: ProfilesViewModel,
    focusKey: String?,
    onFocusConsumed: () -> Unit,
    onBack: (String?) -> Unit,
) {
    val ui by vm.state.collectAsStateWithLifecycle()
    val row = ui.rows.firstOrNull { it.id == id }
    LaunchedEffect(ui.loaded, row == null) {
        if (ui.loaded && row == null) onBack(ADD_PROFILE_KEY)
    }
    if (row == null) return
    val host = rememberChoiceHost()
    val scope = rememberCoroutineScope()
    val prompter = LocalPinPrompter.current
    var renaming by rememberSaveable { mutableStateOf(false) }
    var confirming by rememberSaveable { mutableStateOf(false) }
    var notice by remember { mutableStateOf<UiText?>(null) }
    LaunchedEffect(Unit) {
        focusSoon(host.requester(focusKey ?: RENAME_PROFILE_KEY))
        onFocusConsumed()
    }
    BackHandler(enabled = renaming && host.spec == null) { renaming = false; host.returnTo(RENAME_PROFILE_KEY) }
    BackHandler(enabled = confirming) { confirming = false; host.returnTo(DELETE_PROFILE_KEY) }
    host.Effects()
    if (confirming) {
        Confirm(
            text = stringResource(R.string.profile_delete_confirm, row.shownName()),
            action = stringResource(R.string.common_delete_action),
            onAction = {
                scope.launch {
                    confirming = false
                    notice = vm.delete(id)
                }
            },
            onCancel = { confirming = false; host.returnTo(DELETE_PROFILE_KEY) },
        )
        return
    }
    if (renaming) {
        host.spec?.let { ChoiceList(it.title, it.options, it.onPick); return }
        RenameForm(row, vm) { renaming = false; host.returnTo(RENAME_PROFILE_KEY) }
        return
    }
    host.spec?.let { ChoiceList(it.title, it.options, it.onPick); return }
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        ProfileAvatar(ProfileColours.of(row.colour), row.name ?: stringResource(R.string.profile_main_name), 56.dp, Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        ActionRow(
            stringResource(R.string.manage_rename_action),
            onClick = { notice = null; renaming = true },
            modifier = Modifier.focusRequester(host.requester(RENAME_PROFILE_KEY)),
            supporting = row.shownName(),
            supportingByContent = true,
        )
        ColourRow(host, row.colour) { c -> scope.launch { vm.recolour(id, c) } }
        ToggleRow(
            stringResource(R.string.profile_kids_label),
            row.kids,
            onToggle = {
                scope.launch {
                    notice = null
                    when {
                        // The last profile that is not Kids is refused before anything is asked: no PIN pad, no PIN made.
                        !row.kids && row.isLastNonKids -> notice = UiText.Res(R.string.profile_kids_last_nonkids_value)
                        // Turning Kids off needs nothing more: the page itself was opened with the PIN.
                        row.kids -> notice = vm.setKids(id, false)
                        // Kids is for a PIN: with none, the set-PIN pad opens first and Kids turns on only once it succeeds.
                        !ui.hasPin -> if (prompter.ask(PinPurpose.SET)) notice = vm.setKids(id, true)
                        else -> notice = vm.setKids(id, true)
                    }
                }
            },
            modifier = Modifier.focusRequester(host.requester(PROFILE_KIDS_KEY)),
            supporting = stringResource(kidsSupport(row, ui.hasPin)),
            supportingLines = KIDS_HINT_LINES,
        )
        notice?.let {
            Text(
                it.resolve(),
                style = MaterialTheme.typography.bodySmall,
                color = Tokens.Error,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        if (row.canDelete) {
            ActionRow(
                stringResource(R.string.profile_delete_action),
                onClick = { notice = null; confirming = true },
                modifier = Modifier.focusRequester(host.requester(DELETE_PROFILE_KEY)),
            )
        }
    }
}

/** What the Kids row says under its label: why it cannot be turned on, what it needs, or what it does. */
internal fun kidsSupport(row: ProfileRow, hasPin: Boolean): Int = when {
    row.kids && !hasPin -> R.string.profile_kids_needs_pin_value
    !row.kids && row.isLastNonKids -> R.string.profile_kids_last_nonkids_value
    !hasPin -> R.string.profile_kids_set_pin_first_value
    else -> R.string.profile_kids_hint
}

@Composable
private fun RenameForm(row: ProfileRow, vm: ProfilesViewModel, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    val typing = rememberTypingState()
    val requester = remember { androidx.compose.ui.focus.FocusRequester() }
    var name by rememberSaveable { mutableStateOf(row.name.orEmpty()) }
    var problem by remember { mutableStateOf<UiText?>(null) }
    LaunchedEffect(Unit) { focusSoon(requester) }
    val save = { scope.launch { problem = vm.rename(row.id, name); if (problem == null) onDone() }; Unit }
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        NameField(typing, name, { name = it; problem = null }, problem, requester) { save() }
        PillButton(
            stringResource(R.string.common_save_action),
            onFocus = typing::stop,
            onClick = { typing.stop(); save() },
        )
    }
}
