package io.github.loopholetv.ui.multiview

import android.content.Context
import android.os.LocaleList
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ApplicationProvider
import io.github.loopholetv.R
import io.github.loopholetv.data.settings.AppLanguage
import io.github.loopholetv.data.settings.AppearanceSettings
import io.github.loopholetv.data.settings.TextSize
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.i18n.localized
import io.github.loopholetv.multiview.MultiviewUi
import io.github.loopholetv.multiview.TileSource
import io.github.loopholetv.multiview.TileStatus
import io.github.loopholetv.multiview.TileUi
import io.github.loopholetv.ui.theme.LoopholeTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MultiviewScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)
    private fun germanText(id: Int) = context.localized(LocaleList.forLanguageTags("de")).resources.getString(id)

    private fun tile(
        i: Int,
        name: String? = "Channel $i",
        status: TileStatus = TileStatus.Playing,
        sound: Boolean = false,
        recording: Boolean = false,
        inProgress: Boolean = false,
    ) = TileUi(
        id = i,
        source = if (recording) TileSource.Recording(i.toLong()) else TileSource.Live(i.toLong(), 1),
        status = status,
        name = name?.let { UiText.Raw(it) },
        hasSound = sound,
        recording = recording,
        inProgress = inProgress,
    )

    private fun grid(tiles: List<TileUi>, focus: Int? = 0, sound: Int? = tiles.indexOfFirst { it.hasSound }.takeIf { it >= 0 }, notice: UiText? = null, addNotice: UiText? = null) =
        MultiviewUi(tiles, focus, sound, 4, notice, addNotice = addNotice)

    private var ui by mutableStateOf(MultiviewUi.EMPTY)
    private val focused = mutableListOf<Int?>()
    private val oks = mutableListOf<Int?>()
    private val options = mutableListOf<Int?>()
    private var backs = 0

    private fun show(
        state: MultiviewUi,
        language: AppLanguage = AppLanguage.ENGLISH,
        size: TextSize = TextSize.NORMAL,
    ) {
        ui = state
        compose.setContent {
            LoopholeTheme(AppearanceSettings(language = language, textSize = size)) {
                MultiviewScreen(
                    ui = ui,
                    onFocus = { focused += it },
                    onOk = { oks += it },
                    onOptions = { options += it },
                    onBack = { backs++ },
                )
            }
        }
        compose.waitForIdle()
    }

    private fun tag(i: Int) = MULTIVIEW_TILE_TAG + i
    private fun press(key: Key) {
        compose.onNodeWithTag(MULTIVIEW_ROOT_TAG).requestFocus()
        compose.onNodeWithTag(MULTIVIEW_ROOT_TAG).performKeyInput { pressKey(key) }
        compose.waitForIdle()
    }

    private fun left(i: Int): Float = compose.onNodeWithTag(tag(i)).fetchSemanticsNode().boundsInRoot.left

    @Test fun eachTileShowsItsNameAndOnlyTheSoundTileShowsTheSpeaker() {
        show(grid(listOf(tile(1, sound = true), tile(2), tile(3))))
        compose.onNodeWithText("Channel 1").assertExists()
        compose.onNodeWithText("Channel 2").assertExists()
        compose.onNodeWithText("Channel 3").assertExists()
        val speakers = compose.onAllNodesWithContentDescription(text(R.string.multiview_sound_on_cd)).fetchSemanticsNodes()
        assertEquals(1, speakers.size)
        // It sits in the strip of the first picture.
        val first = compose.onNodeWithTag(tag(0)).fetchSemanticsNode().boundsInRoot
        assertTrue(first.contains(speakers.single().boundsInRoot.center))
    }

    @Test fun noSpeakerWhileNoPictureHasSound() {
        show(grid(listOf(tile(1), tile(2)), sound = null))
        compose.onAllNodesWithContentDescription(text(R.string.multiview_sound_on_cd)).assertCountEquals(0)
    }

    @Test fun addTileShowsAddAPictureOrTheDevicesLimit() {
        show(grid(listOf(tile(1, sound = true))))
        compose.onNodeWithText(text(R.string.multiview_add_tile)).assertExists()
        ui = grid(listOf(tile(1, sound = true)), addNotice = UiText.Res(R.string.multiview_one_picture_only))
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.multiview_one_picture_only)).assertExists()
        compose.onAllNodesWithText(text(R.string.multiview_add_tile)).assertCountEquals(0)
    }

    @Test fun focusRingFollowsTheDpad() {
        show(grid(listOf(tile(1, sound = true), tile(2), tile(3))))
        compose.onNodeWithTag(tag(0)).assertIsSelected()
        compose.onNodeWithTag(tag(1)).assertIsNotSelected()
        press(Key.DirectionRight)
        compose.onNodeWithTag(tag(1)).assertIsSelected()
        compose.onNodeWithTag(tag(0)).assertIsNotSelected()
        assertEquals(listOf<Int?>(1), focused)
        press(Key.DirectionDown)
        // Three pictures and the add tile: below picture 2 is the add tile, which is the cell after the pictures.
        compose.onNodeWithTag(tag(3)).assertIsSelected()
        assertEquals(listOf<Int?>(1, null), focused)
        press(Key.DirectionDown)
        assertEquals("never leaves the grid", 2, focused.size)
        press(Key.DirectionLeft)
        compose.onNodeWithTag(tag(2)).assertIsSelected()
        assertEquals(listOf<Int?>(1, null, 2), focused)
    }

    @Test fun okAndBackAndHoldAreHandedOn() {
        show(grid(listOf(tile(1, sound = true), tile(2))))
        press(Key.DirectionRight)
        press(Key.Enter)
        assertEquals(listOf<Int?>(1), oks)
        press(Key.Menu)
        assertEquals(listOf<Int?>(1), options)
        press(Key.Back)
        assertEquals(1, backs)
    }

    @Test fun okOnTheAddTileIsReportedAsNoPicture() {
        show(grid(listOf(tile(1, sound = true))))
        press(Key.DirectionRight)
        press(Key.Enter)
        assertEquals(listOf<Int?>(null), oks)
    }

    @Test fun focusIsClampedWhenAPictureIsRemoved() {
        show(grid(listOf(tile(1, sound = true), tile(2), tile(3)), focus = 2))
        press(Key.DirectionRight)
        compose.onNodeWithTag(tag(3)).assertIsSelected()
        ui = grid(listOf(tile(1, sound = true), tile(2)), focus = null)
        compose.waitForIdle()
        // Two pictures have no add tile: the focus falls back to the last picture.
        compose.onNodeWithTag(tag(1)).assertIsSelected()
    }

    @Test fun messageTileShowsItsTextAndKeepsTheStripAndRing() {
        val message = UiText.Plural(R.plurals.multiview_limit_reached, 1)
        show(grid(listOf(tile(1, sound = true), tile(2, name = "Channel 2", status = TileStatus.Message(message))), focus = 1))
        compose.onNodeWithText(context.resources.getQuantityString(R.plurals.multiview_limit_reached, 1, 1)).assertExists()
        compose.onNodeWithText("Channel 2").assertExists()
        compose.onNodeWithTag(tag(1)).assertIsSelected()
        // A message tile has no picture, so it holds no speaker.
        compose.onAllNodesWithContentDescription(text(R.string.multiview_sound_on_cd)).assertCountEquals(1)
    }

    @Test fun hintShowsOnlyInTheTwoPictureLayoutAndHidesAtLargeText() {
        show(grid(listOf(tile(1, sound = true), tile(2))))
        compose.onNodeWithText(text(R.string.multiview_hint)).assertExists()
        ui = grid(listOf(tile(1, sound = true)))
        compose.waitForIdle()
        compose.onAllNodesWithText(text(R.string.multiview_hint)).assertCountEquals(0)
    }

    @Test fun hintIsHiddenAtLargeText() {
        show(grid(listOf(tile(1, sound = true), tile(2))), size = TextSize.EXTRA_LARGE)
        compose.onAllNodesWithText(text(R.string.multiview_hint)).assertCountEquals(0)
    }

    @Test fun contentDescriptionsAreSet() {
        show(grid(listOf(tile(1, sound = true), tile(2))))
        compose.onNode(hasContentDescription(text(R.string.multiview_picture_cd, 1, 2))).assertExists()
        compose.onNode(hasContentDescription(text(R.string.multiview_picture_cd, 2, 2))).assertExists()
    }

    @Test fun theGridNoticeShowsAFixedTextWithNoName() {
        show(grid(listOf(tile(1, sound = true)), notice = UiText.Res(R.string.multiview_locked_closed)))
        compose.onNodeWithText(text(R.string.multiview_locked_closed)).assertExists()
        compose.onAllNodesWithText("Channel 2").assertCountEquals(0)
    }

    @Test fun aRecordingShowsItsBadgeBeforeTheNameAndARecordingInProgressShowsRec() {
        show(grid(listOf(tile(1, sound = true), tile(2, name = "Evening film", recording = true, inProgress = true))))
        compose.onNodeWithText(text(R.string.player_recording)).assertExists()
        compose.onNodeWithContentDescription(text(R.string.player_recording_badge)).assertExists()
        val badge = compose.onNodeWithText(text(R.string.player_recording)).fetchSemanticsNode().boundsInRoot
        val name = compose.onNodeWithText("Evening film").fetchSemanticsNode().boundsInRoot
        assertTrue(badge.right <= name.left + 0.5f)
    }

    @Test fun aFinishedRecordingShowsItsEndedText() {
        val ended = UiText.Res(R.string.multiview_recording_finished)
        show(grid(listOf(tile(1, sound = true), tile(2, recording = true, status = TileStatus.Ended(ended)))))
        compose.onNodeWithText(text(R.string.multiview_recording_finished)).assertExists()
    }

    @Test fun theNoticeShowsWhenThereIsOne() {
        show(grid(listOf(tile(1, sound = true), tile(2)), notice = UiText.Res(R.string.multiview_no_more_pictures)))
        compose.onNodeWithText(text(R.string.multiview_no_more_pictures)).assertExists()
    }

    @Test fun inArabicPictureOneSitsAtTheRightAndLeftGoesToTheCellDrawnOnTheLeft() {
        show(grid(listOf(tile(1, sound = true), tile(2))), language = AppLanguage.ARABIC)
        assertTrue(left(0) > left(1))
        press(Key.DirectionLeft)
        compose.onNodeWithTag(tag(1)).assertIsSelected()
        press(Key.DirectionRight)
        compose.onNodeWithTag(tag(0)).assertIsSelected()
        assertEquals(listOf<Int?>(1, 0), focused)
    }

    @Test fun inArabicThreePicturesMirrorToo() {
        show(grid(listOf(tile(1, sound = true), tile(2), tile(3))), language = AppLanguage.ARABIC)
        assertTrue(left(0) > left(1))
        assertTrue(left(2) > left(3))
        press(Key.DirectionDown)
        compose.onNodeWithTag(tag(2)).assertIsSelected()
        press(Key.DirectionLeft)
        compose.onNodeWithTag(tag(3)).assertIsSelected()
    }

    private fun lineCountOf(label: String): Pair<Int, Boolean> {
        val node = compose.onNodeWithText(label).fetchSemanticsNode()
        val out = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action!!(out)
        return out.single().let { it.lineCount to it.isLineEllipsized(it.lineCount - 1) }
    }

    @Test fun aLongNameTakesOneLineAndKeepsTheSpeakerInTheCell() {
        val long = "Eine sehr lange Kanalbezeichnung mit vielen Wörtern die niemals in eine einzige Zeile passt"
        show(grid(listOf(tile(1, name = long, sound = true), tile(2), tile(3))), language = AppLanguage.GERMAN, size = TextSize.EXTRA_LARGE)
        val (lines, cut) = lineCountOf(long)
        assertEquals(1, lines)
        assertTrue(cut)
        val speaker = compose.onNodeWithContentDescription(germanText(R.string.multiview_sound_on_cd)).fetchSemanticsNode().boundsInRoot
        val cell = compose.onNodeWithTag(tag(0)).fetchSemanticsNode().boundsInRoot
        assertTrue(cell.contains(speaker.topLeft) && cell.contains(speaker.bottomRight))
        // The name keeps at least 70 percent of the strip.
        val name = compose.onNodeWithText(long).fetchSemanticsNode().boundsInRoot
        assertTrue(name.width >= cell.width * 0.7f - 1f)
    }

    @Test fun aLongMessageIsCentredUpToFourLinesThenCut() {
        val message = UiText.Raw("word ".repeat(120).trim())
        show(
            grid(listOf(tile(1, sound = true), tile(2, status = TileStatus.Message(message)), tile(3), tile(4)), focus = 1),
            language = AppLanguage.GERMAN,
            size = TextSize.EXTRA_LARGE,
        )
        val (lines, cut) = lineCountOf(message.text)
        assertTrue("$lines lines", lines <= 4)
        assertTrue(cut)
        // The strip and the ring are still there.
        compose.onNodeWithText("Channel 2").assertExists()
        compose.onNodeWithTag(tag(1)).assertIsSelected()
    }

    @Suppress("unused") private val unused = SemanticsProperties.Selected
}
