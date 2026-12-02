package io.github.loopholetv.ui.search

import android.app.Activity
import android.speech.RecognizerIntent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.tv.material3.Button
import androidx.tv.material3.ListItem
import androidx.tv.material3.ListItemDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.crossfade
import io.github.loopholetv.R
import io.github.loopholetv.i18n.Texts
import io.github.loopholetv.i18n.rememberTexts
import io.github.loopholetv.data.db.ChannelEntity
import io.github.loopholetv.data.db.KeyRef
import io.github.loopholetv.data.db.ProgrammeHit
import io.github.loopholetv.data.db.displayLogo
import io.github.loopholetv.data.db.displayName
import io.github.loopholetv.data.vod.FilmCard
import io.github.loopholetv.data.vod.ShowCard
import io.github.loopholetv.data.vod.TitleKind
import io.github.loopholetv.player.Playback
import io.github.loopholetv.player.PlaybackState
import io.github.loopholetv.ui.common.ChannelOption
import io.github.loopholetv.ui.common.ChannelOptionsDialog
import io.github.loopholetv.ui.common.StopPlaybackOnResume
import io.github.loopholetv.ui.common.numberedName
import io.github.loopholetv.ui.common.rememberAppPlayback
import io.github.loopholetv.ui.guide.GuideFormat
import io.github.loopholetv.ui.guide.rememberGuideFormat
import io.github.loopholetv.ui.onboarding.Field
import io.github.loopholetv.ui.onboarding.PillButton
import io.github.loopholetv.ui.theme.LocalAppearance
import io.github.loopholetv.ui.theme.LoopholeDialog
import io.github.loopholetv.ui.theme.Tokens
import kotlinx.coroutines.delay
import java.time.Instant

private fun channelKey(id: Long) = "c:$id"
private fun filmKey(f: FilmCard) = "f:${f.playlistId}:${f.key}"
private fun showKey(s: ShowCard) = "s:${s.playlistId}:${s.key}"
private fun programmeKey(hit: ProgrammeHit) = "p:${hit.programme.id}"

/** The one option of a film or show result's menu: add it to My list, or remove it when it is there. */
internal fun myListOption(t: Texts, inList: Boolean, onClick: () -> Unit) =
    ChannelOption(t.get(if (inList) R.string.vod_remove_my_list_action else R.string.vod_add_my_list_action), onClick)

/** The result a long OK opened the My list menu for. */
private data class TitleMenu(val kind: TitleKind, val playlistId: Long, val key: String, val name: String)

