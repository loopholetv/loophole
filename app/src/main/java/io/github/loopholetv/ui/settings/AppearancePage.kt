package io.github.loopholetv.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.loopholetv.data.settings.AppLanguage
import io.github.loopholetv.data.settings.AppTheme
import io.github.loopholetv.data.settings.AppearanceSettings
import io.github.loopholetv.data.settings.GuideRowHeight
import io.github.loopholetv.data.settings.PANEL_HIDE_SECONDS
import io.github.loopholetv.data.settings.PanelOpacity
import io.github.loopholetv.data.settings.TextSize
import io.github.loopholetv.i18n.Texts
import io.github.loopholetv.i18n.rememberTexts

/** Focus-return key of an Appearance row: its identity, never its (translated) label. */
private fun rowKey(row: AppearanceRow) = "ap:${row.name}"

/** Language, colours, text size, guide rows, channel logos and numbers, and the player panel. Rows follow [AppearanceRow]. */
@Composable
fun AppearancePage(ui: SettingsUi, vm: SettingsViewModel, focusKey: String?, onFocusConsumed: () -> Unit) {
    val host = rememberChoiceHost()
    LaunchedEffect(Unit) {
        focusSoon(host.requester(focusKey ?: rowKey(AppearanceRow.entries.first())))
        onFocusConsumed()
    }
    host.Effects()
    host.spec?.let { ChoiceList(it.title, it.options, it.onPick); return }

    val a = ui.options.appearance
    val t = rememberTexts()
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        AppearanceRow.entries.forEach { AppearanceRowItem(it, a, host, t, vm::setAppearance) }
    }
}

@Composable
private fun AppearanceRowItem(
    row: AppearanceRow,
    a: AppearanceSettings,
    host: ChoiceHost,
    t: Texts,
    set: ((AppearanceSettings) -> AppearanceSettings) -> Unit,
) {
    val label = stringResource(row.labelRes)
    val key = rowKey(row)
    when (row) {
        AppearanceRow.LANGUAGE -> host.Row(label, AppLanguage.entries, a.language, { t.get(it.nameRes) }, key) { v -> set { it.copy(language = v) } }
        AppearanceRow.THEME -> host.Row(label, AppTheme.entries, a.theme, { t.get(it.labelRes) }, key) { v -> set { it.copy(theme = v) } }
        AppearanceRow.TEXT_SIZE -> host.Row(label, TextSize.entries, a.textSize, { t.get(it.labelRes) }, key) { v -> set { it.copy(textSize = v) } }
        AppearanceRow.ROW_HEIGHT -> host.Row(label, GuideRowHeight.entries, a.rowHeight, { t.get(it.labelRes) }, key) { v -> set { it.copy(rowHeight = v) } }
        AppearanceRow.LOGOS -> ToggleRow(label, a.showLogos, { set { it.copy(showLogos = !it.showLogos) } }, Modifier.focusRequester(host.requester(key)))
        AppearanceRow.NUMBERS -> ToggleRow(label, a.showNumbers, { set { it.copy(showNumbers = !it.showNumbers) } }, Modifier.focusRequester(host.requester(key)))
        AppearanceRow.PANEL -> host.Row(label, PanelOpacity.entries, a.panelOpacity, { t.get(it.labelRes) }, key) { v -> set { it.copy(panelOpacity = v) } }
        AppearanceRow.HIDE -> host.Row(label, PANEL_HIDE_SECONDS, a.panelHideSeconds, { hideAfterText(t, it) }, key) { v -> set { it.copy(panelHideSeconds = v) } }
    }
}
