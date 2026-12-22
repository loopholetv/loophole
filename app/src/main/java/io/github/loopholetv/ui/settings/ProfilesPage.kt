package io.github.loopholetv.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import io.github.loopholetv.R
import io.github.loopholetv.data.profile.ProfileId
import io.github.loopholetv.data.profile.ProfileName
import io.github.loopholetv.data.profile.ProfileRepository
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.i18n.resolve
import io.github.loopholetv.ui.common.TypingField
import io.github.loopholetv.ui.common.TypingState
import io.github.loopholetv.ui.common.rememberTypingState
import io.github.loopholetv.ui.parental.LocalPinPrompter
import io.github.loopholetv.ui.parental.PinPurpose
import io.github.loopholetv.ui.profile.ProfileAvatar
import io.github.loopholetv.ui.profile.ProfileColours
import io.github.loopholetv.ui.theme.Tokens
import kotlinx.coroutines.launch

internal const val ADD_PROFILE_KEY = "profile:add"
internal const val RENAME_PROFILE_KEY = "profile:rename"
internal const val PROFILE_NAME_KEY = "profile:name"
internal const val PROFILE_COLOUR_KEY = "profile:colour"
internal const val PROFILE_KIDS_KEY = "profile:kids"
/** The Kids explanation is cut after this many lines: longer than other hints, as it says what the switch does. */
internal const val KIDS_HINT_LINES = 8

internal const val DELETE_PROFILE_KEY = "profile:delete"

/** The focus key of the row of profile [id] in the list. */
internal fun profileRowKey(id: ProfileId) = "profile:row:${id.value}"

/** The first of the eight colours that no profile in [rows] has, or the first when all are taken. */
internal fun firstUnusedColour(rows: List<ProfileRow>): Int {
    val used = rows.map { it.colour }.toSet()
    return ProfileColours.all.indices.firstOrNull { it !in used } ?: 0
}

/** The text a profile is shown under: its name or the original's, with " (2)" for a name another profile has too. */
@Composable
internal fun ProfileRow.shownName(): String {
    val base = name ?: stringResource(R.string.profile_main_name)
    return if (needsSuffix) stringResource(R.string.profile_name_duplicate_value, base) else base
}

/** The line under a profile in the list: "Kids" and "(this profile)", whichever apply. */
@Composable
private fun ProfileRow.detail(): String? {
    val parts = listOfNotNull(
        if (kids) stringResource(R.string.profile_kids_label) else null,
        if (isActive) stringResource(R.string.profile_this_profile_value) else null,
    )
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" ")
}

/**
 * Settings → Profiles: who is on this TV, with "Add profile" and the page of each one. The page asks the PIN
 * whenever one exists (see [needsPin]), so nothing here asks again. [onOpen] opens a profile's page, with the row
 * to focus there.
 */
