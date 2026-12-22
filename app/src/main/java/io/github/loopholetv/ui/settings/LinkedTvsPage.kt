package io.github.loopholetv.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.ListItem
import androidx.tv.material3.ListItemDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import io.github.loopholetv.R
import io.github.loopholetv.i18n.byContent
import io.github.loopholetv.i18n.rememberTexts
import io.github.loopholetv.i18n.resolve
import io.github.loopholetv.sync.LinkedTvStatus
import io.github.loopholetv.ui.theme.Tokens
import kotlinx.coroutines.delay

/**
 * Settings → Linked TVs. A linked TV shows the sync switch, one row per other TV of its group (how it is doing and
 * when it was last in step), "Link another TV" (the TV list) and "Unlink this TV" (after asking). An unlinked TV shows
 * only a hint and "Link another TV". [nowMs] is the clock the "ago" texts count from; it is read again every
 * [tickMs] (never when 0) so "Just now" does not stay while the page is open.
 */
@Composable
fun LinkedTvsPage(
    ui: SettingsUi,
    vm: SettingsViewModel,
    onLinkAnother: () -> Unit,
    nowMs: () -> Long = System::currentTimeMillis,
    tickMs: Long = TICK_MS,
) {
    val asking by vm.unlinkPrompt.collectAsStateWithLifecycle()
    val t = rememberTexts()
    val first = remember { FocusRequester() }
    val unlink = remember { FocusRequester() }
    val linkAnother = remember { FocusRequester() }
    var wasAsking by remember { mutableStateOf(false) }
    var now by remember { mutableLongStateOf(nowMs()) }
    LaunchedEffect(tickMs) {
        now = nowMs()
        while (tickMs > 0) {
            delay(tickMs)
            now = nowMs()
        }
    }
    LaunchedEffect(asking, ui.linked) {
        if (asking) {
            wasAsking = true
        } else {
            // Cancel lands back on the row that asked; otherwise the page starts on its first row.
            focusSoon(if (wasAsking && ui.linked) unlink else if (ui.linked) first else linkAnother)
            wasAsking = false
        }
    }
    BackHandler(enabled = asking) { vm.cancelUnlink() }
    // Leaving the page (or closing the panel) never leaves the question waiting.
    DisposableEffect(Unit) { onDispose { vm.cancelUnlink() } }

    if (asking) {
        Confirm(
            stringResource(R.string.link_unlink_prompt),
            stringResource(R.string.link_unlink_confirm_action),
            onAction = vm::confirmUnlink,
            onCancel = vm::cancelUnlink,
        )
        return
    }
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (!ui.linked) {
            Text(
                stringResource(R.string.link_not_linked_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = Tokens.Muted,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
            ActionRow(stringResource(R.string.link_another_action), onLinkAnother, Modifier.focusRequester(linkAnother))
            return@Column
        }
        ToggleRow(
            stringResource(R.string.sync_switch_label),
            ui.options.syncEnabled,
            { vm.setSyncEnabled(!ui.options.syncEnabled) },
            Modifier.focusRequester(first),
        )
        // Keyed by the TV's id: a row keeps its focus when the list changes order or a state changes.
        ui.linkedTvs.forEach { tv -> key(tv.id) { LinkedTvRow(tv, linkedTvLine(t, tv, now, ui.liveProfiles)) } }
        ActionRow(stringResource(R.string.link_another_action), onLinkAnother)
        ActionRow(
            stringResource(R.string.link_unlink_action),
            vm::requestUnlink,
            Modifier.focusRequester(unlink),
            supporting = ui.unlinkError?.resolve(t),
            supportingIsError = ui.unlinkError != null,
        )
    }
}

/** One TV of the group. Informational: OK does nothing, but the row takes focus so the list can be read with the D-pad. */
@Composable
private fun LinkedTvRow(tv: LinkedTvStatus, line: String) {
    ListItem(
        selected = false,
        onClick = {},
        // A long name is cut, never wrapped over the status below it; it reads in its own direction, whatever the language shown.
        headlineContent = { Text(tv.name, style = MaterialTheme.typography.titleMedium.byContent(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text(line, style = MaterialTheme.typography.bodySmall, maxLines = 4, overflow = TextOverflow.Ellipsis) },
        modifier = Modifier.fillMaxWidth(),
        colors = ListItemDefaults.colors(
            containerColor = Tokens.SurfaceRaised,
            contentColor = Tokens.OnBackground,
            focusedContainerColor = Tokens.FocusFill,
            focusedContentColor = Tokens.OnFocus,
        ),
        shape = ListItemDefaults.shape(RoundedCornerShape(12.dp)),
    )
}

private const val TICK_MS = 30_000L
