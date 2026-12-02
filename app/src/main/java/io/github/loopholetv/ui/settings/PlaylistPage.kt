package io.github.loopholetv.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.loopholetv.ui.manage.TextEntryDialog
import io.github.loopholetv.ui.parental.LocalPinPrompter
import kotlinx.coroutines.launch
import androidx.compose.ui.res.stringResource
import io.github.loopholetv.R
import io.github.loopholetv.i18n.rememberTexts
import io.github.loopholetv.i18n.resolve

private const val NAME_KEY = "name"
private const val ENABLED_KEY = "enabled"
private const val UA_KEY = "userAgent"
private const val VOD_KEY = "filmsAndSeries"

/** Longest user agent typed. */
private const val MAX_UA_LENGTH = 300

/**
 * One playlist's page: name, on/off, its source (the full-screen form), update, its own
 * update options, user agent, "Groups and channels" and delete.
 */
@Composable
fun PlaylistPage(
    row: PlaylistRowUi,
    ui: SettingsUi,
    vm: SettingsViewModel,
    focusKey: String?,
    onFocusConsumed: () -> Unit,
    onEditSource: () -> Unit,
    onOpenEditor: () -> Unit,
) {
    val id = row.id
    val host = rememberChoiceHost()
    val prompter = LocalPinPrompter.current
    val scope = rememberCoroutineScope()
    var dialog by rememberSaveable { mutableStateOf<String?>(null) }
    var refocus by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        focusSoon(host.requester(focusKey ?: NAME_KEY))
        onFocusConsumed()
    }
    LaunchedEffect(dialog, refocus) {
        val key = refocus
        if (dialog == null && key != null) { focusSoon(host.requester(key)); refocus = null }
    }
    val close: () -> Unit = { refocus = dialog; dialog = null }
    host.Effects()
    host.spec?.let { ChoiceList(it.title, it.options, it.onPick); return }

    val texts = rememberTexts()
    val intervals = playlistIntervalChoices(texts, ui.options)
    val onStarts = playlistOnStartChoices(texts, ui.options)
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        ValueRow(stringResource(R.string.common_name), row.name, { dialog = NAME_KEY }, Modifier.focusRequester(host.requester(NAME_KEY)))
        ToggleRow(stringResource(R.string.playlist_turned_on), row.enabled, { vm.setEnabled(id, !row.enabled) }, Modifier.focusRequester(host.requester(ENABLED_KEY)))
        ActionRow(stringResource(R.string.playlist_change_source_action), onEditSource)
        ActionRow(
            stringResource(R.string.playlist_update_action),
            { vm.updatePlaylist(id) },
            supporting = listOfNotNull(row.statusText, row.vodStatusText).joinToString("\n") { it.resolve(texts) },
            supportingIsError = row.statusIsError,
        )
        // Read-only, but focusable so the D-pad can reach and read them.
        row.accountRows.forEach { (label, value) -> ValueRow(label.resolve(), value.resolve(), {}) }
        host.Row(
            stringResource(R.string.common_update_interval),
            intervals.map { it.first },
            row.updateHours,
            { h -> choiceText(intervals, h) { intervalText(texts, it ?: 0) } },
            key = "p$id:interval",
        ) { vm.setPlaylistInterval(id, it) }
        host.Row(
            stringResource(R.string.common_update_on_start),
            onStarts.map { it.first },
            row.updateOnStart,
            { s -> choiceText(onStarts, s) { onOff(texts, it ?: false) } },
            key = "p$id:onStart",
        ) { vm.setPlaylistOnStart(id, it) }
        host.Row(
            stringResource(R.string.record_connections),
            RC_CONNECTION_CHOICES,
            row.connectionsAllowed,
            { connectionsText(texts, it, row.autoConnections) },
            key = "p$id:connections",
        ) { vm.setConnectionsAllowed(id, it) }
        if (row.isXtream) {
            host.Row(
                stringResource(R.string.record_stream_format),
                RC_STREAM_FORMAT_CHOICES,
                row.xtreamFormat,
                { streamFormatText(it) },
                key = "p$id:format",
            ) { vm.setXtreamFormat(id, it) }
            ToggleRow(
                stringResource(R.string.record_films_and_series),
                row.xtreamVod,
                { vm.setXtreamVod(id, !row.xtreamVod) },
                Modifier.focusRequester(host.requester(VOD_KEY)),
            )
            // Gone once the update starts: focus goes back to the setting above it.
            if (row.offerVodUpdate) ActionRow(stringResource(R.string.record_update_now_action), { vm.updatePlaylist(id); refocus = VOD_KEY })
        }
        ValueRow(stringResource(R.string.common_user_agent), userAgentText(texts, row.userAgent), { dialog = UA_KEY }, Modifier.focusRequester(host.requester(UA_KEY)))
        ActionRow(stringResource(R.string.playlist_groups_and_channels), onOpenEditor, Modifier.focusRequester(host.requester(EDITOR_KEY)))
        // A PIN guards deleting: a deleted and re-added playlist would otherwise drop every lock.
        ActionRow(
            stringResource(R.string.playlist_delete_action),
            {
                scope.launch {
                    if (askWhenPinSet({ ui.options.parental.hasPin }) { prompter.ask() }) vm.requestDelete(id)
                    else focusSoon(host.requester(DELETE_KEY))
                }
            },
            Modifier.focusRequester(host.requester(DELETE_KEY)),
        )
    }
    when (dialog) {
        NAME_KEY -> TextEntryDialog(
            title = stringResource(R.string.playlist_name),
            label = stringResource(R.string.common_name),
            initial = row.name,
            keyboardType = KeyboardType.Text,
            onSave = { vm.rename(id, it); close() },
            onDismiss = close,
        )
        UA_KEY -> TextEntryDialog(
            title = stringResource(R.string.common_user_agent),
            label = stringResource(R.string.common_user_agent),
            initial = row.userAgent.orEmpty(),
            keyboardType = KeyboardType.Text,
            ltr = true,
            onSave = { vm.setPlaylistUserAgent(id, it); close() },
            onDismiss = close,
            accept = io.github.loopholetv.data.net.UserAgents::isAcceptable,
            maxLength = MAX_UA_LENGTH,
        )
    }
}
