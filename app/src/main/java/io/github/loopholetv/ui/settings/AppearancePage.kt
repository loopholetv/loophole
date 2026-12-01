package io.github.loopholetv.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import io.github.loopholetv.data.settings.AppTheme
import io.github.loopholetv.data.settings.AppearanceSettings
import io.github.loopholetv.data.settings.GuideRowHeight
import io.github.loopholetv.data.settings.PANEL_HIDE_SECONDS
import io.github.loopholetv.data.settings.PanelOpacity
import io.github.loopholetv.data.settings.TextSize

/** Focus-return key of an Appearance row. */
private fun rowKey(label: String) = "ap:$label"

/** Colours, text size, guide rows, channel logos and numbers, and the player panel. Rows follow [appearanceRowLabels]. */
@Composable
fun AppearancePage(ui: SettingsUi, vm: SettingsViewModel, focusKey: String?, onFocusConsumed: () -> Unit) {
    val host = rememberChoiceHost()
    val labels = appearanceRowLabels()
    LaunchedEffect(Unit) {
        focusSoon(host.requester(focusKey ?: rowKey(labels.first())))
        onFocusConsumed()
    }
    host.Effects()
    host.spec?.let { ChoiceList(it.title, it.options, it.onPick); return }

    val a = ui.options.appearance
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        labels.forEach { AppearanceRow(it, a, host, vm::setAppearance) }
    }
}

@Composable
private fun AppearanceRow(
    label: String,
    a: AppearanceSettings,
    host: ChoiceHost,
    set: ((AppearanceSettings) -> AppearanceSettings) -> Unit,
) {
    val key = rowKey(label)
    when (label) {
        AP_THEME -> host.Row(label, AppTheme.entries, a.theme, { it.label }, key) { v -> set { it.copy(theme = v) } }
        AP_TEXT_SIZE -> host.Row(label, TextSize.entries, a.textSize, { it.label }, key) { v -> set { it.copy(textSize = v) } }
        AP_ROW_HEIGHT -> host.Row(label, GuideRowHeight.entries, a.rowHeight, { it.label }, key) { v -> set { it.copy(rowHeight = v) } }
        AP_LOGOS -> ToggleRow(label, a.showLogos, { set { it.copy(showLogos = !it.showLogos) } }, Modifier.focusRequester(host.requester(key)))
        AP_NUMBERS -> ToggleRow(label, a.showNumbers, { set { it.copy(showNumbers = !it.showNumbers) } }, Modifier.focusRequester(host.requester(key)))
        AP_PANEL -> host.Row(label, PanelOpacity.entries, a.panelOpacity, { it.label }, key) { v -> set { it.copy(panelOpacity = v) } }
        AP_HIDE -> host.Row(label, PANEL_HIDE_SECONDS, a.panelHideSeconds, ::hideAfterText, key) { v -> set { it.copy(panelHideSeconds = v) } }
    }
}