/**
 * Search: the field is read-only until OK opens the keyboard; Down enters the results,
 * Back from the results returns to the field, Back on the field leaves. OK on a channel or an
 * airing programme plays it full screen; on a later programme it shows its details. Coming back
 * from a player opened here stops playback and refocuses the result that was opened.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchScreen(
    onPlayChannel: (channelId: Long) -> Unit,
    onOpenFilm: (playlistId: Long, key: String) -> Unit,
    onOpenShow: (playlistId: Long, key: String) -> Unit,
    onBack: () -> Unit,
    vm: SearchViewModel = viewModel(factory = SearchViewModel.Factory),
    playback: Playback = rememberAppPlayback(),
) {
    val query by vm.query.collectAsStateWithLifecycle()
    val ui by vm.results.collectAsStateWithLifecycle()
    val format = rememberGuideFormat()
    val field = remember { FocusRequester() }
    val requesters = remember { mutableMapOf<String, FocusRequester>() }
    val requester: (String) -> FocusRequester = { requesters.getOrPut(it) { FocusRequester() } }
    var lastOpenedKey by rememberSaveable { mutableStateOf<String?>(null) }
    var details by remember { mutableStateOf<ProgrammeHit?>(null) }
    var refocus by remember { mutableStateOf<String?>(null) }
    var resultsFocused by remember { mutableStateOf(false) }
    var titleMenu by remember { mutableStateOf<TitleMenu?>(null) }
    val myList by vm.myListKeys.collectAsStateWithLifecycle()

    // Same TV text-field behaviour as onboarding: read-only until OK opens the keyboard.
    val keyboard = LocalSoftwareKeyboardController.current
    var typing by remember { mutableStateOf(false) }
    val stopTyping: () -> Unit = { typing = false; keyboard?.hide() }
    val startTyping: () -> Unit = { typing = true; keyboard?.show() }
    val imeVisible = WindowInsets.isImeVisible
    var imeWasVisible by remember { mutableStateOf(false) }
    LaunchedEffect(imeVisible) {
        if (imeWasVisible && !imeVisible) typing = false
        imeWasVisible = imeVisible
    }

    // First entry focuses the field; back from the player, the result that was opened.
    LaunchedEffect(Unit) {
        val opened = lastOpenedKey?.let { requesters[it] }
        if (opened?.tryFocus() != true) field.tryFocus()
    }
    LaunchedEffect(refocus) {
        refocus?.let { if (!requester(it).tryFocus()) field.tryFocus() }
        refocus = null
    }
    // No stream behind Search, whether the guide preview (opened from the rail) or a player
    // opened from here (results reappearing).
    StopPlaybackOnResume(playback)
    BackHandler(enabled = resultsFocused) { field.tryFocus() }
    BackHandler(enabled = !resultsFocused) { onBack() }

    val now by produceState(Instant.now()) {
        while (true) { delay(30_000); value = Instant.now() }
    }
    val open: (ProgrammeHit) -> Unit = { hit ->
        if (hit.isOnNow(Instant.now())) {
            lastOpenedKey = programmeKey(hit)
            onPlayChannel(hit.channelId)
        } else {
            details = hit
        }
    }

    Column(
        Modifier.fillMaxSize().background(Tokens.Background).padding(horizontal = 48.dp, vertical = 27.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.common_search), style = MaterialTheme.typography.headlineMedium, color = Tokens.OnBackground)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Field(
                label = stringResource(R.string.search_field_label), value = query, onChange = vm::setQuery,
                modifier = Modifier.weight(1f).focusRequester(field), ime = ImeAction.Search,
                keyboardType = KeyboardType.Text, typing = typing, imeVisible = imeVisible,
                onActivate = startTyping, busy = false, onDone = stopTyping,
            )
            VoiceSearchButton(onFocus = stopTyping, onResult = vm::setQuery)
        }
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .onFocusChanged {
                    resultsFocused = it.hasFocus
                    if (it.hasFocus) stopTyping()
                }
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            ResultsContent(
                ui = ui, now = now, format = format, requester = requester,
                onChannel = { c -> lastOpenedKey = channelKey(c.id); onPlayChannel(c.id) },
                onProgramme = open,
                onFilm = { f -> lastOpenedKey = filmKey(f); onOpenFilm(f.playlistId, f.key) },
                onShow = { sh -> lastOpenedKey = showKey(sh); onOpenShow(sh.playlistId, sh.key) },
                onFilmMenu = { f -> titleMenu = TitleMenu(TitleKind.FILM, f.playlistId, f.key, f.name) },
                onShowMenu = { sh -> titleMenu = TitleMenu(TitleKind.SHOW, sh.playlistId, sh.key, sh.name) },
            )
        }
    }

    titleMenu?.let { menu ->
        val inList = KeyRef(menu.playlistId, menu.key) in myList[menu.kind].orEmpty()
        val close: () -> Unit = {
            titleMenu = null
            refocus = if (menu.kind == TitleKind.FILM) "f:${menu.playlistId}:${menu.key}" else "s:${menu.playlistId}:${menu.key}"
        }
        ChannelOptionsDialog(
            title = menu.name,
            options = listOf(myListOption(rememberTexts(), inList) { vm.setInMyList(menu.kind, menu.playlistId, menu.key, !inList); close() }),
            onDismiss = close,
        )
    }

    details?.let { hit ->
        ProgrammeDetailsDialog(hit, format, onClose = { details = null; refocus = programmeKey(hit) })
    }
}

/** Mic button, only when a speech recogniser exists (hidden on most Fire TVs). */
@Composable
private fun VoiceSearchButton(onFocus: () -> Unit, onResult: (String) -> Unit) {
    val context = LocalContext.current
    val prompt = stringResource(R.string.search_voice_prompt)
    val available = remember(context) { isVoiceSearchAvailable(context.packageManager) }
    if (!available) return
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            ?.takeIf { it.isNotBlank() }
            ?.let(onResult)
    }
    PillButton(stringResource(R.string.search_voice_action), selected = false, onFocus = onFocus) {
        runCatching { launcher.launch(voiceSearchIntent(prompt)) } // recogniser may vanish after the check
    }
}

