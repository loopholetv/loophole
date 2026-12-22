package io.github.loopholetv.ui.settings

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.tv.material3.ListItem
import androidx.tv.material3.ListItemDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import io.github.loopholetv.BuildConfig
import io.github.loopholetv.R
import io.github.loopholetv.LoopholeApp
import io.github.loopholetv.update.AboutCheck
import io.github.loopholetv.update.aboutCheckText
import io.github.loopholetv.update.cardFor
import androidx.compose.ui.platform.LocalContext
import io.github.loopholetv.data.profile.ProfileId
import io.github.loopholetv.i18n.Texts
import io.github.loopholetv.i18n.rememberTexts
import io.github.loopholetv.ui.manage.GroupsAndChannelsEditor
import io.github.loopholetv.ui.parental.LocalPinPrompter
import io.github.loopholetv.ui.profile.LocalProfileKids
import io.github.loopholetv.ui.onboarding.PillButton as OnboardingPillButton
import io.github.loopholetv.ui.theme.Tokens
import kotlinx.coroutines.launch

/** The panel's pages. Saved as [key] (e.g. `"playlist:7"`) so a page with an id survives recreation. */
sealed interface SettingsPage {
    val key: String

    data object Sections : SettingsPage { override val key = "sections" }
    data object General : SettingsPage { override val key = "general" }
    data object Playlists : SettingsPage { override val key = "playlists" }
    data class Playlist(val id: Long) : SettingsPage { override val key = "playlist:$id" }
    /** "Groups and channels" of playlist [id]. */
    data class Editor(val id: Long) : SettingsPage { override val key = "editor:$id" }
    data object Epg : SettingsPage { override val key = "epg" }
    data object Playback : SettingsPage { override val key = "playback" }
    data object Remote : SettingsPage { override val key = "remote" }
    data object Phone : SettingsPage { override val key = "phone" }
    data object LinkedTvs : SettingsPage { override val key = "linkedTvs" }
    data object Recordings : SettingsPage { override val key = "recordings" }
    /** "Film and show details": the TMDB key. */
    data object Details : SettingsPage { override val key = "details" }
    data object Parental : SettingsPage { override val key = "parental" }
    /** Who is on this TV: add, and a page for each. */
    data object Profiles : SettingsPage { override val key = "profiles" }
    /** The page of profile [id]. */
    data class Profile(val id: ProfileId) : SettingsPage { override val key = "profile:${id.value}" }
    data object Appearance : SettingsPage { override val key = "appearance" }
    /** The buttons set up for [context], one row each. */
    data class RemoteButtons(val context: BindingContext) : SettingsPage { override val key = "remoteButtons:${context.key}" }
    data object About : SettingsPage { override val key = "about" }

    companion object {
        private val fixed = listOf(Sections, General, Playlists, Epg, Playback, Recordings, Details, Remote, Phone, LinkedTvs, Appearance, Parental, Profiles, About).associateBy { it.key }

        /** Unknown or malformed keys give [Sections]. */
        fun fromKey(key: String): SettingsPage {
            fixed[key]?.let { return it }
            if (key.startsWith("remoteButtons:")) {
                return BindingContext.entries.firstOrNull { it.key == key.substringAfter(':') }?.let(::RemoteButtons) ?: Sections
            }
            if (key.startsWith("profile:")) return ProfileId.parse(key.substringAfter(':'))?.let(::Profile) ?: Sections
            val id = key.substringAfter(':', "").toLongOrNull() ?: return Sections
            return when (key.substringBefore(':')) {
                "playlist" -> Playlist(id)
                "editor" -> Editor(id)
                else -> Sections
            }
        }

        val Saver: Saver<SettingsPage, String> = Saver(save = { it.key }, restore = { fromKey(it) })
    }
}

/** The open page, saved with the screen; starts on [startPage], or the section list when null or unknown. */
@Composable
fun rememberSettingsPage(startPage: String?): MutableState<SettingsPage> =
    rememberSaveable(saver = pageStateSaver) {
        mutableStateOf(startPage?.let(SettingsPage::fromKey) ?: SettingsPage.Sections)
    }

private val pageStateSaver: Saver<MutableState<SettingsPage>, String> =
    Saver(save = { it.value.key }, restore = { mutableStateOf(SettingsPage.fromKey(it)) })

