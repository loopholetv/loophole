package io.github.loopholetv.i18n

import android.content.Context
import android.os.LocaleList
import android.view.View
import android.widget.Button
import androidx.activity.ComponentActivity
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.toPixelMap
import androidx.paging.PagingData
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.test.core.app.ApplicationProvider
import io.github.loopholetv.R
import io.github.loopholetv.data.db.ChannelEntity
import io.github.loopholetv.data.db.ProgrammeEntity
import io.github.loopholetv.data.repo.guideKey
import io.github.loopholetv.data.settings.AppLanguage
import io.github.loopholetv.data.settings.AppearanceSettings
import io.github.loopholetv.data.settings.PanelOpacity
import io.github.loopholetv.data.settings.TextSize
import io.github.loopholetv.record.ReminderOverlay
import io.github.loopholetv.record.ReminderPrompt
import io.github.loopholetv.ui.guide.FocusedProgramme
import io.github.loopholetv.ui.guide.GridActions
import io.github.loopholetv.ui.guide.GuideBodyPadding
import io.github.loopholetv.ui.guide.GuideFormat
import io.github.loopholetv.ui.guide.GuideFrame
import io.github.loopholetv.ui.guide.GuideGrid
import io.github.loopholetv.ui.guide.ProgrammeInfo
import io.github.loopholetv.ui.guide.ProgrammeSlice
import io.github.loopholetv.ui.guide.RailItem
import io.github.loopholetv.ui.guide.SideRail
import io.github.loopholetv.ui.guide.StripKeys
import io.github.loopholetv.ui.guide.TimeWindow
import io.github.loopholetv.ui.guide.initialWindow
import io.github.loopholetv.ui.guide.railItemsFor
import io.github.loopholetv.ui.player.CatchupBar
import io.github.loopholetv.ui.player.CatchupBarUi
import io.github.loopholetv.ui.player.DelayStepper
import io.github.loopholetv.ui.player.QuickEntry
import io.github.loopholetv.ui.player.QuickItem
import io.github.loopholetv.ui.player.QuickMenuUi
import io.github.loopholetv.ui.player.Tiles
import io.github.loopholetv.ui.player.TransportButton
import io.github.loopholetv.ui.common.TypingField
import io.github.loopholetv.ui.common.rememberTypingState
import io.github.loopholetv.ui.nav.SettingsPanelHost
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.stringResource
import io.github.loopholetv.data.db.LockCounts
import io.github.loopholetv.data.settings.AppSettings
import io.github.loopholetv.sync.LinkedTvState
import io.github.loopholetv.sync.LinkedTvStatus
import io.github.loopholetv.data.db.ChannelScope
import io.github.loopholetv.multiview.MultiviewUi
import io.github.loopholetv.multiview.TileSource
import io.github.loopholetv.multiview.TileStatus
import io.github.loopholetv.multiview.TileUi
import io.github.loopholetv.ui.multiview.AddPicturePicker
import io.github.loopholetv.ui.multiview.FakePickerSource
import io.github.loopholetv.ui.multiview.MULTIVIEW_ROOT_TAG
import io.github.loopholetv.ui.multiview.MULTIVIEW_TILE_TAG
import io.github.loopholetv.ui.multiview.MultiviewScreen
import io.github.loopholetv.ui.multiview.PickerMode
import io.github.loopholetv.ui.multiview.PickerViewModel
import io.github.loopholetv.ui.multiview.multiviewMenuItems
import io.github.loopholetv.ui.multiview.pickerChannel
import io.github.loopholetv.ui.multiview.pickerT0
import io.github.loopholetv.ui.link.LinkCodeScreen
import io.github.loopholetv.ui.link.LinkEntryScreen
import io.github.loopholetv.ui.player.MessageBadge
import io.github.loopholetv.ui.player.SEEK_TRACK_TAG
import io.github.loopholetv.ui.player.pauseBarUi
import io.github.loopholetv.ui.player.toCatchupBar
import io.github.loopholetv.ui.settings.LinkedTvsPage
import io.github.loopholetv.ui.settings.SettingsViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import io.github.loopholetv.ui.settings.SectionList
import io.github.loopholetv.ui.settings.SettingsPage
import io.github.loopholetv.ui.settings.titleRes
import io.github.loopholetv.ui.setup.CodePad
import io.github.loopholetv.ui.setup.PadKeys
import io.github.loopholetv.ui.setup.padKeyTag
import io.github.loopholetv.ui.theme.LocalLoopholeColors
import io.github.loopholetv.ui.theme.LoopholeTheme
import io.github.loopholetv.data.parental.KidsKit
import io.github.loopholetv.data.profile.ProfileId
import io.github.loopholetv.data.profile.ProfileName
import io.github.loopholetv.ui.guide.RailButton
import io.github.loopholetv.ui.guide.RailProfile
import io.github.loopholetv.ui.parental.PIN_OVERLAY_TAG
import io.github.loopholetv.ui.parental.PinPrompter
import io.github.loopholetv.ui.parental.PinPromptHost
import io.github.loopholetv.ui.parental.PinPurpose
import io.github.loopholetv.ui.profile.KIDS_TAG
import io.github.loopholetv.ui.profile.PickerEntry
import io.github.loopholetv.ui.profile.ProfileColours
import io.github.loopholetv.ui.profile.ProfilePickerBody
import io.github.loopholetv.ui.settings.ProfilesPage
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import org.junit.rules.TemporaryFolder
import io.github.loopholetv.ui.theme.panelAlphas
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.time.ZoneOffset