@Composable
internal fun ColumnScope.ResultsContent(
    ui: SearchUi,
    now: Instant,
    format: GuideFormat,
    requester: (String) -> FocusRequester,
    onChannel: (ChannelEntity) -> Unit,
    onProgramme: (ProgrammeHit) -> Unit,
    onFilm: (FilmCard) -> Unit,
    onShow: (ShowCard) -> Unit,
    onFilmMenu: (FilmCard) -> Unit,
    onShowMenu: (ShowCard) -> Unit,
) {
    when (ui) {
        SearchUi.Hint -> Message(stringResource(R.string.search_hint))
        SearchUi.Searching -> Message(stringResource(R.string.search_searching))
        is SearchUi.Empty -> Message(stringResource(R.string.search_nothing_found, ui.query))
        is SearchUi.Results -> {
            if (ui.channels.isNotEmpty()) {
                SectionTitle(stringResource(R.string.common_channels))
                ui.channels.forEach { c ->
                    key(channelKey(c.id)) {
                        ChannelResult(c, Modifier.focusRequester(requester(channelKey(c.id)))) { onChannel(c) }
                    }
                }
            }
            if (ui.films.isNotEmpty()) {
                SectionTitle(stringResource(R.string.search_films))
                ui.films.forEach { f ->
                    key(filmKey(f)) {
                        TitleResult(f.name, null, f.logo, f.badge, Modifier.focusRequester(requester(filmKey(f))), onLongClick = { onFilmMenu(f) }) { onFilm(f) }
                    }
                }
            }
            if (ui.shows.isNotEmpty()) {
                SectionTitle(stringResource(R.string.search_shows))
                ui.shows.forEach { sh ->
                    key(showKey(sh)) {
                        TitleResult(sh.name, sh.playlistName, sh.logo, sh.badge, Modifier.focusRequester(requester(showKey(sh))), onLongClick = { onShowMenu(sh) }) { onShow(sh) }
                    }
                }
            }
            if (ui.programmes.isNotEmpty() || ui.programmesLoading) SectionTitle(stringResource(R.string.search_programmes))
            ui.programmes.forEach { hit ->
                key(programmeKey(hit)) {
                    ProgrammeResult(hit, hit.isOnNow(now), format, Modifier.focusRequester(requester(programmeKey(hit)))) {
                        onProgramme(hit)
                    }
                }
            }
            if (ui.programmesLoading) Message(stringResource(R.string.search_searching))
        }
    }
}

@Composable
private fun Message(text: String) =
    Text(text, style = MaterialTheme.typography.bodyLarge, color = Tokens.Muted, modifier = Modifier.padding(vertical = 8.dp))

@Composable
private fun SectionTitle(text: String) =
    Text(text, style = MaterialTheme.typography.titleMedium, color = Tokens.OnBackground, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))

private val resultColors
    @Composable get() = ListItemDefaults.colors(
        containerColor = Tokens.Surface,
        contentColor = Tokens.OnBackground,
        focusedContainerColor = Tokens.FocusFill,
        focusedContentColor = Tokens.OnFocus,
    )