/** The id of the page's title; a playlist's own pages take its name instead (see [title]). */
@StringRes
internal fun SettingsPage.titleRes(): Int = when (this) {
    SettingsPage.Sections -> R.string.common_settings
    SettingsPage.General -> R.string.settings_section_general
    SettingsPage.Playlists, is SettingsPage.Playlist, is SettingsPage.Editor -> R.string.settings_section_playlists
    SettingsPage.Epg -> R.string.settings_section_epg
    SettingsPage.Playback -> R.string.settings_section_playback
    SettingsPage.Remote -> R.string.settings_section_remote
    SettingsPage.Phone -> R.string.settings_section_phone
    SettingsPage.LinkedTvs -> R.string.settings_section_linked_tvs
    SettingsPage.Recordings -> R.string.settings_section_recordings
    SettingsPage.Details -> R.string.settings_section_details
    SettingsPage.Parental -> R.string.settings_section_parental
    SettingsPage.Profiles, is SettingsPage.Profile -> R.string.profile_settings_title
    SettingsPage.Appearance -> R.string.settings_section_appearance
    is SettingsPage.RemoteButtons -> context.titleRes
    SettingsPage.About -> R.string.settings_section_about
}

private fun SettingsPage.title(ui: SettingsUi, t: Texts): String = when (this) {
    is SettingsPage.Playlist -> ui.playlists.firstOrNull { it.id == id }?.name
    is SettingsPage.Editor -> ui.playlists.firstOrNull { it.id == id }?.name
    else -> null
} ?: t.get(titleRes())

/** Sections that are listed but not yet available, as the ids of their names. */
internal val DISABLED_SECTIONS = listOf(R.string.settings_section_other)

/**
 * Settings content for the right-side panel. Each section opens a page in the same panel; a
 * playlist opens its own page, and its "Groups and channels" the editor. Back goes up one page
 * (Back on the section list closes the panel, handled by the dialog). "Add playlist" and
 * "Change address or login" leave the panel for the full-screen form.
 */