@Composable
fun ProfilesPage(
    vm: ProfilesViewModel,
    focusKey: String?,
    onFocusConsumed: () -> Unit,
    onOpen: (ProfileId, String?) -> Unit,
) {
    val ui by vm.state.collectAsStateWithLifecycle()
    var adding by rememberSaveable { mutableStateOf(false) }
    val host = rememberChoiceHost()
    LaunchedEffect(ui.loaded) {
        if (!ui.loaded) return@LaunchedEffect
        focusSoon(host.requester(focusKey ?: ADD_PROFILE_KEY))
        onFocusConsumed()
    }
    // Leaving the page ends the note about the original profile: it was shown once.
    DisposableEffect(Unit) { onDispose { vm.dismissHint() } }
    BackHandler(enabled = adding && host.spec == null) { adding = false }
    host.Effects()
    if (adding) {
        host.spec?.let { ChoiceList(it.title, it.options, it.onPick); return }
        AddProfileForm(ui, vm, host, onDone = { adding = false; host.returnTo(ADD_PROFILE_KEY) })
        return
    }
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (ui.hint) {
            Text(
                stringResource(R.string.profile_first_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = Tokens.OnBackground,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            ActionRow(
                stringResource(R.string.manage_rename_action),
                onClick = { vm.dismissHint(); ui.rows.firstOrNull { it.isOriginal }?.let { onOpen(it.id, RENAME_PROFILE_KEY) } },
                modifier = Modifier.focusRequester(host.requester(RENAME_PROFILE_KEY)),
            )
        }
        ui.rows.forEach { row ->
            ActionRow(
                row.shownName(),
                onClick = { onOpen(row.id, null) },
                modifier = Modifier.focusRequester(host.requester(profileRowKey(row.id))),
                supporting = row.detail(),
                labelByContent = true,
                leading = { ProfileAvatar(ProfileColours.of(row.colour), row.name ?: stringResource(R.string.profile_main_name), 36.dp) },
            )
        }
        ActionRow(
            stringResource(R.string.profile_add_action),
            onClick = { adding = true },
            modifier = Modifier.focusRequester(host.requester(ADD_PROFILE_KEY)),
            enabled = !ui.atLimit,
            supporting = if (ui.atLimit) pluralStringResource(R.plurals.profile_add_limit_value, ProfileRepository.MAX_CREATED, ProfileRepository.MAX_CREATED) else null,
        )
    }
}

/** The form that adds a profile: a name, a colour (the first one not yet used is chosen) and the Kids switch. */
@Composable
private fun AddProfileForm(ui: ProfilesUi, vm: ProfilesViewModel, host: ChoiceHost, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    val prompter = LocalPinPrompter.current
    val typing = rememberTypingState()
    var name by rememberSaveable { mutableStateOf("") }
    var colour by rememberSaveable { mutableIntStateOf(firstUnusedColour(ui.rows)) }
    var kids by rememberSaveable { mutableStateOf(false) }
    var problem by remember { mutableStateOf<UiText?>(null) }
    LaunchedEffect(Unit) { focusSoon(host.requester(PROFILE_NAME_KEY)) }
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        NameField(typing, name, { name = it; problem = null }, problem, host.requester(PROFILE_NAME_KEY)) {
            scope.launch { problem = vm.create(name, colour, kids); if (problem == null) onDone() }
        }
        ColourRow(host, colour) { colour = it }
        ToggleRow(
            stringResource(R.string.profile_kids_label),
            kids,
            onToggle = {
                scope.launch {
                    if (kids) kids = false else if (ui.hasPin || prompter.ask(PinPurpose.SET)) kids = true
                }
            },
            modifier = Modifier.focusRequester(host.requester(PROFILE_KIDS_KEY)),
            supporting = stringResource(if (ui.hasPin) R.string.profile_kids_hint else R.string.profile_kids_set_pin_first_value),
            supportingLines = KIDS_HINT_LINES,
        )
        PillButton(
            stringResource(R.string.profile_add_action),
            onFocus = typing::stop,
            onClick = {
                typing.stop()
                scope.launch { problem = vm.create(name, colour, kids); if (problem == null) onDone() }
            },
        )
    }
}

/** The name field of the add and rename forms, with the reason a name was refused under it. */
@Composable
internal fun NameField(
    typing: TypingState,
    value: String,
    onChange: (String) -> Unit,
    problem: UiText?,
    requester: androidx.compose.ui.focus.FocusRequester,
    onDone: () -> Unit,
) {
    TypingField(
        state = typing,
        label = stringResource(R.string.common_name),
        // Longer text still shows its reason ("too long") rather than being cut to a length that passes.
        value = value,
        onChange = { onChange(cutAtCodePoint(it, MAX_TYPED_NAME)) },
        modifier = Modifier.focusRequester(requester),
        onDone = onDone,
    )
    problem?.let {
        Text(
            it.resolve(),
            style = MaterialTheme.typography.bodySmall,
            color = Tokens.Error,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
    }
}

/** The colour row: picks one of the eight by name. */
@Composable
internal fun ColourRow(host: ChoiceHost, colour: Int, onPick: (Int) -> Unit) {
    val names = ProfileColours.names.map { stringResource(it) }
    host.Row(
        stringResource(R.string.profile_colour_label),
        values = ProfileColours.all.indices.toList(),
        current = colour.coerceIn(ProfileColours.all.indices),
        text = { names[it] },
        key = PROFILE_COLOUR_KEY,
        onPick = onPick,
    )
}

/** [text] cut to at most [max] UTF-16 units without leaving half of a surrogate pair at the end. */
internal fun cutAtCodePoint(text: String, max: Int): String {
    if (text.length <= max) return text
    val end = if (Character.isHighSurrogate(text[max - 1])) max - 1 else max
    return text.substring(0, end)
}

/** More than a name may hold, so the form can say "too long" instead of silently cutting what was typed. */
private const val MAX_TYPED_NAME = ProfileName.MAX_UNITS * 2