@Composable
private fun ChannelResult(channel: ChannelEntity, modifier: Modifier, onClick: () -> Unit) {
    val appearance = LocalAppearance.current
    ListItem(
        selected = false,
        onClick = onClick,
        leadingContent = if (appearance.showNumbers || appearance.showLogos) ({
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (appearance.showNumbers) {
                    Text(channel.guideNumber.toString(), style = MaterialTheme.typography.labelLarge, maxLines = 1, modifier = Modifier.width(48.dp))
                }
                if (appearance.showLogos) ChannelLogo(channel.displayLogo)
            }
        }) else null,
        headlineContent = { Text(channel.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        modifier = modifier.fillMaxWidth(),
        colors = resultColors,
        shape = ListItemDefaults.shape(RoundedCornerShape(12.dp)),
    )
}

@Composable
private fun TitleResult(
    name: String,
    secondary: String?,
    logo: String?,
    badge: String?,
    modifier: Modifier,
    onLongClick: () -> Unit,
    onClick: () -> Unit,
) {
    ListItem(
        selected = false,
        onClick = onClick,
        onLongClick = onLongClick,
        leadingContent = { ChannelLogo(logo) },
        headlineContent = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = secondary?.let { { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
        trailingContent = badge?.let { { QualityBadge(it) } },
        modifier = modifier.fillMaxWidth(),
        colors = resultColors,
        shape = ListItemDefaults.shape(RoundedCornerShape(12.dp)),
    )
}

@Composable
private fun ProgrammeResult(hit: ProgrammeHit, onNow: Boolean, format: GuideFormat, modifier: Modifier, onClick: () -> Unit) {
    ListItem(
        selected = false,
        onClick = onClick,
        headlineContent = { Text(hit.programme.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            Text(
                "${numberedName(hit.channelNumber, hit.channelName, LocalAppearance.current.showNumbers)} · ${format.range(hit.shown)}",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        trailingContent = if (onNow) ({ NowBadge() }) else null,
        modifier = modifier.fillMaxWidth(),
        colors = resultColors,
        shape = ListItemDefaults.shape(RoundedCornerShape(12.dp)),
    )
}

/** A matched title's quality tag (e.g. "4K"), outlined, in the row's text colour so it reads focused or not. */
@Composable
private fun QualityBadge(text: String) = Text(
    text,
    style = MaterialTheme.typography.labelMedium,
    maxLines = 1,
    modifier = Modifier.border(1.dp, Tokens.Muted, RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
)

/** "Now" on an Accent pill, legible both on the dark row and the light focused row. */
@Composable
private fun NowBadge() = Text(
    stringResource(R.string.search_now_value),
    style = MaterialTheme.typography.labelLarge,
    color = Tokens.OnFocus,
    modifier = Modifier.background(Tokens.Accent, RoundedCornerShape(50)).padding(horizontal = 10.dp, vertical = 2.dp),
)

@Composable
private fun ChannelLogo(url: String?) {
    val context = LocalPlatformContext.current
    Box(Modifier.size(width = 44.dp, height = 28.dp), contentAlignment = Alignment.Center) {
        if (url != null) {
            val request = remember(url) {
                ImageRequest.Builder(context).data(url).size(88, 56).crossfade(false).build()
            }
            AsyncImage(model = request, contentDescription = null, modifier = Modifier.fillMaxSize())
        }
    }
}

/** Copy of the guide's (private) details dialog, which `ui/guide` keeps to itself. */
@Composable
private fun ProgrammeDetailsDialog(hit: ProgrammeHit, format: GuideFormat, onClose: () -> Unit) {
    val p = hit.shown
    val close = remember { FocusRequester() }
    LaunchedEffect(Unit) { close.tryFocus() }
    LoopholeDialog(onDismissRequest = onClose) {
        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .width(520.dp)
                .background(Tokens.SurfaceRaised, RoundedCornerShape(12.dp))
                .padding(28.dp),
        ) {
            Text(p.title, style = MaterialTheme.typography.headlineSmall, color = Tokens.OnBackground)
            Text(format.range(p), style = MaterialTheme.typography.bodyMedium, color = Tokens.Accent)
            Text(
                text = p.description?.takeIf { it.isNotBlank() } ?: stringResource(R.string.common_no_description),
                style = MaterialTheme.typography.bodyMedium,
                color = Tokens.Muted,
            )
            Button(onClick = onClose, modifier = Modifier.padding(top = 8.dp).focusRequester(close)) { Text(stringResource(R.string.common_close_action)) }
        }
    }
}

/** False (not a crash) when the target isn't attached yet. */
private fun FocusRequester.tryFocus(): Boolean = runCatching { requestFocus() }.getOrDefault(false)