@Composable
fun SettingsPanel(
    onAddPlaylist: () -> Unit = {},
    onEditPlaylist: (playlistId: Long) -> Unit = {},
    /** Phone page → "Show QR code": the full-screen "Set up from your phone". */
    onShowPhoneQr: () -> Unit = {},
    /** Linked TVs → "Link another TV": the TV list, where a TV is picked to link with. */
    onShowTvs: () -> Unit = {},
    /** General → "Back up to a file": the full-screen backup. */
    onBackUp: () -> Unit = {},
    /** General → "Restore from a file". */
    onRestore: () -> Unit = {},
    /** The page to open on ([SettingsPage.key]); the section list when null or unknown. */
    startPage: String? = null,
    /** The open page. Held by the caller when something (the Settings lock) must know it before this shows. */
    pageState: MutableState<SettingsPage> = rememberSettingsPage(startPage),
    vm: SettingsViewModel = viewModel(factory = SettingsViewModel.Factory),
) {
    // A Kids profile has no Settings: the screen shows nothing and reads nothing.
    if (LocalProfileKids.current) return
    val ui by vm.state.collectAsStateWithLifecycle()

    var page by pageState
    var lastSection by rememberSaveable(stateSaver = SettingsPage.Saver) { mutableStateOf<SettingsPage>(SettingsPage.Playlists) }
    // The row to focus when a page (re)opens: after Back from a sub-page, a dialog or a confirmation.
    var focusKey by rememberSaveable { mutableStateOf<String?>(null) }
    val confirm = ui.confirmDelete
    val confirmClear = ui.confirmClearEpg
    val confirmRemove = ui.confirmRemoveSource
    val confirmOff = ui.confirmTurnOff
    // After a removal the row is gone: focus goes to that playlist's "Add EPG source" field.
    val removeFieldKey = confirmRemove?.let { s -> ui.epg.firstOrNull { e -> e.sources.any { it.id == s.id } } }
        ?.let { fieldKey(it.playlistId) }
    val go: (SettingsPage, String?) -> Unit = { to, key -> focusKey = key; page = to }
    // Pages the Settings lock guards ask for the PIN first; Cancel stays on the page that was open.
    val prompter = LocalPinPrompter.current
    val scope = rememberCoroutineScope()
    var returnTick by remember { mutableIntStateOf(0) }
    val open: (SettingsPage, String?) -> Unit = { to, key ->
        val p = ui.options.parental
        if (needsPin(to, p.settingsLock, p.hasPin)) {
            scope.launch {
                if (prompter.ask()) go(to, key) else returnTick++
            }
        } else {
            go(to, key)
        }
    }

    // A deleted (or vanished) playlist's pages go back to the list.
    val current = page
    val playlistId = (current as? SettingsPage.Playlist)?.id ?: (current as? SettingsPage.Editor)?.id
    LaunchedEffect(ui.loaded, playlistId, ui.playlists) {
        if (ui.loaded && playlistId != null && ui.playlists.none { it.id == playlistId }) go(SettingsPage.Playlists, null)
    }

    // The editor handles Back itself (its group page, move mode), so the page-level handler is off there.
    val confirming = confirm != null || confirmClear || confirmRemove != null || confirmOff
    BackHandler(enabled = !confirming && page != SettingsPage.Sections && page !is SettingsPage.Editor) {
        when (val p = page) {
            is SettingsPage.Playlist -> go(SettingsPage.Playlists, playlistRowKey(p.id))
            is SettingsPage.RemoteButtons -> go(SettingsPage.Remote, remoteRowKey(p.context.titleRes))
            is SettingsPage.Profile -> go(SettingsPage.Profiles, profileRowKey(p.id))
            else -> go(SettingsPage.Sections, null)
        }
    }
    BackHandler(enabled = confirm != null) { focusKey = DELETE_KEY; vm.cancelDelete() }
    BackHandler(enabled = confirmClear) { focusKey = CLEAR_EPG_KEY; vm.cancelClearEpg() }
    BackHandler(enabled = confirmOff) { focusKey = TURN_OFF_KEY; vm.cancelTurnOff() }
    BackHandler(enabled = confirmRemove != null) {
        focusKey = confirmRemove?.let { epgSourceKey(it.id) }
        vm.cancelRemoveEpgSource()
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 28.dp, vertical = 24.dp)) {
        Text(
            when {
                confirm != null -> stringResource(R.string.playlist_delete_action)
                confirmClear -> stringResource(R.string.epg_clear_action)
                confirmOff -> stringResource(R.string.parental_turn_off_pin_title)
                confirmRemove != null -> stringResource(R.string.settings_remove_guide_link_title)
                else -> page.title(ui, rememberTexts())
            },
            style = MaterialTheme.typography.headlineSmall,
            color = Tokens.OnBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(16.dp))
        val consumeFocus = { focusKey = null }
        when {
            confirm != null -> ConfirmDelete(
                name = confirm.name,
                onDelete = vm::confirmDelete,
                onCancel = { focusKey = DELETE_KEY; vm.cancelDelete() },
            )
            confirmClear -> ConfirmClearEpg(
                onClear = { focusKey = CLEAR_EPG_KEY; vm.confirmClearEpg() },
                onCancel = { focusKey = CLEAR_EPG_KEY; vm.cancelClearEpg() },
            )
            confirmOff -> Confirm(
                text = lockSummary(rememberTexts(), ui.lockCounts),
                action = stringResource(R.string.parental_turn_off_action),
                onAction = { focusKey = PIN_KEY; vm.confirmTurnOff() },
                onCancel = { focusKey = TURN_OFF_KEY; vm.cancelTurnOff() },
            )
            confirmRemove != null -> Confirm(
                text = confirmRemove.url,
                action = stringResource(R.string.common_remove_action),
                onAction = { focusKey = removeFieldKey; vm.confirmRemoveEpgSource() },
                onCancel = { focusKey = epgSourceKey(confirmRemove.id); vm.cancelRemoveEpgSource() },
            )
            else -> when (val p = page) {
                SettingsPage.Sections -> SectionList(focus = lastSection, refocus = returnTick) { lastSection = it; open(it, null) }
                SettingsPage.General -> GeneralPage(ui, vm, focusKey, consumeFocus, onBackUp, onRestore)
                SettingsPage.Playlists -> PlaylistsPage(
                    ui, vm, focusKey, consumeFocus,
                    onAdd = onAddPlaylist,
                    onOpen = { id -> open(SettingsPage.Playlist(id), null) },
                )
                is SettingsPage.Playlist -> ui.playlists.firstOrNull { it.id == p.id }?.let { row ->
                    PlaylistPage(
                        row, ui, vm, focusKey, consumeFocus,
                        onEditSource = { onEditPlaylist(p.id) },
                        onOpenEditor = { open(SettingsPage.Editor(p.id), null) },
                    )
                }
                is SettingsPage.Editor -> GroupsAndChannelsEditor(
                    playlistId = p.id,
                    onBack = { go(SettingsPage.Playlist(p.id), EDITOR_KEY) },
                )
                SettingsPage.Epg -> EpgPage(ui, vm, focusKey, consumeFocus)
                SettingsPage.Playback -> PlaybackPage(ui, vm, focusKey, consumeFocus, vm.pipSupported)
                SettingsPage.Remote -> RemotePage(ui, vm, focusKey, consumeFocus, onOpen = { c -> go(SettingsPage.RemoteButtons(c), null) })
                is SettingsPage.RemoteButtons -> RemoteButtonsPage(p.context, ui, vm, focusKey, consumeFocus)
                SettingsPage.Phone -> PhonePage(ui, vm, onShowQr = onShowPhoneQr)
                SettingsPage.LinkedTvs -> LinkedTvsPage(ui, vm, onLinkAnother = onShowTvs)
                SettingsPage.Recordings -> RecordingsPage(ui, vm, focusKey, consumeFocus)
                SettingsPage.Details -> DetailsPage(ui, vm, focusKey, consumeFocus)
                SettingsPage.Appearance -> AppearancePage(ui, vm, focusKey, consumeFocus)
                SettingsPage.Parental -> ParentalPage(ui, vm, focusKey, consumeFocus, onTurnOff = vm::requestTurnOff)
                SettingsPage.Profiles -> ProfilesPage(
                    viewModel(factory = ProfilesViewModel.Factory), focusKey, consumeFocus,
                    // The list was opened with the PIN, so the page of a profile does not ask again.
                    onOpen = { id, key -> go(SettingsPage.Profile(id), key) },
                )
                is SettingsPage.Profile -> ProfileEditorPage(
                    p.id, viewModel(factory = ProfilesViewModel.Factory), focusKey, consumeFocus,
                    onBack = { key -> go(SettingsPage.Profiles, key ?: profileRowKey(p.id)) },
                )
                SettingsPage.About -> AboutPage()
            }
        }
    }
}

