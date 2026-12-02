package io.github.loopholetv.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import io.github.loopholetv.data.settings.AppSettings
import io.github.loopholetv.ui.theme.Tokens
import androidx.compose.ui.res.stringResource
import io.github.loopholetv.R
import io.github.loopholetv.i18n.rememberTexts

/** Global EPG options. Shown once, below the per-playlist blocks, even with no playlists. */
@Composable
fun EpgOptionsSection(ui: SettingsUi, vm: SettingsViewModel, host: ChoiceHost, clearFocus: FocusRequester) {
    val o = ui.options
    val t = rememberTexts()
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.common_update_options), style = MaterialTheme.typography.titleMedium, color = Tokens.Muted)
        host.Row(stringResource(R.string.common_update_interval), AppSettings.INTERVAL_HOURS, o.epgUpdateHours, { intervalText(t, it) }, key = "epg:interval") { h ->
            vm.setOption { it.copy(epgUpdateHours = h) }
        }
        ToggleRow(stringResource(R.string.common_update_on_start), o.epgUpdateOnStart, { vm.setOption { it.copy(epgUpdateOnStart = !it.epgUpdateOnStart) } })
        ToggleRow(
            stringResource(R.string.epg_update_on_playlist_change),
            o.epgUpdateOnPlaylistChange,
            { vm.setOption { it.copy(epgUpdateOnPlaylistChange = !it.epgUpdateOnPlaylistChange) } },
        )
        host.Row(stringResource(R.string.epg_past_days), AppSettings.PAST_DAYS, o.epgPastDays, { pastDaysText(t, it, ui.automaticPastDays) }, key = "epg:pastDays") { d ->
            vm.setOption { it.copy(epgPastDays = d) }
        }
        ToggleRow(stringResource(R.string.epg_store_descriptions), o.epgStoreDescriptions, { vm.setOption { it.copy(epgStoreDescriptions = !it.epgStoreDescriptions) } })
        ActionRow(stringResource(R.string.epg_clear_action), vm::requestClearEpg, Modifier.focusRequester(clearFocus))
        if (ui.epgCleared) Text(stringResource(R.string.epg_cleared), style = MaterialTheme.typography.bodyMedium, color = Tokens.AccentLight)
    }
}
