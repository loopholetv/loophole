package io.github.loopholetv.ui.multiview

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.github.loopholetv.data.db.ChannelScope
import io.github.loopholetv.multiview.TileSource
import io.github.loopholetv.ui.theme.LocalSizes
import io.github.loopholetv.ui.theme.LoopholeSizes
import io.github.loopholetv.ui.theme.LoopholeTheme
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.resetMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-mdpi")
class AddPicturePickerTest {
    @get:Rule val compose = createComposeRule()

    @Before fun useRealMain() = Dispatchers.resetMain()

    private val source = FakePickerSource()
    private val grid = MutableStateFlow(gridOf())
    private val picked = mutableListOf<TileSource>()
    private var closed = 0

    private fun show(scope: ChannelScope = ChannelScope.All, around: @androidx.compose.runtime.Composable (@androidx.compose.runtime.Composable () -> Unit) -> Unit = { it() }) {
        val vm = PickerViewModel(
            scope, source, grid, PickerMode.Add, MutableStateFlow(false), { _, _ -> false },
            clock = { pickerT0 }, zone = ZoneOffset.UTC,
        )
        compose.setContent {
            LoopholeTheme {
                around { AddPicturePicker(vm, onPicked = { picked += it }, onClose = { closed++ }) }
            }
        }
    }

    private fun waitFor(text: String) = compose.waitUntil(5_000) {
        compose.onAllNodesWithTextCount(text) > 0
    }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithTextCount(text: String) =
        onAllNodes(androidx.compose.ui.test.hasText(text)).fetchSemanticsNodes().size

    private fun focus(text: String) {
        compose.onNodeWithText(text).performSemanticsAction(SemanticsActions.RequestFocus)
        compose.waitForIdle()
    }

    private fun okOn(text: String) {
        focus(text)
        compose.onNodeWithText(text).performKeyInput { pressKey(Key.DirectionCenter) }
        compose.waitForIdle()
    }

    private fun channels() {
        source.lists[ChannelScope.All] = listOf(pickerChannel(1, "Alpha"), pickerChannel(2, "Beta"))
    }

    @Test fun tabsAreShownAndSwitch() {
        channels()
        source.historyRows.value = listOf(pickerChannel(3, "Gamma"))
        source.recordingRows.value = listOf(pickerRecording(7, title = "Evening film"))
        show()
        waitFor("Alpha")

        for (tab in listOf("Channels", "Favourites", "History", "Recordings")) compose.onNodeWithText(tab).assertIsDisplayed()

        focus("History")
        waitFor("Gamma")
        compose.onNodeWithText("Gamma").assertIsDisplayed()

        okOn("Recordings")
        waitFor("Evening film")
        assertTrue(picked.isEmpty())
    }

    @Test fun okOnARowCallsChoose() {
        channels()
        show()
        waitFor("Beta")

        okOn("Beta")

        assertEquals(listOf<TileSource>(TileSource.Live(2, 1)), picked)
    }

    @Test fun backClosesWithoutChange() {
        channels()
        show()
        waitFor("Alpha")
        focus("Alpha")

        compose.onNodeWithText("Alpha").performKeyInput { pressKey(Key.Back) }
        compose.waitForIdle()

        assertEquals(1, closed)
        assertTrue(picked.isEmpty())
    }

    @Test fun greyedRowShowsAlreadyInMultiviewAndIsNotActivated() {
        channels()
        grid.value = gridOf(TileSource.Live(1, 1))
        show()
        waitFor("Alpha")

        compose.onNodeWithText("Already in Multiview").assertIsDisplayed()
        okOn("Alpha")
        assertTrue(picked.isEmpty())
        okOn("Beta")
        assertEquals(listOf<TileSource>(TileSource.Live(2, 1)), picked)
    }

    @Test fun numberKeysDoNothing() {
        channels()
        show()
        waitFor("Alpha")
        focus("Alpha")

        compose.onNodeWithText("Alpha").performKeyInput {
            pressKey(Key.Three)
            pressKey(Key.Zero)
        }
        compose.waitForIdle()

        assertTrue(picked.isEmpty())
        assertEquals(0, closed)
        compose.onNodeWithText("Alpha").assertIsFocused()
    }

    @Test fun focusStaysInsideThePicker() {
        channels()
        show(around = { picker ->
            Row {
                Box(Modifier.size(20.dp).testTag("before").focusable())
                Box(Modifier.size(900.dp, 500.dp)) { picker() }
                Box(Modifier.size(20.dp).testTag("after").focusable())
            }
        })
        waitFor("Alpha")
        focus("Channels")

        compose.onNodeWithText("Channels").performKeyInput {
            pressKey(Key.DirectionLeft)
            pressKey(Key.DirectionUp)
            pressKey(Key.DirectionRight)
            pressKey(Key.DirectionRight)
            pressKey(Key.DirectionRight)
            pressKey(Key.DirectionRight)
            pressKey(Key.DirectionRight)
            // Down through every row and past the last one.
            repeat(6) { pressKey(Key.DirectionDown) }
        }
        compose.waitForIdle()

        compose.onNodeWithTag("before").assertIsNotFocused()
        compose.onNodeWithTag("after").assertIsNotFocused()
    }

    @Test fun listsStayVisibleAtLargeText() {
        channels()
        val vm = PickerViewModel(
            ChannelScope.All, source, grid, PickerMode.Add, MutableStateFlow(false), { _, _ -> false },
            clock = { pickerT0 }, zone = ZoneOffset.UTC,
        )
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = 2f),
                LocalSizes provides LoopholeSizes(2f, 74.dp),
            ) {
                LoopholeTheme {
                    AddPicturePicker(vm, onPicked = { picked += it }, onClose = { closed++ })
                }
            }
        }
        waitFor("Alpha")

        compose.onNodeWithText("Recordings").assertIsDisplayed()
        compose.onNodeWithText("Alpha").assertIsDisplayed()
    }

    @Test fun groupsWhoseTitlesCollideInHashCodeBothRender() {
        // "Aa" and "BB" have the same String.hashCode.
        source.groupRows.value = listOf(groupRow(1, "Aa"), groupRow(1, "BB"))
        channels()
        show()
        waitFor("Alpha")

        compose.onNodeWithText("Aa").assertIsDisplayed()
        compose.onNodeWithText("BB").assertIsDisplayed()
    }
}