internal const val DELETE_KEY = "delete"
internal const val CLEAR_EPG_KEY = "clearEpg"
internal const val EDITOR_KEY = "editor"
internal fun playlistRowKey(id: Long) = "row:$id"

/** Onboarding's pill button, darker than the raised panel so unfocused buttons stay visible. */
@Composable
internal fun PillButton(label: String, modifier: Modifier = Modifier, onFocus: () -> Unit = {}, onClick: () -> Unit) =
    OnboardingPillButton(label, selected = false, modifier = modifier, containerColor = Tokens.Surface, onFocus = onFocus, onClick = onClick)

internal val SECTIONS = listOf(SettingsPage.General, SettingsPage.Playlists, SettingsPage.Epg, SettingsPage.Playback, SettingsPage.Recordings, SettingsPage.Details, SettingsPage.Remote, SettingsPage.Phone, SettingsPage.LinkedTvs, SettingsPage.Appearance, SettingsPage.Parental, SettingsPage.Profiles, SettingsPage.About)

@Composable
internal fun SectionList(focus: SettingsPage, refocus: Int, onOpen: (SettingsPage) -> Unit) {
    val requesters = remember { SECTIONS.associateWith { FocusRequester() } }
    // Also when a PIN prompt over the list was cancelled: focus returns to the row that was pressed.
    LaunchedEffect(refocus) { focusSoon(requesters[focus] ?: requesters.getValue(SettingsPage.Playlists)) }
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SECTIONS.filter { it != SettingsPage.About }.forEach { page -> SectionItem(stringResource(page.titleRes()), requesters.getValue(page)) { onOpen(page) } }
        // Not focusable: D-pad skips them.
        DISABLED_SECTIONS.forEach { DisabledSection(stringResource(it)) }
        SectionItem(stringResource(SettingsPage.About.titleRes()), requesters.getValue(SettingsPage.About)) { onOpen(SettingsPage.About) }
    }
}

