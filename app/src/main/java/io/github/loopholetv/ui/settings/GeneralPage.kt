package io.github.loopholetv.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import android.os.Build
import android.provider.Settings
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import io.github.loopholetv.system.needsOverlayToOpen
import io.github.loopholetv.ui.theme.Tokens
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.loopholetv.BuildConfig
import io.github.loopholetv.R
import io.github.loopholetv.LoopholeApp
import io.github.loopholetv.data.settings.AppSettings
import io.github.loopholetv.data.settings.MAX_TV_NAME_LENGTH
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.i18n.rememberTexts
import io.github.loopholetv.i18n.resolve
import io.github.loopholetv.ui.manage.TextEntryDialog
import io.github.loopholetv.update.AboutCheck
import io.github.loopholetv.update.aboutCheckText
import io.github.loopholetv.update.cardFor

private const val LAST_CHANNEL_KEY = "lastChannel"
private const val UA_KEY = "userAgent"
private const val PROXY_KEY = "udpProxy"
private const val TV_NAME_KEY = "tvName"

/** Longest user agent or proxy address typed (both are short in practice). */
private const val MAX_VALUE_LENGTH = 300
private const val SCREEN_MESSAGE_MS = 6_000L

@Composable
fun GeneralPage(
    ui: SettingsUi,
    vm: SettingsViewModel,
    focusKey: String?,
    onFocusConsumed: () -> Unit,
    onBackUp: () -> Unit = {},
    onRestore: () -> Unit = {},
) {
    val host = rememberChoiceHost()
    // Which text dialog is open (UA_KEY / PROXY_KEY), and the row to refocus once it closes.
    var dialog by rememberSaveable { mutableStateOf<String?>(null) }
    var refocus by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        focusSoon(host.requester(focusKey ?: LAST_CHANNEL_KEY))
        onFocusConsumed()
    }
    LaunchedEffect(dialog, refocus) {
        val key = refocus
        if (dialog == null && key != null) { focusSoon(host.requester(key)); refocus = null }
    }
    ReadPermissionsOnResume(vm)
    var screenMessage by remember { mutableStateOf<UiText?>(null) }
    // The message is about the toggle just pressed; it goes after a few seconds rather than staying.
    LaunchedEffect(screenMessage) {
        if (screenMessage != null) {
            kotlinx.coroutines.delay(SCREEN_MESSAGE_MS)
            screenMessage = null
        }
    }
    val close: () -> Unit = { refocus = dialog; dialog = null }
    val o = ui.options
    val t = rememberTexts()
    val context = LocalContext.current
    val updater = remember(context) { (context.applicationContext as LoopholeApp).container.updater }
    val check by updater.about.collectAsStateWithLifecycle()
    val needsOverlay = needsOverlayToOpen(Build.VERSION.SDK_INT, ui.permissions.overlay)
    // Turning an "open when" row on without the permission also opens the screen that grants it.
    val askForOverlay = { screenMessage = openScreen(context, Settings.ACTION_MANAGE_OVERLAY_PERMISSION) }
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        ToggleRow(
            stringResource(R.string.settings_general_last_channel),
            o.lastChannelOnStart,
            { vm.setOption { it.copy(lastChannelOnStart = !it.lastChannelOnStart) } },
            Modifier.focusRequester(host.requester(LAST_CHANNEL_KEY)),
        )
        ToggleRow(stringResource(R.string.settings_general_confirm_exit), o.confirmExit, { vm.setOption { it.copy(confirmExit = !it.confirmExit) } })
        ValueRow(
            stringResource(R.string.settings_general_tv_name),
            ui.tvName,
            onClick = { dialog = TV_NAME_KEY },
            modifier = Modifier.focusRequester(host.requester(TV_NAME_KEY)),
        )
        ToggleRow(
            stringResource(R.string.settings_general_cast_join),
            o.castAllowJoin,
            { vm.setOption { it.copy(castAllowJoin = !it.castAllowJoin) } },
            supporting = stringResource(R.string.settings_general_cast_join_hint),
        )
        ToggleRow(
            stringResource(R.string.settings_general_updates_auto),
            o.checkForUpdates,
            { vm.setOption { it.copy(checkForUpdates = !it.checkForUpdates) } },
            supporting = stringResource(R.string.settings_general_updates_auto_hint),
        )
        ActionRow(
            stringResource(R.string.settings_about_check_updates),
            onClick = vm::checkForUpdatesNow,
            supporting = aboutCheckText(t, check),
            supportingIsError = check == AboutCheck.Failed,
        )
        // The offered update's next step (Update, Install, ...), as in About.
        cardFor(t, ui.updateStatus)?.let { card ->
            val action = card.buttons.firstOrNull()
            ActionRow(
                action?.first ?: card.message,
                onClick = { action?.second?.let(vm::performUpdate) },
                supporting = if (action != null) card.message else null,
            )
        }
        ValueRow(
            stringResource(R.string.common_user_agent),
            generalUserAgentText(t, o.userAgent, BuildConfig.VERSION_NAME),
            onClick = { dialog = UA_KEY },
            modifier = Modifier.focusRequester(host.requester(UA_KEY)),
        )
        ValueRow(
            stringResource(R.string.settings_general_udp_proxy),
            // After an invalid entry: what is still in force, then the hint.
            listOfNotNull(o.udpProxy ?: stringResource(R.string.common_off_value), ui.udpProxyError?.resolve())
                .reduce { shown, hint -> t.get(R.string.common_dot_join, shown, hint) },
            onClick = { vm.clearUdpProxyError(); dialog = PROXY_KEY },
            modifier = Modifier.focusRequester(host.requester(PROXY_KEY)),
            valueIsError = ui.udpProxyError != null,
        )
        SystemRows(
            options = o,
            needsOverlay = needsOverlay,
            onToggleOpenOnBoot = {
                vm.setOption { it.copy(openOnBoot = !it.openOnBoot) }
                if (!o.openOnBoot && needsOverlay) askForOverlay()
            },
            onToggleOpenOnWake = {
                vm.setOption { it.copy(openOnWake = !it.openOnWake) }
                if (!o.openOnWake && needsOverlay) askForOverlay()
            },
            onBackUp = onBackUp,
            onRestore = onRestore,
        )
        screenMessage?.let { Text(it.resolve(), style = MaterialTheme.typography.bodyMedium, color = Tokens.Error) }
    }
    when (dialog) {
        TV_NAME_KEY -> TextEntryDialog(
            title = stringResource(R.string.settings_general_tv_name),
            label = stringResource(R.string.settings_general_tv_name),
            initial = ui.tvName,
            keyboardType = KeyboardType.Text,
            onSave = { vm.setTvName(it); close() },
            onDismiss = close,
            maxLength = MAX_TV_NAME_LENGTH,
        )
        UA_KEY -> TextEntryDialog(
            title = stringResource(R.string.common_user_agent),
            label = stringResource(R.string.common_user_agent),
            initial = o.userAgent.orEmpty(),
            keyboardType = KeyboardType.Text,
            ltr = true,
            onSave = { vm.setGeneralUserAgent(it); close() },
            onDismiss = close,
            accept = io.github.loopholetv.data.net.UserAgents::isAcceptable,
            maxLength = MAX_VALUE_LENGTH,
        )
        PROXY_KEY -> TextEntryDialog(
            title = stringResource(R.string.settings_general_udp_proxy),
            label = stringResource(R.string.settings_general_udp_proxy_label),
            initial = o.udpProxy.orEmpty(),
            keyboardType = KeyboardType.Uri,
            onSave = { vm.setUdpProxy(it); close() },
            onDismiss = close,
            maxLength = MAX_VALUE_LENGTH,
        )
    }
}

/** The rows that tie Loophole to the TV itself: when it opens, and backing up or restoring its setup. */
@Composable
internal fun SystemRows(
    options: AppSettings,
    needsOverlay: Boolean,
    onToggleOpenOnBoot: () -> Unit,
    onToggleOpenOnWake: () -> Unit,
    onBackUp: () -> Unit,
    onRestore: () -> Unit,
) {
    val t = rememberTexts()
    ToggleRow(
        stringResource(R.string.settings_general_open_on_boot),
        options.openOnBoot,
        onToggleOpenOnBoot,
        supporting = openOnSupporting(t, options.openOnBoot, needsOverlay, null),
    )
    ToggleRow(
        stringResource(R.string.settings_general_open_on_wake),
        options.openOnWake,
        onToggleOpenOnWake,
        supporting = openOnSupporting(t, options.openOnWake, needsOverlay, stringResource(R.string.settings_general_open_on_wake_hint)),
    )
    ActionRow(stringResource(R.string.settings_general_back_up), onBackUp)
    ActionRow(stringResource(R.string.settings_general_restore), onRestore)
}
