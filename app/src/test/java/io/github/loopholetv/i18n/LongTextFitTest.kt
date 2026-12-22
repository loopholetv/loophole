package io.github.loopholetv.i18n

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.collectAsState
import androidx.tv.material3.Text
import io.github.loopholetv.data.db.LockCounts
import io.github.loopholetv.data.settings.AppSettings
import io.github.loopholetv.data.settings.PauseWhere
import io.github.loopholetv.data.settings.PlaybackSettings
import io.github.loopholetv.link.LinkState
import io.github.loopholetv.record.storage.StorageKind
import io.github.loopholetv.sync.LinkedTvState
import io.github.loopholetv.sync.LinkedTvStatus
import io.github.loopholetv.R
import io.github.loopholetv.multiview.MultiviewUi
import io.github.loopholetv.multiview.TileSource
import io.github.loopholetv.multiview.TileStatus
import io.github.loopholetv.multiview.TileUi
import io.github.loopholetv.ui.multiview.AddCell
import io.github.loopholetv.ui.multiview.AddPicturePicker
import io.github.loopholetv.ui.multiview.FakePickerSource
import io.github.loopholetv.ui.multiview.MultiviewScreen
import io.github.loopholetv.ui.multiview.PickerMode
import io.github.loopholetv.ui.multiview.PictureCell
import io.github.loopholetv.ui.multiview.PickerViewModel
import io.github.loopholetv.ui.multiview.pickerChannel
import io.github.loopholetv.ui.multiview.pickerRecording
import io.github.loopholetv.ui.multiview.pickerT0
import io.github.loopholetv.data.db.ChannelScope
import io.github.loopholetv.data.db.RecordingState
import io.github.loopholetv.ui.player.GRID_ITEMS
import io.github.loopholetv.ui.player.SleepWarning
import java.time.ZoneOffset
import io.github.loopholetv.ui.cast.LinkOffer
import io.github.loopholetv.ui.cast.TvAction
import io.github.loopholetv.ui.cast.TvMenu
import io.github.loopholetv.ui.cast.TvMenuList
import io.github.loopholetv.ui.link.LinkCodeScreen
import io.github.loopholetv.ui.link.LinkEntryScreen
import io.github.loopholetv.ui.link.LinkRequestBody
import io.github.loopholetv.ui.player.CatchupBar
import io.github.loopholetv.ui.player.MessageBadge
import io.github.loopholetv.ui.player.TransportButton
import io.github.loopholetv.ui.player.pauseBarUi
import io.github.loopholetv.ui.player.toCatchupBar
import io.github.loopholetv.ui.settings.LinkedTvsPage
import io.github.loopholetv.ui.settings.PlaybackPage
import io.github.loopholetv.ui.settings.SettingsViewModel
import io.github.loopholetv.ui.setup.CodePad
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.loopholetv.data.settings.AppLanguage
import io.github.loopholetv.data.settings.AppearanceSettings
import io.github.loopholetv.data.settings.TextSize
import io.github.loopholetv.ui.setup.PadButton
import io.github.loopholetv.ui.player.QuickValues
import androidx.compose.ui.semantics.getOrNull
import io.github.loopholetv.ui.player.quickEntries
import io.github.loopholetv.ui.player.QuickItem
import io.github.loopholetv.ui.player.QuickTile
import io.github.loopholetv.ui.settings.ActionRow
import io.github.loopholetv.ui.settings.Confirm
import io.github.loopholetv.ui.settings.PillButton
import io.github.loopholetv.ui.settings.ToggleRow
import io.github.loopholetv.ui.setup.PAD_GRID_WIDTH
import io.github.loopholetv.ui.setup.PAD_KEY_WIDTH
import io.github.loopholetv.ui.theme.LoopholeTheme
import io.github.loopholetv.ui.guide.RailItem
import io.github.loopholetv.ui.guide.RailProfile
import io.github.loopholetv.ui.guide.RailButton
import io.github.loopholetv.ui.profile.ProfilePickerBody
import io.github.loopholetv.ui.profile.ProfileColours
import io.github.loopholetv.ui.settings.NameField
import io.github.loopholetv.ui.settings.ProfileEditorPage
import io.github.loopholetv.ui.settings.ProfilesPage
import io.github.loopholetv.ui.common.rememberTypingState
import io.github.loopholetv.data.profile.ProfileId
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.focusable
import androidx.compose.ui.focus.focusRequester
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import io.github.loopholetv.ui.theme.panelAlphas
import io.github.loopholetv.ui.vod.SeasonTabs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The longest translations (German, French, Polish) in the tightest spots, at Normal and Extra
 * large text: nothing is cut off, and nothing leaves its container. Each spot is the real composable
 * in the width it really gets.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w960dp-h540dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LongTextFitTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val main = io.github.loopholetv.ui.MainDispatcherRule()
    @get:Rule val tmp = org.junit.rules.TemporaryFolder()

    private class Spot(
        val key: String,
        val width: Dp?,
        val scrolls: Boolean = false,
        val cutByDesign: Boolean = false,
        /** The most lines this spot's texts may take, when it differs from the call's. */
        val maxLines: Int? = null,
        val height: Dp? = null,
        /** Texts that were already cut at this spot before the new screens; only the new ones are held to fit. */
        val cutOk: (String) -> Boolean = { false },
        val content: @Composable () -> Unit,
    )

    private class Shown(val language: AppLanguage, val size: TextSize, val spots: List<Spot>)

    private var shown by mutableStateOf(Shown(AppLanguage.ENGLISH, TextSize.NORMAL, emptyList()))
    private var hosted = false

    private val sizes = listOf(TextSize.NORMAL, TextSize.EXTRA_LARGE)

    private fun strings(lang: String) =
        if (lang == "en") StringsXml.english().strings else StringsXml.parse(StringsXml.file("values-$lang")).strings

    /** Fills the placeholders of a label with a sample number. */
    private fun sample(text: String) = text.replace(Regex("""%(\d+\$)?[ds]"""), "12")

    private fun textNodes(node: SemanticsNode): List<SemanticsNode> =
        (if (SemanticsActions.GetTextLayoutResult in node.config) listOf(node) else emptyList()) + node.children.flatMap(::textNodes)

    /** The node's own size and place: `boundsInRoot` is cut to what its parents show, which would hide an overflow. */
    private fun unclipped(node: SemanticsNode) = Rect(node.positionInRoot, node.size.toSize())

    /** The word a line break falls inside, if any: a break must come after whitespace, a hyphen or a slash. */
    private fun brokenWord(layout: TextLayoutResult): String? {
        val text = layout.layoutInput.text.text
        for (i in 0 until layout.lineCount - 1) {
            val end = layout.getLineEnd(i)
            val before = text.getOrNull(end - 1) ?: continue
            if (!before.isWhitespace() && before != '-' && before != '/' && before != '\u00AD') return text.substring(layout.getLineStart(i), end) + "|" + text.substring(end).take(8)
        }
        return null
    }

    private fun layoutOf(node: SemanticsNode): TextLayoutResult {
        val out = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action!!(out)
        return out.single()
    }

    /** What is wrong with each spot: text that is cut, too many lines, or outside its container. */
    private fun problems(lang: String, size: TextSize, spots: List<Spot>, maxLines: Int = 2): List<String> {
        shown = Shown(AppLanguage.entries.first { it.tag == lang }, size, spots)
        if (!hosted) {
            hosted = true
            compose.setContent {
                val now = shown
                LoopholeTheme(AppearanceSettings(language = now.language, textSize = now.size)) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        now.spots.forEach { s -> Box((s.width?.let { Modifier.width(it) } ?: Modifier).let { m -> s.height?.let { m.height(it) } ?: m }.testTag(s.key)) { s.content() } }
                    }
                }
            }
        }
        compose.waitForIdle()
        return buildList {
            for (s in spots) {
                val container = compose.onNodeWithTag(s.key, useUnmergedTree = true).fetchSemanticsNode()
                val box = unclipped(container)
                if (textNodes(container).isEmpty()) add("$lang ${size.name} ${s.key}: shows no text")
                for (node in textNodes(container)) {
                    val layout = layoutOf(node)
                    val text = layout.layoutInput.text.text
                    val where = "$lang ${size.name} ${s.key}: \"$text\""
                    if (layout.hasVisualOverflow && !s.cutByDesign && !s.cutOk(text)) add("$where is cut off")
                    brokenWord(layout)?.takeUnless { s.cutOk(text) }?.let { add("$where breaks inside the word \"$it\"") }
                    if (layout.lineCount > (s.maxLines ?: maxLines)) add("$where takes ${layout.lineCount} lines")
                    val b = unclipped(node)
                    if (!s.scrolls && (b.left < box.left - 0.5f || b.right > box.right + 0.5f || b.bottom > box.bottom + 0.5f || b.top < box.top - 0.5f)) {
                        add("$where is outside its container")
                    }
                }
            }
        }
    }

    private fun labels(lang: String, suffix: String) = strings(lang).filterKeys { it.endsWith(suffix) }.mapValues { sample(it.value) }

    @Test fun newScreensFitInGermanFrenchPolish() = assertEquals("", newScreensProblems(listOf("de", "fr", "pl")).joinToString("\n"))

    @Test fun newScreensFitInEveryLanguage() = assertEquals("", newScreensProblems(LANGUAGES).joinToString("\n"))

    @Test fun longTranslationsFitTightSpots() {
        val found = buildList {
            for (lang in LANGUAGES) for (size in sizes) {
                addAll(pillsFit(lang, size))
                addAll(tabsFit(lang, size))
                addAll(quickTilesFit(lang, size))
                addAll(padKeysFit(lang, size))
                addAll(rowsFit(lang, size))
            }
        }
        assertEquals("", found.joinToString("\n"))
    }

    // The settings panel is the narrowest place a button sits: 35% of the screen, less its padding.
    private val panel = 280.dp

    private fun pillsFit(lang: String, size: TextSize): List<String> {
        val actions = labels(lang, "_action")
        val spots = actions.map { (name, label) -> Spot("pill:$name", panel) { PillButton(label) {} } } +
            actions.map { (name, label) -> Spot("confirm:$name", panel) { Confirm("?", label, {}, {}) } }
        return problems(lang, size, spots)
    }

    private fun tabsFit(lang: String, size: TextSize): List<String> {
        val t = strings(lang)
        val seasons = List(12) { n -> UiText.Raw(t.getValue("vod_season_tab").replace(Regex("""%(\d+\$)?d"""), "${n + 1}")) } + UiText.Raw(t.getValue("vod_other_tab"))
        val selected = FocusRequester()
        return problems(lang, size, listOf(Spot("tabs", 864.dp, scrolls = true) { SeasonTabs(seasons, 0, selected) {} }), maxLines = 1)
    }

    private fun quickTilesFit(lang: String, size: TextSize): List<String> {
        // The tiles as the menu builds them: with their values, and the labels that change with the state.
        val entries = quickEntries(QuickItem.entries, QuickValues()) +
            quickEntries(listOf(QuickItem.FAVOURITE, QuickItem.CAST, QuickItem.RECORD, QuickItem.MULTIVIEW), QuickValues(favourite = true, casting = true, recording = true)) +
            quickEntries(listOf(QuickItem.PAUSE), QuickValues(pauseOffForNow = true)) +
            quickEntries(listOf(QuickItem.PAUSE), QuickValues(pauseAvailable = true))
        val spots = entries.mapIndexed { i, entry ->
            Spot("tile:${entry.item}:$i", null) {
                QuickTile(entry = entry, alphas = panelAlphas(AppearanceSettings().panelOpacity), modifier = Modifier, onClick = {})
            }
        }
        return problems(lang, size, spots, maxLines = 3)
    }

    private fun padKeysFit(lang: String, size: TextSize): List<String> {
        val t = strings(lang)
        val keys = listOf("setup_pad_delete_action", "common_ok_action")
        val spots = keys.map { k -> Spot("pad:$k", null) { PadButton(t.getValue(k), highlighted = true, width = PAD_KEY_WIDTH) } } +
            Spot("pad:cancel", null) { PadButton(t.getValue("common_cancel_action"), highlighted = true, minWidth = PAD_KEY_WIDTH) } +
            Spot("pad:forgot", null) { PadButton(t.getValue("parental_forgot_pin_action"), highlighted = true, width = PAD_GRID_WIDTH) } +
            Spot("pad:confirm", null) {
                Column {
                    PadButton(t.getValue("common_remove_action"), highlighted = true)
                    PadButton(t.getValue("common_cancel_action"), highlighted = false)
                }
            }
        return problems(lang, size, spots)
    }

    private fun rowsFit(lang: String, size: TextSize): List<String> {
        val t = strings(lang)
        val spots = listOf("settings_remote_media_keys").map { k -> Spot("toggle:$k", panel) { ToggleRow(t.getValue(k), true, {}) } } +
            Spot("value", panel, cutByDesign = true) { ActionRow("Label", {}, trailing = LONG_VALUE) }
        val found = problems(lang, size, spots, maxLines = 6)
        return found + valueEllipsises(lang)
    }

    private fun valueEllipsises(lang: String): List<String> {
        val node = compose.onNodeWithTag("value", useUnmergedTree = true).fetchSemanticsNode()
        val layout = textNodes(node).map(::layoutOf).single { it.layoutInput.text.text == LONG_VALUE }
        return if (layout.lineCount == 1 && layout.isLineEllipsized(0)) emptyList() else listOf("$lang: a long row value takes ${layout.lineCount} lines instead of one ending in an ellipsis")
    }

    // ---- Profiles ----

    private val germanDutchPolish = listOf("de", "nl", "pl")

    @Test fun profilesFitInGermanDutchPolish() {
        val found = buildList {
            for (lang in germanDutchPolish) for (size in sizes) {
                ProfileScreenFixture(main, tmp.newFolder()).use { addAll(profileScreensFit(it, lang, size)) }
            }
        }
        assertEquals("", found.joinToString("\n"))
    }

    private fun profileScreensFit(fixture: ProfileScreenFixture, lang: String, size: TextSize): List<String> {
        val t = strings(lang)
        val longName = ProfileScreenFixture.LONG_NAME
        val hinted = fixture.viewModel(hint = true)
        val kidsId = fixture.make(longName.dropLast(1) + "K", kids = true)
        val annaId = fixture.make(longName.dropLast(1) + "A", colour = 2)
        repeat(4) { fixture.make(longName.dropLast(1) + it, colour = 3) }
        val full = fixture.viewModel(active = annaId)
        val noPin = fixture.viewModel(active = annaId, hasPin = false)
        waitForProfiles(full, noPin, hinted)
        val spots = listOf(
            Spot("profiles:list", panel, scrolls = true, maxLines = 4, height = 1400.dp) { WithPins(fixture) { ProfilesPage(full, null, {}, { _, _ -> }) } },
            Spot("profiles:hint", panel, scrolls = true, maxLines = 4, height = 1400.dp) { WithPins(fixture) { ProfilesPage(hinted, null, {}, { _, _ -> }) } },
            Spot("profile:page", panel, scrolls = true, maxLines = 8, height = 900.dp) { WithPins(fixture) { ProfileEditorPage(annaId, full, null, {}, {}) } },
            Spot("profile:noPin", panel, scrolls = true, maxLines = 8, height = 900.dp) { WithPins(fixture) { ProfileEditorPage(annaId, noPin, null, {}, {}) } },
            Spot("profile:kids", panel, scrolls = true, maxLines = 8, height = 900.dp) { WithPins(fixture) { ProfileEditorPage(kidsId, full, null, {}, {}) } },
            Spot("profile:main", panel, scrolls = true, maxLines = 8, height = 900.dp) { WithPins(fixture) { ProfileEditorPage(ProfileId.MAIN, full, null, {}, {}) } },
            Spot("profile:delete", panel, maxLines = 6) {
                Confirm(stringResource(R.string.profile_delete_confirm, longName), stringResource(R.string.common_delete_action), {}, {})
            },
            Spot("profile:hintOnly", panel, maxLines = 4) { Text(t.getValue("profile_first_hint")) },
        ) + problemTexts(t).mapIndexed { i, text ->
            Spot("profile:problem$i", panel, scrolls = true, maxLines = 4) { NameField(rememberTypingState(), "x", {}, UiText.Raw(text), remember { FocusRequester() }, {}) }
        }
        val found = problems(lang, size, spots, maxLines = 4)
        return found + pickerFits(lang, size, t) + railFits(lang, size) + linkedUpdateLineFits(lang, size)
    }

    @Composable
    private fun WithPins(fixture: ProfileScreenFixture, content: @Composable () -> Unit) =
        androidx.compose.runtime.CompositionLocalProvider(io.github.loopholetv.ui.parental.LocalPinPrompter provides fixture.prompter, content = content)

    /** What the name field says when a name is refused, in this language. */
    private fun problemTexts(t: Map<String, String>) = listOf(
        "profile_name_taken_value", "profile_name_invalid_value", "profile_name_empty_value", "profile_name_characters_value",
        "profile_kids_last_nonkids_value", "profile_kids_set_pin_first_value", "profile_kids_needs_pin_value", "profile_delete_unavailable_value",
    ).map { t.getValue(it) }

    private fun waitForProfiles(vararg models: io.github.loopholetv.ui.settings.ProfilesViewModel) {
        compose.waitUntil(10_000) { models.all { it.state.value.loaded && it.state.value.rows.size >= 2 } }
    }

    /** Eight profiles with names at the limit in two rows: names end in an ellipsis on one line; the Kids tag and the title are whole. */
    private fun pickerFits(lang: String, size: TextSize, t: Map<String, String>): List<String> {
        val entries = ProfileScreenFixture.entries(false, true, false, true, false, true, false, true)
        val spot = Spot("picker", 960.dp, scrolls = true, cutByDesign = true, maxLines = 1, height = 540.dp) {
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
            ProfilePickerBody(entries, entries.first().id, focus) {}
        }
        val found = problems(lang, size, listOf(spot), maxLines = 1)
        val node = compose.onNodeWithTag("picker", useUnmergedTree = true).fetchSemanticsNode()
        val kidsLabel = t.getValue("profile_kids_label")
        val title = t.getValue("profile_picker_title")
        return found + buildList {
            val layouts = textNodes(node).map(::layoutOf)
            for (layout in layouts) {
                val text = layout.layoutInput.text.text
                val whole = text == kidsLabel || text == title
                if (whole && layout.hasVisualOverflow) add("$lang ${size.name} picker: \"$text\" is cut off")
                if (layout.lineCount != 1) add("$lang ${size.name} picker: \"$text\" takes ${layout.lineCount} lines")
            }
            val tags = layouts.count { it.layoutInput.text.text == kidsLabel }
            if (tags != 4) add("$lang ${size.name} picker: $tags Kids tags are shown, not 4")
        }
    }

    /** The Switch profile item in the open rail: its label fits the width the rail gives it (210dp less its 6dp of padding a side). */
    private fun railFits(lang: String, size: TextSize): List<String> {
        val label = strings(lang).getValue("profile_switch_action")
        val spot = Spot("rail", 198.dp, maxLines = 1) {
            RailButton(RailItem.PROFILE, label, current = false, avatar = RailProfile(ProfileColours.of(1), ProfileScreenFixture.LONG_NAME), expanded = true, onClick = {}, modifier = Modifier)
        }
        return problems(lang, size, listOf(spot), maxLines = 1)
    }

    /** A TV that predates profiles gets an update line with its long name; the row shows both lines. */
    private fun linkedUpdateLineFits(lang: String, size: TextSize): List<String> {
        val tv = LinkedTvStatus("old", ProfileScreenFixture.LONG_NAME, LinkedTvState.IN_STEP, now - 5_000, peerSync = 1)
        val vm = settingsVm(MutableStateFlow(AppSettings()), listOf(tv), liveProfiles = 3)
        val spot = Spot("linked:update", panel, scrolls = true, maxLines = 4, height = 600.dp) { LinkedPage(vm) }
        return problems(lang, size, listOf(spot), maxLines = 4)
    }

    // ---- Linked TVs, linking, and Pause live TV ----

    private fun settingsVm(settings: MutableStateFlow<AppSettings>, tvs: List<LinkedTvStatus>, liveProfiles: Int = 1) = SettingsViewModel(
        playlists = flowOf(emptyList()),
        channelCounts = flowOf(emptyMap()),
        epgStatus = { flowOf(null) },
        refreshPlaylist = { _, _ -> error("unused") },
        deletePlaylist = {},
        refreshEpg = { _, _ -> error("unused") },
        stopPlayback = {},
        xtreamEpgUrl = { "" },
        settings = settings,
        updateSettings = { t -> settings.update(t) },
        lockCounts = flowOf(LockCounts(0, 0, 0, 0)),
        removeAllLocks = {},
        linked = MutableStateFlow(true),
        linkedTvs = MutableStateFlow(tvs),
        internalFreeBytes = { 8_000_000_000L },
        liveProfiles = flowOf(liveProfiles),
    )

    private val now = 1_000_000_000_000L

    private fun linkedTv(id: String, name: String, state: LinkedTvState, agoMs: Long?) = LinkedTvStatus(id, name, state, agoMs?.let { now - it })

    private fun newScreensProblems(languages: List<String>): List<String> = buildList {
        for (lang in languages) for (size in sizes) {
            addAll(linkScreensFit(lang, size))
            addAll(linkedTvsFit(lang, size))
            addAll(tvMenuLinkFits(lang, size))
            addAll(playbackPauseFits(lang, size))
            addAll(pauseBarAndMessagesFit(lang, size))
        }
    }

    private val screen = 864.dp

    private fun linkScreensFit(lang: String, size: TextSize): List<String> {
        val t = strings(lang)
        val peer = "Living room Shield"
        val pad = CodePad({}, {})
        val notNow = FocusRequester()
        val spots = listOf(
            Spot("link:code", screen, maxLines = 3) { LinkCodeScreen(peer, "Bedroom Fire Stick", "1234", leavesGroup = true) },
            Spot("link:enter", screen, maxLines = 3) { LinkEntryScreen(peer, wrongCodes = 0, pad = pad) },
            Spot("link:enterWrong", screen, maxLines = 3) { LinkEntryScreen(peer, wrongCodes = 2, pad = pad) },
            Spot("link:enterLeaves", screen, maxLines = 4) { LinkEntryScreen(peer, wrongCodes = 0, pad = pad, otherLeaves = true) },
            // The request card is 420 wide with 24 of padding on each side.
            Spot("link:request", 372.dp, maxLines = 3) {
                LinkRequestBody(LinkState.Requested(peer, leavesGroup = true), {}, {}, notNow)
            },
            Spot("link:working", screen, maxLines = 3) { Text(t.getValue("link_waiting_other_tv")) },
        ) + listOf("link_failed_cancelled", "link_failed_expired", "link_failed_wrong_codes", "link_failed_offline", "link_failed_older_version",
            "link_failed_busy", "link_failed_declined", "link_failed_throttled").map { k ->
            Spot("link:$k", screen, maxLines = 3) { Text(t.getValue(k)) }
        }
        return problems(lang, size, spots, maxLines = 3)
    }

    private fun linkedTvsFit(lang: String, size: TextSize): List<String> {
        val states = listOf(
            linkedTv("a", "Shield", LinkedTvState.IN_STEP, 5_000),
            linkedTv("b", "Shield", LinkedTvState.IN_STEP, 12 * 60_000L),
            linkedTv("c", "Shield", LinkedTvState.IN_STEP, 12 * 3_600_000L),
            linkedTv("d", "Shield", LinkedTvState.OFFLINE, 12 * 86_400_000L),
            linkedTv("e", "Shield", LinkedTvState.OFF, 12 * 60_000L),
            linkedTv("f", "Shield", LinkedTvState.NEEDS_UPDATE, null),
            linkedTv("g", "Shield", LinkedTvState.OFFLINE, null),
        )
        val long = linkedTv("long", LONG_VALUE, LinkedTvState.IN_STEP, 5_000)
        val vm = settingsVm(MutableStateFlow(AppSettings()), states)
        val longVm = settingsVm(MutableStateFlow(AppSettings()), listOf(long))
        val unlinked = SettingsViewModel(
            playlists = flowOf(emptyList()), channelCounts = flowOf(emptyMap()), epgStatus = { flowOf(null) },
            refreshPlaylist = { _, _ -> error("unused") }, deletePlaylist = {}, refreshEpg = { _, _ -> error("unused") },
            stopPlayback = {}, xtreamEpgUrl = { "" }, settings = MutableStateFlow(AppSettings()), updateSettings = {},
            lockCounts = flowOf(LockCounts(0, 0, 0, 0)), removeAllLocks = {}, linked = MutableStateFlow(false),
        )
        val spots = listOf(
            Spot("linked:page", panel, scrolls = true, maxLines = 3, height = 1500.dp) { LinkedPage(vm) },
            Spot("linked:long", panel, scrolls = true, cutByDesign = true, maxLines = 3, height = 600.dp) { LinkedPage(longVm) },
            Spot("linked:none", panel, scrolls = true, maxLines = 9, height = 600.dp) { LinkedPage(unlinked) },
            Spot("linked:confirm", panel, maxLines = 6) {
                Confirm(strings(lang).getValue("link_unlink_prompt"), strings(lang).getValue("link_unlink_confirm_action"), {}, {})
            },
        )
        val found = problems(lang, size, spots, maxLines = 3)
        return found + longNameEllipsises(lang)
    }

    @Composable
    private fun LinkedPage(vm: SettingsViewModel) {
        val ui by vm.state.collectAsState()
        LinkedTvsPage(ui, vm, onLinkAnother = {}, nowMs = { now }, tickMs = 0)
    }

    /** A TV name three times as long as its column ends in an ellipsis on one line. */
    private fun longNameEllipsises(lang: String): List<String> {
        val node = compose.onNodeWithTag("linked:long", useUnmergedTree = true).fetchSemanticsNode()
        val layout = textNodes(node).map(::layoutOf).single { it.layoutInput.text.text == LONG_VALUE }
        return if (layout.lineCount == 1 && layout.isLineEllipsized(0)) emptyList() else listOf("$lang: a long TV name takes ${layout.lineCount} lines instead of one ending in an ellipsis")
    }

    private fun tvMenuLinkFits(lang: String, size: TextSize): List<String> {
        val t = strings(lang)
        val linkTexts = setOf("link_this_tv_action", "link_update_other_tv", "link_linked_value").map { t.getValue(it) }
        val spots = LinkOffer.entries.map { offer ->
            Spot("tvmenu:$offer", panel, scrolls = true, maxLines = 4, height = 400.dp, cutOk = { it !in linkTexts }) {
                TvMenuList(TvMenu("p", "Living room Shield", listOf(TvAction.COPY_FROM, TvAction.SEND_TO, TvAction.LINK), null, offer), {})
            }
        }
        return problems(lang, size, spots)
    }

    private fun playbackPauseFits(lang: String, size: TextSize): List<String> {
        val t = strings(lang)
        val pauseHint = t.getValue("pause_live_hint")
        val hints = t.filterKeys { it.endsWith("_hint") || it.startsWith("settings_playback_") }.values.toSet() - pauseHint
        val spots = listOf(StorageKind.INTERNAL, StorageKind.USB).map { kind ->
            val settings = MutableStateFlow(AppSettings(recordStorage = kind, playback = PlaybackSettings(pauseLive = true, pauseWhere = PauseWhere.TV)))
            val vm = settingsVm(settings, emptyList())
            // The hints are cut after four lines by design; the Pause live TV hint is held to fit at Normal text only,
            // where the older hints fit too.
            Spot("playback:$kind", panel, scrolls = true, maxLines = 4, height = 1800.dp, cutOk = { it in hints || (size != TextSize.NORMAL && it == pauseHint) }) {
                val ui by vm.state.collectAsState()
                PlaybackPage(ui, vm, focusKey = null, onFocusConsumed = {}, pipSupported = true)
            }
        }
        return problems(lang, size, spots, maxLines = 4)
    }

    private fun pauseBarAndMessagesFit(lang: String, size: TextSize): List<String> {
        val t = strings(lang)
        val bars = listOf(
            pauseBarUi(bufferedMs = 30 * 60_000L, behindLiveMs = 29 * 60_000L + 1),
            pauseBarUi(bufferedMs = 30 * 60_000L, behindLiveMs = 0),
        ).mapIndexed { i, bar ->
            Spot("pausebar:$i", screen, maxLines = 1) { CatchupBar(bar.toCatchupBar(paused = true), TransportButton.PLAY_PAUSE, {}) }
        }
        val messages = listOf("pause_not_enough_space", "pause_off_for_now", "pause_limit_reached", "pause_unavailable_here").map { k ->
            // The message sits over the picture, with the screen's side margins.
            Spot("pausemsg:$k", screen, maxLines = 2) { MessageBadge(t.getValue(k)) }
        }
        return problems(lang, size, bars + messages)
    }


    // ---- Multiview ----

    @Test fun multiviewFitsInGermanDutchPolish() = assertEquals("", multiviewProblems(listOf("de", "nl", "pl")).joinToString("\n"))

    @Test fun multiviewFitsInEveryLanguage() = assertEquals("", multiviewProblems(LANGUAGES).joinToString("\n"))

    private fun multiviewProblems(languages: List<String>): List<String> = buildList {
        for (lang in languages) for (size in sizes) {
            addAll(multiviewCellsFit(lang, size))
            addAll(multiviewScreenFits(lang, size))
            addAll(multiviewMenuAndTileFit(lang, size))
            addAll(multiviewPickerFits(lang, size))
        }
    }

    // A 2x2 grid on a 960 by 540 screen: each cell is about 430 wide.
    private val cell = 430.dp
    private val cellHeight = 242.dp

    private fun tileUi(status: TileStatus, name: String? = "Sport 1", sound: Boolean = false, recording: Boolean = false, inProgress: Boolean = false) =
        TileUi(1, if (recording) TileSource.Recording(1) else TileSource.Live(1, 1), status, name?.let { UiText.Raw(it) }, sound, recording, inProgress)

    private fun multiviewCellsFit(lang: String, size: TextSize): List<String> {
        val messages: List<Pair<String, TileStatus>> = listOf(
            R.string.multiview_provider_refused, R.string.multiview_picture_not_started, R.string.multiview_error_denied,
            R.string.multiview_error_not_found, R.string.multiview_error_unreachable, R.string.multiview_error_cant_open,
            R.string.multiview_error_portal_limit, R.string.multiview_error_portal_login, R.string.multiview_no_more_pictures,
            R.string.multiview_channel_not_supported, R.string.multiview_format_unsupported, R.string.multiview_recording_gone,
        ).map { resourceName(it) to (TileStatus.Message(UiText.Res(it)) as TileStatus) } + listOf(
            "limit:1" to TileStatus.Message(UiText.Plural(R.plurals.multiview_limit_reached, 1)),
            "limit:3" to TileStatus.Message(UiText.Plural(R.plurals.multiview_limit_reached, 3)),
            // The second line of the limit message: the default-limit hint, then the recordings using connections.
            "limit:hint" to TileStatus.Message(
                UiText.Plural(R.plurals.multiview_limit_reached, 1),
                details = listOf(UiText.Res(R.string.multiview_limit_default_hint)),
            ),
            "limit:recordings" to TileStatus.Message(
                UiText.Plural(R.plurals.multiview_limit_reached, 2),
                details = listOf(UiText.Plural(R.plurals.multiview_limit_recordings, 1)),
            ),
            "closed" to TileStatus.Closed(UiText.Res(R.string.multiview_closed_for_recording)),
            "ended" to TileStatus.Ended(UiText.Res(R.string.multiview_recording_finished)),
        )
        val spots = listOf(
            // The strip: the REC dot and word, the name and the speaker all share one line.
            Spot("cell:strip", cell, maxLines = 1, height = cellHeight) {
                PictureCell(tileUi(TileStatus.Playing, sound = true, recording = true, inProgress = true), 1, 4, focused = true, modifier = Modifier.size(cell, cellHeight))
            },
            Spot("cell:stripLive", cell, maxLines = 1, height = cellHeight) {
                PictureCell(tileUi(TileStatus.Playing, sound = true), 1, 4, focused = false, modifier = Modifier.size(cell, cellHeight))
            },
        ) + messages.map { (key, status) ->
            Spot("cell:$key", cell, maxLines = 4, height = cellHeight) {
                PictureCell(tileUi(status), 1, 4, focused = true, modifier = Modifier.size(cell, cellHeight))
            }
        } + listOf(
            Spot("cell:add", cell, maxLines = 4, height = cellHeight) { AddCell(null, true, Modifier.size(cell, cellHeight)) },
            Spot("cell:addOne", cell, maxLines = 4, height = cellHeight) {
                AddCell(UiText.Res(R.string.multiview_one_picture_only), false, Modifier.size(cell, cellHeight))
            },
            Spot("cell:addUpTo2", cell, maxLines = 4, height = cellHeight) {
                AddCell(UiText.Plural(R.plurals.multiview_up_to_pictures, 2), false, Modifier.size(cell, cellHeight))
            },
            Spot("cell:addUpTo3", cell, maxLines = 4, height = cellHeight) {
                AddCell(UiText.Plural(R.plurals.multiview_up_to_pictures, 3), false, Modifier.size(cell, cellHeight))
            },
        )
        return problems(lang, size, spots, maxLines = 4)
    }

    private fun multiviewScreenFits(lang: String, size: TextSize): List<String> {
        fun tile(i: Int, sound: Boolean = false) = TileUi(i, TileSource.Live(i.toLong(), 1), TileStatus.Playing, UiText.Raw("Sport $i"), sound, false)
        fun grid(count: Int, notice: UiText?) = MultiviewUi(List(count) { tile(it + 1, it == 0) }, 0, 0, 4, notice)
        val notices = listOf(
            "locked" to UiText.Res(R.string.multiview_locked_closed),
            "noMore" to UiText.Res(R.string.multiview_no_more_pictures),
            "upTo" to UiText.Plural(R.plurals.multiview_up_to_pictures, 2),
        )
        // The hint and the notice are single lines on the whole screen; the hint gives way at larger text.
        val screens = notices.map { (key, notice) ->
            Spot("screen:$key", 960.dp, maxLines = 1, height = 540.dp) {
                MultiviewScreen(grid(2, notice), onFocus = {}, onOk = {}, onOptions = {}, onBack = {})
            }
        } + Spot("screen:four", 960.dp, maxLines = 1, height = 540.dp) {
            MultiviewScreen(grid(4, UiText.Res(R.string.multiview_locked_closed)), onFocus = {}, onOk = {}, onOptions = {}, onBack = {})
        }
        // The card over the grid in the sleep timer's last 30 seconds.
        val warning = Spot("screen:sleepWarning", screen, maxLines = 2) { SleepWarning(secondsLeft = 30) }
        return problems(lang, size, screens + warning, maxLines = 1) + hintShownAtNormalText(lang, size)
    }

    /** At Normal and Small text the two-picture hint is shown, on one line; larger text hides it. */
    private fun hintShownAtNormalText(lang: String, size: TextSize): List<String> {
        if (size != TextSize.NORMAL) return emptyList()
        val hint = strings(lang).getValue("multiview_hint")
        val node = compose.onNodeWithTag("screen:locked", useUnmergedTree = true).fetchSemanticsNode()
        return if (textNodes(node).any { it.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { t -> t.text } == hint }) emptyList() else listOf("$lang: the hint is not shown at Normal text")
    }

    private fun multiviewMenuAndTileFit(lang: String, size: TextSize): List<String> {
        val menu = quickEntries(GRID_ITEMS.toList(), QuickValues())
        val tiles = menu.mapIndexed { i, entry ->
            Spot("gridmenu:${entry.item}:$i", null) {
                QuickTile(entry = entry, alphas = panelAlphas(AppearanceSettings().panelOpacity), modifier = Modifier, onClick = {})
            }
        }
        val stop = quickEntries(listOf(QuickItem.MULTIVIEW), QuickValues(casting = true)).single()
        val stopTile = Spot("quicktile:stopCasting", null) {
            QuickTile(entry = stop, alphas = panelAlphas(AppearanceSettings().panelOpacity), modifier = Modifier, onClick = {})
        }
        val found = problems(lang, size, tiles + stopTile, maxLines = 3)
        // The label takes one line and the value, at most, two.
        val value = strings(lang).getValue("multiview_stop_casting_value")
        val node = compose.onNodeWithTag("quicktile:stopCasting", useUnmergedTree = true).fetchSemanticsNode()
        val lines = textNodes(node).map(::layoutOf)
        val valueLines = lines.singleOrNull { it.layoutInput.text.text == value }?.lineCount ?: 0
        val labelLines = lines.filter { it.layoutInput.text.text != value }.sumOf { it.lineCount }
        val shape = if (valueLines in 1..2 && labelLines == 1) emptyList() else listOf("$lang ${size.name}: the Multiview tile takes $labelLines line(s) for the label and $valueLines for \"$value\"")
        return found + shape
    }

    private val pickerSource = FakePickerSource().apply {
        lists[ChannelScope.All] = listOf(pickerChannel(1, "Sport 1"), pickerChannel(2, "Sport 2"), pickerChannel(3, "Sport 3"))
        recordingRows.value = listOf(pickerRecording(5, title = "Evening film"), pickerRecording(6, title = "Live match", state = RecordingState.RECORDING))
    }
    private val pickerGrid = MutableStateFlow(MultiviewUi(emptyList(), null, null, 4, null))
    private val pickerVm by lazy {
        PickerViewModel(
            ChannelScope.All, pickerSource, pickerGrid, PickerMode.Add, MutableStateFlow(false), { _, _ -> false },
            clock = { pickerT0 }, zone = ZoneOffset.UTC,
        )
    }

    private fun multiviewPickerFits(lang: String, size: TextSize): List<String> {
        val picker = Spot("picker", 960.dp, scrolls = true, maxLines = 1, height = 540.dp) {
            AddPicturePicker(pickerVm, onPicked = {}, onClose = {})
        }
        // The rows come in from the list a moment after the first frame.
        problems(lang, size, listOf(picker), maxLines = 1)
        compose.waitUntil(5_000) { compose.onAllNodes(androidx.compose.ui.test.hasText("Sport 1")).fetchSemanticsNodes().isNotEmpty() }
        return problems(lang, size, listOf(picker), maxLines = 1)
    }

    private fun resourceName(id: Int): String = compose.activity.resources.getResourceEntryName(id)

    private companion object {
        val LANGUAGES = listOf("en", "de", "fr", "pl", "es", "it", "pt", "nl", "tr", "ar")

        const val LONG_VALUE = "A value that is far longer than the column it sits in, going on and on and on and on"
    }
}