@Composable
private fun SectionItem(label: String, focus: FocusRequester, onClick: () -> Unit) {
    ListItem(
        selected = false,
        onClick = onClick,
        headlineContent = { Text(label, style = MaterialTheme.typography.titleMedium) },
        modifier = Modifier.fillMaxWidth().focusRequester(focus),
        colors = ListItemDefaults.colors(
            containerColor = Tokens.SurfaceRaised,
            contentColor = Tokens.OnBackground,
            focusedContainerColor = Tokens.FocusFill,
            focusedContentColor = Tokens.OnFocus,
        ),
        shape = ListItemDefaults.shape(RoundedCornerShape(12.dp)),
    )
}

@Composable
private fun DisabledSection(label: String) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Text(label, style = MaterialTheme.typography.titleMedium, color = Tokens.Muted)
        Text(stringResource(R.string.settings_coming_later), style = MaterialTheme.typography.bodySmall, color = Tokens.Muted)
    }
}

@Composable
private fun ConfirmDelete(name: String, onDelete: () -> Unit, onCancel: () -> Unit) =
    Confirm(stringResource(R.string.settings_delete_playlist_prompt, name), stringResource(R.string.common_delete_action), onDelete, onCancel)

@Composable
private fun ConfirmClearEpg(onClear: () -> Unit, onCancel: () -> Unit) =
    Confirm(stringResource(R.string.settings_clear_epg_prompt), stringResource(R.string.vod_clear_action), onClear, onCancel)

/** A confirmation in the panel: [text], then [action] and "Cancel"; focus starts on "Cancel". */
@Composable
internal fun Confirm(text: String, action: String, onAction: () -> Unit, onCancel: () -> Unit) {
    val cancel = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusSoon(cancel) }
    Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Text(text, style = MaterialTheme.typography.bodyLarge, color = Tokens.OnBackground)
        // Side by side while both fit; the second drops below the first when a translation is long.
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            PillButton(action, onClick = onAction)
            PillButton(stringResource(R.string.common_cancel_action), modifier = Modifier.focusRequester(cancel), onClick = onCancel)
        }
    }
}

/** Where translation fixes are suggested; shown as plain text under the translations note. */
internal const val ISSUES_URL = "https://github.com/loopholetv/loophole/issues"

@Composable
internal fun AboutPage() {
    val context = LocalContext.current
    val updater = remember(context) { (context.applicationContext as LoopholeApp).container.updater }
    val check by updater.about.collectAsStateWithLifecycle()
    val status by updater.status.collectAsStateWithLifecycle()
    val t = rememberTexts()
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusSoon(focus) }
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge, color = Tokens.OnBackground)
        Text(stringResource(R.string.settings_about_version, BuildConfig.VERSION_NAME), style = MaterialTheme.typography.bodyLarge, color = Tokens.OnBackground)
        Text(stringResource(R.string.settings_about_licence), style = MaterialTheme.typography.bodyLarge, color = Tokens.OnBackground)
        ActionRow(
            stringResource(R.string.settings_about_check_updates),
            onClick = { updater.checkNow() },
            modifier = Modifier.focusRequester(focus),
            supporting = aboutCheckText(t, check),
            supportingIsError = check == AboutCheck.Failed,
        )
        // The offered update's next step (Update, Cancel, Install...), as on the guide's card.
        cardFor(t, status)?.let { card ->
            val action = card.buttons.firstOrNull()
            ActionRow(
                action?.first ?: card.message,
                onClick = { action?.second?.let(updater::perform) },
                supporting = if (action != null) card.message else null,
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(stringResource(R.string.playlist_player_only_notice), style = MaterialTheme.typography.bodyMedium, color = Tokens.Muted)
        Text(stringResource(R.string.settings_about_translations_note), style = MaterialTheme.typography.bodyMedium, color = Tokens.Muted)
        Text(ISSUES_URL, style = MaterialTheme.typography.bodyMedium, color = Tokens.Muted)
        Spacer(Modifier.height(8.dp))
        TmdbCredit()
    }
}