/** Arabic lays everything out right to left, except what reads the same way in every language. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RtlTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val main = io.github.loopholetv.ui.MainDispatcherRule()
    @get:Rule val tmp = TemporaryFolder()

    private fun appearance(language: AppLanguage, size: TextSize = TextSize.NORMAL) = AppearanceSettings(language = language, textSize = size)

    private fun channel(id: Long, name: String) = ChannelEntity(
        id = id, playlistId = 1, key = "k$id", number = 100 + id.toInt(), name = name, streamUrl = "http://x/$id",
        logo = null, groupTitle = "News", groupOrder = 0, sortOrder = id.toInt(), tvgId = null, tvgName = null,
        userAgent = null, referrer = null, catchupType = null, catchupDays = null, catchupSource = null,
        epgChannelId = "e$id",
    ).copy(guideEpgId = "e$id")

    private fun programme(epg: String, id: Long, from: Instant, to: Instant, title: String) = ProgrammeEntity(
        id = id, epgChannelId = epg, start = from, stop = to, title = title,
        subTitle = null, description = null, category = null, generation = 1,
    )

    private val now = Instant.parse("2026-01-01T10:10:00Z")
    private val window = initialWindow(now, ZoneOffset.UTC)
    private val news = "الأخبار"

    private fun at(minutes: Int): Instant = window.start.plusSeconds(minutes * 60L)

    private val channels = listOf(channel(1, "Channel One"), channel(2, "Channel Two"), channel(3, "Channel Three"))
    private val slice = ProgrammeSlice(
        keys = channels.mapNotNull { it.guideKey }.toSet(),
        range = TimeWindow(window.start, window.end),
        byKey = channels.associate { c ->
            c.guideKey!! to listOf(
                programme("e${c.id}", c.id * 10 + 1, at(0), at(30), if (c.id == 1L) news else "First ${c.id}"),
                programme("e${c.id}", c.id * 10 + 2, at(30), at(75), "Second ${c.id}"),
                programme("e${c.id}", c.id * 10 + 3, at(75), at(120), "Third ${c.id}"),
            )
        },
    )

    private class Snapshot(
        val rail: Rect,
        val strips: List<Rect>,
        val names: List<Rect>,
        val gridBelowHeader: List<Int>,
        val nowLineColumns: List<Int>,
    )

    private var language by mutableStateOf(AppLanguage.ENGLISH)
    private val groups = FocusRequester()

    private fun showGuide() {
        compose.setContent {
            LoopholeTheme(appearance(language)) {
                val accent = LocalLoopholeColors.current.accent
                val items = flowOf(PagingData.from(channels)).collectAsLazyPagingItems()
                val anchor = remember { mutableStateOf<Instant?>(null) }
                val keys = StripKeys(shift = { _, _ -> false }, exitLeft = { groups.requestFocus() })
                GuideFrame(Modifier.testTag("frame")) {
                    Box(Modifier.fillMaxSize().padding(GuideBodyPadding)) {
                        Row(Modifier.fillMaxSize()) {
                            Box(Modifier.width(60.dp).fillMaxHeight().focusRequester(groups).focusable().testTag("groups"))
                            GuideGrid(
                                channels = items,
                                slice = slice,
                                window = window,
                                now = now,
                                format = GuideFormat(is24Hour = true, zone = ZoneOffset.UTC),
                                listState = rememberLazyListState(),
                                focusRequester = remember { FocusRequester() },
                                focusTargetId = null,
                                focusPending = false,
                                anchor = anchor,
                                upFromTop = remember { FocusRequester() },
                                actions = GridActions({ _, _ -> }, { _, _ -> }, {}, {}, keys),
                                modifier = Modifier.testTag("grid"),
                            )
                        }
                    }
                    SideRail(
                        items = railItemsFor(films = true, shows = true, pin = false),
                        onSelect = {},
                        onFocused = {},
                        modifier = Modifier.testTag("rail"),
                    )
                }
                accentColor = accent
            }
        }
        compose.waitForIdle()
    }

    private var accentColor = androidx.compose.ui.graphics.Color.Unspecified

    private fun bounds(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot

    private fun snapshot(): Snapshot {
        val strips = compose.onAllNodesWithTag("guideStrip").fetchSemanticsNodes().map { it.boundsInRoot }
        val names = channels.map { compose.onNodeWithText(it.name).fetchSemanticsNode().boundsInRoot }
        val image = compose.onNodeWithTag("grid").captureToImage().toPixelMap()
        val headerPx = 64
        val pixels = buildList {
            for (y in headerPx until image.height) for (x in 0 until image.width) add(image[x, y].value.toLong().toInt())
        }
        val accent = accentColor
        val columns = (0 until image.width).filter { x -> (headerPx until image.height).count { y -> image[x, y] == accent } > 20 }
        return Snapshot(bounds("rail"), strips, names, pixels, columns)
    }

    @Test fun guideKeepsItsLayoutInArabic() {
        showGuide()
        val english = snapshot()
        language = AppLanguage.ARABIC
        compose.waitForIdle()
        val arabic = snapshot()

        assertEquals("the rail sits at the left edge", 0f, arabic.rail.left, 0.5f)
        assertEquals(english.rail, arabic.rail)
        assertEquals(3, arabic.strips.size)
        assertEquals("programme strips", english.strips, arabic.strips)
        assertEquals("channel column", english.names, arabic.names)
        assertTrue("the now-line is drawn", arabic.nowLineColumns.isNotEmpty())
        assertEquals("now-line", english.nowLineColumns, arabic.nowLineColumns)
        assertTrue("programme blocks and channel cells draw the same pixels", english.gridBelowHeader == arabic.gridBelowHeader)
    }

    @Test fun leftFromTheFirstProgrammeStillReachesTheGroups() {
        language = AppLanguage.ARABIC
        showGuide()
        compose.onAllNodesWithTag("guideStrip")[0].requestFocus()
        compose.waitForIdle()
        compose.onAllNodesWithTag("guideStrip")[0].performKeyInput { pressKey(Key.DirectionLeft) }
        compose.waitForIdle()
        compose.onNodeWithTag("groups").assertIsFocused()
    }

    private fun titleDirection(text: String): ResolvedTextDirection {
        val result = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(text).fetchSemanticsNode().config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(result)
        return result.single().getParagraphDirection(0)
    }

    @Test fun arabicTitlesInComposeTextShapeRightToLeft() {
        val channel = channels[0].copy(name = "قناة الأخبار")
        val title = programme("e1", 1, at(0), at(30), news)
        compose.setContent {
            LoopholeTheme(appearance(AppLanguage.ARABIC)) {
                GuideFrame {
                    ProgrammeInfo(FocusedProgramme(channel, title), now, GuideFormat(is24Hour = true, zone = ZoneOffset.UTC))
                }
            }
        }
        compose.waitForIdle()
        assertEquals(ResolvedTextDirection.Rtl, titleDirection(news))
    }

    @Test fun pinPadStaysOneTwoThree() {
        compose.setContent { LoopholeTheme(appearance(AppLanguage.ARABIC)) { PadKeys(CodePad({}, {})) } }
        compose.waitForIdle()
        val one = compose.onNodeWithTag(padKeyTag(0)).fetchSemanticsNode().boundsInRoot
        val two = compose.onNodeWithTag(padKeyTag(1)).fetchSemanticsNode().boundsInRoot
        val three = compose.onNodeWithTag(padKeyTag(2)).fetchSemanticsNode().boundsInRoot
        assertTrue("1 is left of 2, 2 left of 3: $one $two $three", one.right <= two.left && two.right <= three.left)
    }

    private val entries = listOf(QuickItem.SEARCH, QuickItem.CHANNELS, QuickItem.AUDIO).map { QuickEntry(it, UiText.Raw(it.name), null) }

    private var tileFocus by mutableStateOf(QuickItem.SEARCH)

    private fun showTiles(language: AppLanguage, entries: List<QuickEntry>, focus: QuickItem, size: TextSize = TextSize.NORMAL) {
        tileFocus = focus
        compose.setContent {
            LoopholeTheme(appearance(language, size)) {
                Tiles(QuickMenuUi(entries, tileFocus, null), panelAlphas(PanelOpacity.entries.first()), onPick = {}, onPosition = { _, _ -> })
            }
        }
        compose.waitForIdle()
    }

    private fun assertTileFocused(item: QuickItem) {
        compose.onNode(isFocused()).assert(hasText(item.name).or(hasAnyDescendant(hasText(item.name))))
    }

    private fun tileLeft(item: QuickItem) = compose.onNodeWithText(item.name).fetchSemanticsNode().boundsInRoot.left

    @Test fun listKeysMirrorInArabic() {
        showTiles(AppLanguage.ARABIC, entries, QuickItem.CHANNELS)
        assertTileFocused(QuickItem.CHANNELS)
        assertTrue("the first tile is at the right", tileLeft(QuickItem.SEARCH) > tileLeft(QuickItem.CHANNELS))
        compose.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionLeft) }
        compose.waitForIdle()
        assertTileFocused(QuickItem.AUDIO)
    }

    @Test fun listKeysKeepTheirOrderInEnglish() {
        showTiles(AppLanguage.ENGLISH, entries, QuickItem.CHANNELS)
        compose.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionLeft) }
        compose.waitForIdle()
        assertTileFocused(QuickItem.SEARCH)
    }

    private val many = QuickItem.entries.map { QuickEntry(it, UiText.Raw(it.name), null) }

    private fun rowWidth() = compose.onRoot().fetchSemanticsNode().boundsInRoot.width

    private fun tileBounds(item: QuickItem) =
        compose.onAllNodesWithText(item.name).fetchSemanticsNodes().singleOrNull()?.let { it.parent ?: it }?.let {
            Rect(it.positionInRoot, androidx.compose.ui.geometry.Size(it.size.width.toFloat(), it.size.height.toFloat()))
        }

    private fun cutTileIsBroughtWhole(language: AppLanguage) {
        showTiles(language, many, many.first().item, TextSize.EXTRA_LARGE)
        val width = rowWidth()
        val cut = many.map { it.item }.first { item -> tileBounds(item)?.let { it.left < 0f || it.right > width } == true }
        assertTrue("$language: ${cut.name} starts cut at the edge", tileBounds(cut)!!.let { it.left < 0f || it.right > width })
        tileFocus = cut
        compose.waitForIdle()
        assertTileFocused(cut)
        val tile = tileBounds(cut)!!
        assertTrue("$language: the focused tile $tile is inside 0..$width", tile.left >= 0f && tile.right <= width)
    }

    @Test fun aTileCutAtTheEdgeIsBroughtWholeInEnglish() = cutTileIsBroughtWhole(AppLanguage.ENGLISH)

    @Test fun aTileCutAtTheEdgeIsBroughtWholeInArabic() = cutTileIsBroughtWhole(AppLanguage.ARABIC)

    @Test fun theFirstAndLastTilesAreWholeWhenFocused() {
        for (language in listOf(AppLanguage.ENGLISH, AppLanguage.ARABIC)) {
            showTiles(language, many, many.last().item, TextSize.EXTRA_LARGE)
            assertTileFocused(many.last().item)
            val tile = tileBounds(many.last().item)!!
            assertTrue("$language: $tile", tile.left >= 0f && tile.right <= rowWidth())
            tileFocus = many.first().item
            compose.waitForIdle()
            val first = tileBounds(many.first().item)!!
            assertTrue("$language: $first", first.left >= 0f && first.right <= rowWidth())
            return
        }
    }

    private val bar = CatchupBarUi(
        title = UiText.Raw("News"), times = "20:00-21:00", elapsed = "12:34", total = "1:00:00", fraction = 0.2f,
        liveFraction = 0.5f, pendingFraction = null, pendingLabel = null, paused = false, behindLive = true,
    )

    @Test fun progressBarsFillFromTheLeftInArabic() {
        var accent = androidx.compose.ui.graphics.Color.Unspecified
        var outline = androidx.compose.ui.graphics.Color.Unspecified
        compose.setContent {
            LoopholeTheme(appearance(AppLanguage.ARABIC)) {
                accent = io.github.loopholetv.ui.theme.Tokens.Accent
                outline = io.github.loopholetv.ui.theme.Tokens.Outline
                io.github.loopholetv.ui.vod.ProgressBar(0.5f, Modifier.width(200.dp).testTag("bar"))
            }
        }
        compose.waitForIdle()
        val image = compose.onNodeWithTag("bar").captureToImage().toPixelMap()
        val y = image.height / 2
        assertEquals(accent, image[4, y])
        assertEquals(outline, image[image.width - 4, y])
    }

    @Test fun seekKeysDoNotMirror() {
        compose.setContent { LoopholeTheme(appearance(AppLanguage.ARABIC)) { CatchupBar(bar, TransportButton.PLAY_PAUSE, {}) } }
        compose.waitForIdle()
        val play = compose.onNodeWithContentDescription(arabicText(TransportButton.PLAY_PAUSE.labelRes))
        play.assertIsFocused()
        play.performKeyInput { pressKey(Key.DirectionLeft) }
        compose.waitForIdle()
        compose.onNodeWithContentDescription(arabicText(TransportButton.REWIND.labelRes)).assertIsFocused()
        val rewind = compose.onNodeWithContentDescription(arabicText(TransportButton.REWIND.labelRes)).fetchSemanticsNode().boundsInRoot
        val ff = compose.onNodeWithContentDescription(arabicText(TransportButton.FAST_FORWARD.labelRes)).fetchSemanticsNode().boundsInRoot
        assertTrue("rewind is left of fast forward", rewind.right <= ff.left)
    }

    private fun arabicText(id: Int): String {
        val base: Context = ApplicationProvider.getApplicationContext()
        return base.localized(LocaleList.forLanguageTags("ar")).resources.getString(id)
    }

    @Test fun restMirrors() {
        compose.setContent {
            LoopholeTheme(appearance(AppLanguage.ARABIC)) {
                SettingsPanelHost { Box(Modifier.fillMaxSize().testTag("panel")) { SectionList(SettingsPage.General, 0) {} } }
            }
        }
        compose.waitForIdle()
        val width = compose.onRoot().fetchSemanticsNode().boundsInRoot.width
        val panel = bounds("panel")
        assertEquals("the panel docks at the other edge", 0f, panel.left, 0.5f)
        val general = compose.onNodeWithText(arabicText(SettingsPage.General.titleRes()), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue("the section list's text is at the panel's right edge: $general of $panel", general.left > panel.left + panel.width / 2)
        assertTrue(panel.right < width)
    }

    @Test fun delayStepperKeysDoNotMirror() {
        val steps = mutableListOf<Int>()
        compose.setContent { LoopholeTheme(appearance(AppLanguage.ARABIC)) { DelayStepper(0, { steps += it }, {}) } }
        compose.waitForIdle()
        compose.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionLeft) }
        assertEquals(listOf(1, -1), steps)
    }

    @Test fun typedAddressesStayLeftToRight() {
        compose.setContent {
            LoopholeTheme(appearance(AppLanguage.ARABIC)) {
                Box(Modifier.fillMaxSize()) {
                    TypingField(rememberTypingState(), "Address", "http://host/list.m3u", {}, Modifier.testTag("address"), ltr = true)
                }
            }
        }
        compose.waitForIdle()
        val field = bounds("address")
        val text = compose.onNodeWithTag("address").fetchSemanticsNode().config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.EditableText)
        assertEquals("http://host/list.m3u", text?.text)
        val label = compose.onAllNodesWithText("Address", useUnmergedTree = true)[0].fetchSemanticsNode().boundsInRoot
        assertTrue("the field's label is at the left: $label in $field", label.left < field.left + field.width / 4)
    }

    // ---- Linked TVs, linking, and Pause live TV ----

    private fun settingsVm(tvs: List<LinkedTvStatus>) = SettingsViewModel(
        playlists = flowOf(emptyList()),
        channelCounts = flowOf(emptyMap()),
        epgStatus = { flowOf(null) },
        refreshPlaylist = { _, _ -> error("unused") },
        deletePlaylist = {},
        refreshEpg = { _, _ -> error("unused") },
        stopPlayback = {},
        xtreamEpgUrl = { "" },
        settings = MutableStateFlow(AppSettings()),
        updateSettings = {},
        lockCounts = flowOf(LockCounts(0, 0, 0, 0)),
        removeAllLocks = {},
        linked = MutableStateFlow(true),
        linkedTvs = MutableStateFlow(tvs),
    )

    private fun textBounds(text: String) = compose.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    private fun paragraphDirection(text: String): ResolvedTextDirection {
        val result = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode().config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(result)
        return result.single().getParagraphDirection(0)
    }

    @Test fun linkCodePadStaysOneTwoThree() {
        val pad = CodePad({}, {})
        compose.setContent {
            LoopholeTheme(appearance(AppLanguage.ARABIC)) {
                Column {
                    LinkEntryScreen("Living room Shield", wrongCodes = 0, pad = pad)
                    LinkCodeScreen("Living room Shield", "Bedroom Fire Stick", "1234", leavesGroup = false)
                }
            }
        }
        compose.waitForIdle()
        fun key(i: Int) = compose.onNodeWithTag(padKeyTag(i), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue("1 is left of 2, 2 left of 3 on the pad", key(0).right <= key(1).left && key(1).right <= key(2).left)
        // The pad has its own digits, so the code's are the second of each.
        val digits = "1234".map { d -> compose.onAllNodesWithText(d.toString(), useUnmergedTree = true).fetchSemanticsNodes().last().boundsInRoot }
        assertTrue("the code reads 1 2 3 4 from the left: $digits", digits.zipWithNext().all { (a, b) -> a.right <= b.left })
    }

    private val linkedVm get() = settingsVm(listOf(LinkedTvStatus("a", "Living room Shield", LinkedTvState.IN_STEP, 1_000L)))

    @Test fun linkedTvsSectionMirrors() {
        compose.setContent {
            LoopholeTheme(appearance(AppLanguage.ARABIC)) {
                SettingsPanelHost { Box(Modifier.fillMaxSize().testTag("panel")) { SectionList(SettingsPage.LinkedTvs, 0) {} } }
            }
        }
        compose.waitForIdle()
        val panel = bounds("panel")
        assertEquals("the panel docks at the other edge", 0f, panel.left, 0.5f)
        val section = textBounds(arabicText(SettingsPage.LinkedTvs.titleRes()))
        assertTrue("the section's text is at the panel's right edge: $section of $panel", section.left > panel.left + panel.width / 2)
    }

    @Test fun linkedTvsPageMirrors() {
        val vm = linkedVm
        compose.setContent {
            LoopholeTheme(appearance(AppLanguage.ARABIC)) {
                Box(Modifier.width(336.dp).testTag("page")) {
                    val ui by vm.state.collectAsState()
                    LinkedTvsPage(ui, vm, onLinkAnother = {}, nowMs = { 1_000L }, tickMs = 0)
                }
            }
        }
        compose.waitForIdle()
        val page = bounds("page")
        val label = textBounds(arabicText(R.string.sync_switch_label))
        val value = textBounds(arabicText(R.string.common_on_value))
        assertTrue("the switch's label starts at the right: $label in $page", label.right > page.right - 48f)
        assertTrue("its value sits at the left: $value in $page", value.left < page.left + 48f)
        val action = textBounds(arabicText(R.string.link_another_action))
        assertTrue("the actions start at the right: $action in $page", action.right > page.right - 48f)
    }

    private val pauseBar = pauseBarUi(bufferedMs = 30 * 60_000L, behindLiveMs = 15 * 60_000L).toCatchupBar(paused = true)

    @Test fun pauseBarTimeAxisStaysLeftToRight() {
        var accent = androidx.compose.ui.graphics.Color.Unspecified
        var outline = androidx.compose.ui.graphics.Color.Unspecified
        compose.setContent {
            LoopholeTheme(appearance(AppLanguage.ARABIC)) {
                accent = io.github.loopholetv.ui.theme.Tokens.Accent
                outline = io.github.loopholetv.ui.theme.Tokens.Outline
                CatchupBar(pauseBar, TransportButton.PLAY_PAUSE, {})
            }
        }
        compose.waitForIdle()
        // The bar fills from the left up to where the picture is, and the live edge is at its right end.
        val image = compose.onNodeWithTag(SEEK_TRACK_TAG).captureToImage().toPixelMap()
        val y = image.height / 2
        assertEquals(accent, image[4, y])
        assertEquals(outline, image[image.width * 3 / 4, y])
        // Elapsed time at the left end, the length kept at the right end.
        val elapsed = textBounds(pauseBar.elapsed)
        val total = textBounds(pauseBar.total)
        assertTrue("elapsed $elapsed is left of the total $total", elapsed.right <= total.left)
        // A seek Left still goes back: Left from play/pause lands on rewind, which sits at its left.
        val play = compose.onNodeWithContentDescription(arabicText(TransportButton.PLAY_PAUSE.labelRes))
        play.assertIsFocused()
        play.performKeyInput { pressKey(Key.DirectionLeft) }
        compose.waitForIdle()
        compose.onNodeWithContentDescription(arabicText(TransportButton.REWIND.labelRes)).assertIsFocused()
        val order = listOf(TransportButton.REWIND, TransportButton.PLAY_PAUSE, TransportButton.FAST_FORWARD, TransportButton.LIVE).map {
            compose.onNodeWithContentDescription(arabicText(it.labelRes)).fetchSemanticsNode().boundsInRoot
        }
        assertTrue("rewind, play, fast forward, live from the left: $order", order.zipWithNext().all { (a, b) -> a.right <= b.left })
    }

    @Test fun pauseMessagesMirror() {
        val ids = listOf(R.string.pause_not_enough_space, R.string.pause_off_for_now, R.string.pause_limit_reached, R.string.pause_unavailable_here)
        compose.setContent {
            LoopholeTheme(appearance(AppLanguage.ARABIC)) {
                Column(Modifier.width(864.dp)) {
                    ids.forEach { id -> Box(Modifier.fillMaxWidth().testTag("m$id"), contentAlignment = Alignment.TopCenter) { MessageBadge(stringResource(id)) } }
                }
            }
        }
        compose.waitForIdle()
        for (id in ids) {
            val text = arabicText(id)
            assertEquals("$text reads right to left", ResolvedTextDirection.Rtl, paragraphDirection(text))
            val box = bounds("m$id")
            val badge = textBounds(text)
            assertEquals("the message is centred: $badge in $box", box.left - badge.left, badge.right - box.right, 1f)
        }
    }

    @Test fun codeFieldsAndTvNamesUseContentDirection() {
        val arabicName = "تلفزيون غرفة المعيشة"
        val vm = settingsVm(listOf(
            LinkedTvStatus("a", "Living room Shield", LinkedTvState.IN_STEP, 1_000L),
            LinkedTvStatus("b", arabicName, LinkedTvState.OFFLINE, null),
        ))
        language = AppLanguage.ARABIC
        val pad = CodePad({}, {})
        compose.setContent {
            LoopholeTheme(appearance(language)) {
                Column {
                    Box(Modifier.width(336.dp)) {
                        val ui by vm.state.collectAsState()
                        LinkedTvsPage(ui, vm, onLinkAnother = {}, nowMs = { 1_000L }, tickMs = 0)
                    }
                    LinkEntryScreen(arabicName, wrongCodes = 0, pad = pad)
                }
            }
        }
        for (shown in listOf(AppLanguage.ARABIC, AppLanguage.ENGLISH)) {
            language = shown
            compose.waitForIdle()
            assertEquals("$shown: a Latin name reads left to right", ResolvedTextDirection.Ltr, paragraphDirection("Living room Shield"))
            assertEquals("$shown: an Arabic name reads right to left", ResolvedTextDirection.Rtl, paragraphDirection(arabicName))
        }
        // The sentence that asks for the code reads right to left in Arabic, with the name inside it.
        language = AppLanguage.ARABIC
        compose.waitForIdle()
        val ask = compose.onAllNodes(hasText("أدخل الرمز", substring = true), useUnmergedTree = true).fetchSemanticsNodes().single()
        val layout = mutableListOf<TextLayoutResult>()
        ask.config[SemanticsActions.GetTextLayoutResult].action!!(layout)
        assertEquals(ResolvedTextDirection.Rtl, layout.single().getParagraphDirection(0))
    }

    @Test fun reminderOverlayMirrors() {
        val base: Context = ApplicationProvider.getApplicationContext()
        val overlay = ReminderOverlay(base, { _, _ -> }, localized = { it.localized(LocaleList.forLanguageTags("ar")) })
        val card = overlay.build(ReminderPrompt(1, "News One", "Evening Show", Instant.parse("2026-01-01T20:00:00Z"), 5))
        assertEquals(View.LAYOUT_DIRECTION_RTL, card.layoutDirection)
        val english = ReminderOverlay(base, { _, _ -> }).build(ReminderPrompt(1, "News One", "Evening Show", Instant.parse("2026-01-01T20:00:00Z"), 5))
        assertEquals(View.LAYOUT_DIRECTION_LTR, english.layoutDirection)
        assertTrue(card.findViewWithTag<View>("watch") is Button)
    }

    // ---- Multiview ----

    private val arabicName = "قناة الأخبار"

    private var multiview by mutableStateOf(MultiviewUi.EMPTY)
    private var multiviewLanguage by mutableStateOf(AppLanguage.ARABIC)
    private var multiviewSize by mutableStateOf(TextSize.NORMAL)
    private val gridFocus = mutableListOf<Int?>()

    private fun multiviewTile(i: Int, name: String? = "Sport $i", sound: Boolean = false, status: TileStatus = TileStatus.Playing, inProgress: Boolean = false) =
        TileUi(i, TileSource.Live(i.toLong(), 1), status, name?.let { UiText.Raw(it) }, sound, recording = false, inProgress = inProgress)

    private fun multiviewOf(tiles: List<TileUi>) = MultiviewUi(tiles, 0, tiles.indexOfFirst { it.hasSound }.takeIf { it >= 0 }, 4, null)

    private fun showMultiview(language: AppLanguage, tiles: List<TileUi>, size: TextSize = TextSize.NORMAL) {
        multiview = multiviewOf(tiles)
        multiviewLanguage = language
        multiviewSize = size
        compose.setContent {
            LoopholeTheme(appearance(multiviewLanguage, multiviewSize)) {
                MultiviewScreen(multiview, onFocus = { gridFocus += it }, onOk = {}, onOptions = {}, onBack = {})
            }
        }
        compose.waitForIdle()
    }

    private fun cellBounds(i: Int) = compose.onNodeWithTag(MULTIVIEW_TILE_TAG + i).fetchSemanticsNode().boundsInRoot

    private fun pressOnGrid(key: Key) {
        compose.onNodeWithTag(MULTIVIEW_ROOT_TAG).requestFocus()
        compose.onNodeWithTag(MULTIVIEW_ROOT_TAG).performKeyInput { pressKey(key) }
        compose.waitForIdle()
    }

    @Test fun multiviewGridMirrors() {
        showMultiview(AppLanguage.ARABIC, listOf(multiviewTile(1, arabicName, sound = true), multiviewTile(2), multiviewTile(3), multiviewTile(4)))
        val first = cellBounds(0)
        val second = cellBounds(1)
        val screen = compose.onRoot().fetchSemanticsNode().boundsInRoot
        for (i in 0..3) assertTrue("picture ${i + 1} is inside the screen: ${cellBounds(i)} in $screen", screen.contains(cellBounds(i).topLeft) && screen.contains(cellBounds(i).bottomRight))
        assertTrue("picture 1 is at the right: $first $second", first.left > second.left)
        assertEquals("picture 1 is in the top row", first.top, second.top, 0.5f)
        assertTrue("picture 3 is below picture 1 and picture 4 is at its left", cellBounds(2).top > first.top && cellBounds(2).left > cellBounds(3).left)
        // The strip starts at the right edge: the name hugs it and the speaker is at the far end.
        val name = textBounds(arabicName)
        val speaker = compose.onNodeWithContentDescription(arabicText(R.string.multiview_sound_on_cd), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue("the name is at the start (right) edge: $name in $first", first.right - name.right < first.width / 12)
        assertTrue("the speaker is at the end (left): $speaker in $first", speaker.right <= name.left + 0.5f && speaker.left - first.left < first.width / 12)
    }

    @Test fun multiviewFocusMovesByPhysicalDirection() {
        showMultiview(AppLanguage.ARABIC, listOf(multiviewTile(1, sound = true), multiviewTile(2), multiviewTile(3)))
        // Three pictures and the add tile: 1 and 2 on top (1 at the right), 3 and the add tile below (3 at the right).
        pressOnGrid(Key.DirectionLeft)
        assertEquals("Left goes to the cell drawn on the left", listOf<Int?>(1), gridFocus)
        pressOnGrid(Key.DirectionDown)
        assertEquals("Down from the top left cell is the add tile", listOf<Int?>(1, null), gridFocus)
        pressOnGrid(Key.DirectionRight)
        assertEquals("Right goes to the cell drawn on the right", listOf<Int?>(1, null, 2), gridFocus)
    }

    @Test fun tileNamesAndMessagesUseContentDirection() {
        val tiles = listOf(
            multiviewTile(1, "Sport One", sound = true), multiviewTile(2, arabicName),
            multiviewTile(3, status = TileStatus.Message(UiText.Res(R.string.multiview_provider_refused))), multiviewTile(4),
        )
        showMultiview(AppLanguage.ARABIC, tiles)
        assertEquals("a Latin name reads left to right", ResolvedTextDirection.Ltr, paragraphDirection("Sport One"))
        assertEquals("an Arabic name reads right to left", ResolvedTextDirection.Rtl, paragraphDirection(arabicName))
        assertEquals("a message reads right to left", ResolvedTextDirection.Rtl, paragraphDirection(arabicText(R.string.multiview_provider_refused)))
        multiviewLanguage = AppLanguage.ENGLISH
        compose.waitForIdle()
        assertEquals("a Latin name reads left to right", ResolvedTextDirection.Ltr, paragraphDirection("Sport One"))
        assertEquals("an Arabic name still reads right to left", ResolvedTextDirection.Rtl, paragraphDirection(arabicName))
    }

    @Test fun recBadgeAndSpeakerStayFixedSize() {
        showMultiview(AppLanguage.ENGLISH, listOf(multiviewTile(1, "Live", sound = true, inProgress = true), multiviewTile(2)))
        fun marks(): List<Pair<Int, Int>> {
            val badge = compose.activity.getString(R.string.player_recording_badge)
            val sound = compose.activity.getString(R.string.multiview_sound_on_cd)
            return listOf(badge, sound).map { d -> compose.onNodeWithContentDescription(d, useUnmergedTree = true).fetchSemanticsNode().size.let { it.width to it.height } }
        }
        val english = marks()
        assertEquals("the badge is round", english[0].first, english[0].second)
        multiviewLanguage = AppLanguage.ARABIC
        compose.waitForIdle()
        val badge = arabicText(R.string.player_recording_badge)
        val sound = arabicText(R.string.multiview_sound_on_cd)
        fun arabicMarks() = listOf(badge, sound).map { d -> compose.onNodeWithContentDescription(d, useUnmergedTree = true).fetchSemanticsNode().size.let { it.width to it.height } }
        assertEquals("the same size in Arabic", english, arabicMarks())
        multiviewSize = TextSize.EXTRA_LARGE
        compose.waitForIdle()
        assertEquals("the same size at the largest text", english, arabicMarks())
    }

    private fun showPicker(source: FakePickerSource) {
        val vm = PickerViewModel(
            ChannelScope.All, source, MutableStateFlow(MultiviewUi.EMPTY), PickerMode.Add, MutableStateFlow(false), { _, _ -> false },
            clock = { pickerT0 }, zone = ZoneOffset.UTC,
        )
        compose.setContent { LoopholeTheme(appearance(AppLanguage.ARABIC)) { AddPicturePicker(vm, onPicked = {}, onClose = {}) } }
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(arabicName)).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun pickerSource() = FakePickerSource().apply {
        lists[ChannelScope.All] = listOf(pickerChannel(1, arabicName), pickerChannel(2, "قناة الرياضة"))
    }

    @Test fun pickerTabsAndListsAreRightAligned() {
        showPicker(pickerSource())
        val tabs = listOf(R.string.common_channels, R.string.common_favourites, R.string.player_row_history, R.string.common_recordings)
            .map { textBounds(arabicText(it)) }
        assertTrue("the first tab is at the right and the rest follow to the left: $tabs", tabs.zipWithNext().all { (a, b) -> a.left > b.left })
        // The groups sit at the start (right) and the rows to their left.
        val groups = textBounds(arabicText(R.string.common_all_channels))
        val rows = textBounds(arabicName)
        assertTrue("the groups are at the right of the rows: $groups $rows", groups.left > rows.left)
        // Arabic names are flush with the right edge of their row.
        val row = compose.onNodeWithText(arabicName, useUnmergedTree = true).fetchSemanticsNode()
        val layout = mutableListOf<TextLayoutResult>()
        row.config[SemanticsActions.GetTextLayoutResult].action!!(layout)
        assertTrue("the name is right-aligned", layout.single().getLineRight(0) >= row.size.width - 1f)
        assertTrue("the title is right-aligned in its line", textBounds(arabicText(R.string.multiview_add_title)).right > rows.right)
    }

    @Test fun pickerFocusMovesTowardTheGroupsWithTheRightKey() {
        showPicker(pickerSource())
        val groupsLabel = arabicText(R.string.common_all_channels)
        compose.onNodeWithText(arabicName).requestFocus()
        compose.onNodeWithText(arabicName).performKeyInput { pressKey(Key.DirectionRight) }
        compose.waitForIdle()
        compose.onNodeWithText(groupsLabel).assertIsFocused()
        compose.onNodeWithText(groupsLabel).performKeyInput { pressKey(Key.DirectionLeft) }
        compose.waitForIdle()
        compose.onAllNodes(isFocused()).assertCountEquals(1)
        compose.onNode(isFocused()).assert(hasText(arabicName).or(hasAnyDescendant(hasText(arabicName))).or(hasText("قناة الرياضة")).or(hasAnyDescendant(hasText("قناة الرياضة"))))
    }

    @Test fun multiviewMenuMirrors() {
        val tile = multiviewTile(1, sound = true)
        val items = multiviewMenuItems(tile, canAdd = true)
        val menu = items.map { QuickEntry(it, UiText.Raw(it.name), null) }
        showTiles(AppLanguage.ARABIC, menu, items[1])
        assertTileFocused(items[1])
        assertTrue("the first item is at the right", tileLeft(items[0]) > tileLeft(items[1]))
        assertTrue("the last item is at the left", tileLeft(items[1]) > tileLeft(items.last()))
        compose.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionLeft) }
        compose.waitForIdle()
        assertTileFocused(items[2])
    }

    // ---- Profiles ----

    private val arabicProfile = "سارة"
    private val random = java.security.SecureRandom()

    private fun pickerEntry(name: String, kids: Boolean = false, main: Boolean = false) =
        PickerEntry(if (main) ProfileId.MAIN else ProfileId.random(random), name, 1, kids, needsSuffix = false, isCurrent = main)

    private fun showPicker(language: AppLanguage, entries: List<PickerEntry>) {
        compose.setContent {
            LoopholeTheme(appearance(language)) {
                val focus = remember { FocusRequester() }
                ProfilePickerBody(entries, entries.first().id, focus) {}
            }
        }
        compose.waitForIdle()
    }

    @Test fun pickerRowMirrors() {
        val entries = listOf(pickerEntry("Alpha", kids = true, main = true), pickerEntry("Bravo"), pickerEntry("Cedar"))
        showPicker(AppLanguage.ARABIC, entries)
        val names = listOf("Alpha", "Bravo", "Cedar").map { textBounds(it) }
        assertTrue("the first profile is at the right and the rest follow to the left: $names", names.zipWithNext().all { (a, b) -> a.left > b.left })
        val tag = textBounds(arabicText(R.string.profile_kids_label))
        assertTrue("the Kids tag is under its name", tag.top >= names[0].bottom)
        assertEquals("and centred on it", names[0].center.x, tag.center.x, 2f)
        val avatar = compose.onNodeWithContentDescription(arabicProfileDescription("Alpha"), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue("the name is under its avatar", names[0].top >= avatar.bottom)
        assertEquals("and centred on it", avatar.center.x, names[0].center.x, 2f)
    }

    private fun arabicProfileDescription(name: String): String {
        val base: Context = ApplicationProvider.getApplicationContext()
        return base.localized(LocaleList.forLanguageTags("ar")).resources.getString(R.string.profile_avatar_description, name)
    }

    @Test fun pickerFocusMovesByPhysicalDirection() {
        showPicker(AppLanguage.ARABIC, listOf(pickerEntry("Alpha", main = true), pickerEntry("Bravo"), pickerEntry("Cedar")))
        compose.onNodeWithText("Alpha").requestFocus()
        compose.onNodeWithText("Alpha").assertIsFocused()
        // Bravo is drawn to the left of Alpha, so Left reaches it, and Right comes back.
        compose.onNodeWithText("Alpha").performKeyInput { pressKey(Key.DirectionLeft) }
        compose.waitForIdle()
        compose.onNodeWithText("Bravo").assertIsFocused()
        compose.onNodeWithText("Bravo").performKeyInput { pressKey(Key.DirectionRight) }
        compose.waitForIdle()
        compose.onNodeWithText("Alpha").assertIsFocused()
    }

    private fun profilesVm(fixture: ProfileScreenFixture, vararg names: String): io.github.loopholetv.ui.settings.ProfilesViewModel {
        names.forEach { fixture.make(it) }
        val vm = fixture.viewModel()
        compose.waitUntil(10_000) { vm.state.value.rows.size == names.size + 1 }
        return vm
    }

    @Test fun profilesPageIsRightAligned() {
        ProfileScreenFixture(main, tmp.root).use { fixture ->
            val vm = profilesVm(fixture, "Anna")
            compose.setContent {
                LoopholeTheme(appearance(AppLanguage.ARABIC)) {
                    Box(Modifier.width(336.dp).testTag("page")) { WithPins(fixture) { ProfilesPage(vm, null, {}, { _, _ -> }) } }
                }
            }
            compose.waitForIdle()
            val page = bounds("page")
            val main = textBounds(arabicText(R.string.profile_main_name))
            val add = textBounds(arabicText(R.string.profile_add_action))
            assertTrue("the original's name is in the right half: $main in $page", main.center.x > page.center.x)
            assertTrue("Add profile starts at the right: $add in $page", add.right > page.right - 48f)
            val avatar = compose.onNodeWithContentDescription(arabicProfileDescription(arabicText(R.string.profile_main_name)), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            assertTrue("the avatar is at the right of the name: $avatar $main", avatar.left > main.left)
        }
    }

    @Test fun avatarLetterOfAnArabicNameIsAWholeGrapheme() {
        // A letter with its vowel mark is two code points and one character.
        val name = "كَتَب"
        val letter = ProfileName.initial(name)
        assertEquals(2, letter.length)
        showPicker(AppLanguage.ARABIC, listOf(pickerEntry(name, main = true)))
        val shown = compose.onAllNodes(hasText(letter), useUnmergedTree = true).fetchSemanticsNodes()
        assertEquals("the avatar draws the letter with its mark, whole", 1, shown.size)
    }

    @Test fun profileNamesUseContentDirection() {
        ProfileScreenFixture(main, tmp.root).use { fixture ->
            val vm = profilesVm(fixture, "Anna", arabicProfile)
            language = AppLanguage.ARABIC
            val entries = listOf(pickerEntry("Anna", main = true), pickerEntry(arabicProfile))
            compose.setContent {
                LoopholeTheme(appearance(language)) {
                    Column {
                        Box(Modifier.width(336.dp)) { WithPins(fixture) { ProfilesPage(vm, null, {}, { _, _ -> }) } }
                        Box(Modifier.width(600.dp)) { ProfilePickerBody(entries, entries.first().id, remember { FocusRequester() }) {} }
                    }
                }
            }
            for (shown in listOf(AppLanguage.ARABIC, AppLanguage.ENGLISH)) {
                language = shown
                compose.waitForIdle()
                // Each name is on the page and in the picker: both read in the name's own direction, in any language.
                for (node in compose.onAllNodes(hasText("Anna"), useUnmergedTree = true).fetchSemanticsNodes()) {
                    assertEquals("$shown: a Latin name reads left to right", ResolvedTextDirection.Ltr, directionOf(node))
                }
                for (node in compose.onAllNodes(hasText(arabicProfile), useUnmergedTree = true).fetchSemanticsNodes()) {
                    assertEquals("$shown: an Arabic name reads right to left", ResolvedTextDirection.Rtl, directionOf(node))
                }
                assertEquals("$shown: two places show each name", 2, compose.onAllNodes(hasText("Anna"), useUnmergedTree = true).fetchSemanticsNodes().size)
            }
        }
    }

    @androidx.compose.runtime.Composable
    private fun WithPins(fixture: ProfileScreenFixture, content: @androidx.compose.runtime.Composable () -> Unit) =
        androidx.compose.runtime.CompositionLocalProvider(io.github.loopholetv.ui.parental.LocalPinPrompter provides fixture.prompter, content = content)

    private fun directionOf(node: SemanticsNode): ResolvedTextDirection {
        val result = mutableListOf<TextLayoutResult>()
        node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(result)
        return result.single().getParagraphDirection(0)
    }

    @Test fun kidsTagAndAvatarKeepTheirSize() {
        val entries = listOf(pickerEntry("Alpha", kids = true, main = true))
        val context: Context = ApplicationProvider.getApplicationContext()
        language = AppLanguage.ENGLISH
        compose.setContent {
            LoopholeTheme(appearance(language)) { ProfilePickerBody(entries, entries.first().id, remember { FocusRequester() }) {} }
        }
        val sizes = listOf(AppLanguage.ENGLISH, AppLanguage.ARABIC).map { shown ->
            language = shown
            compose.waitForIdle()
            val ar = shown == AppLanguage.ARABIC
            val description = if (ar) arabicProfileDescription("Alpha") else context.getString(R.string.profile_avatar_description, "Alpha")
            compose.onNodeWithContentDescription(description, useUnmergedTree = true).fetchSemanticsNode().size to
                compose.onNodeWithTag(KIDS_TAG, useUnmergedTree = true).fetchSemanticsNode().size
        }
        // The tag's width follows its text; its height and the avatar do not change with the direction.
        assertEquals("the avatar is the same size", sizes[0].first, sizes[1].first)
        assertEquals("the tag is as tall", sizes[0].second.height, sizes[1].second.height)
    }

    @Test fun switchItemAndLeaveKidsLineMirror() {
        val kit = KidsKit(tmp.root)
        try {
            kit.withLockedPin()
            kit.lock.kids = true
            val prompter = PinPrompter(kit.lock)
            compose.setContent {
                LoopholeTheme(appearance(AppLanguage.ARABIC)) {
                    Column {
                        // The rail as it rests, at the start (right) of the screen.
                        Box(Modifier.fillMaxWidth().height(200.dp)) {
                            SideRail(
                                items = railItemsFor(films = false, shows = false, pin = false, profiles = true),
                                onSelect = {}, onFocused = {},
                                profile = RailProfile(ProfileColours.of(1), "Alpha"),
                                modifier = Modifier.testTag("rail"),
                            )
                        }
                        // The item as it reads when the rail is open.
                        Box(Modifier.width(198.dp).testTag("open")) {
                            RailButton(
                                RailItem.PROFILE, stringResource(R.string.profile_switch_action), current = false,
                                avatar = RailProfile(ProfileColours.of(1), "Alpha"), expanded = true, onClick = {}, modifier = Modifier,
                            )
                        }
                    }
                    PinPromptHost(prompter)
                }
            }
            compose.waitForIdle()
            val rail = bounds("rail")
            val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
            assertTrue("the rail docks at the right edge: $rail of $root", rail.right > root.right - 1f)
            val open = bounds("open")
            val label = textBounds(arabicText(R.string.profile_switch_action))
            val avatar = compose.onAllNodes(hasContentDescription(arabicProfileDescription("Alpha")), useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInRoot }
            val openAvatar = avatar.single { it.top >= open.top && it.bottom <= open.bottom }
            assertTrue("the avatar is at the item's right: $openAvatar of $open", openAvatar.right > open.right - 40f)
            assertTrue("the label is to the left of the avatar: $label $openAvatar", label.right <= openAvatar.left)
            assertEquals("the label reads right to left", ResolvedTextDirection.Rtl, paragraphDirection(arabicText(R.string.profile_switch_action)))

            kit.scope.async { prompter.ask(PinPurpose.LEAVE_KIDS) }
            compose.waitUntil(10_000) { compose.onAllNodesWithTag(PIN_OVERLAY_TAG).fetchSemanticsNodes().isNotEmpty() }
            compose.waitForIdle()
            val screen = compose.onNodeWithTag(PIN_OVERLAY_TAG).fetchSemanticsNode().boundsInRoot
            val title = textBounds(arabicText(R.string.profile_leave_kids_prompt))
            assertTrue("the line sits in the right half: $title of $screen", title.center.x > screen.center.x)
            assertEquals(ResolvedTextDirection.Rtl, paragraphDirection(arabicText(R.string.profile_leave_kids_prompt)))
            // The PIN boxes keep their order, as the other PIN screens do.
            assertTrue("the first box is left of the second", bounds(io.github.loopholetv.ui.parental.pinBoxTag(0)).left < bounds(io.github.loopholetv.ui.parental.pinBoxTag(1)).left)
        } finally {
            kit.scope.cancel()
            kit.db.close()
        }
    }
}
