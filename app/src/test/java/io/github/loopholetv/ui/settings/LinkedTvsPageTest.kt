package io.github.loopholetv.ui.settings

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.text.TextLayoutResult
import io.github.loopholetv.data.db.LockCounts
import io.github.loopholetv.data.settings.AppSettings
import io.github.loopholetv.sync.LinkedTvState
import io.github.loopholetv.sync.LinkedTvStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

// Real text measuring, so a long name really is cut.
@Config(qualifiers = "w960dp-h540dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
class LinkedTvsPageTest {
    @get:Rule val compose = createComposeRule()

    private val now = 1_000_000_000L
    private val settings = MutableStateFlow(AppSettings())
    private val linked = MutableStateFlow(true)
    private val tvs = MutableStateFlow(
        listOf(
            LinkedTvStatus("tv-1", "Living room Shield", LinkedTvState.IN_STEP, now - 5_000),
            LinkedTvStatus("tv-2", "Bedroom Fire Stick", LinkedTvState.OFFLINE, null),
        ),
    )
    private val liveProfiles = MutableStateFlow(1)
    private var unlinks = 0
    private var linkAnother = 0

    private fun vm() = SettingsViewModel(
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
        linked = linked,
        linkedTvs = tvs,
        liveProfiles = liveProfiles,
        unlinkThisTv = { unlinks++; linked.value = false },
    )

    private fun show(vm: SettingsViewModel = vm()): SettingsViewModel {
        compose.setContent {
            val ui by vm.state.collectAsState()
            LinkedTvsPage(ui, vm, onLinkAnother = { linkAnother++ }, nowMs = { now }, tickMs = 0)
        }
        compose.waitForIdle()
        return vm
    }

    private fun SemanticsNodeInteraction.focus() = performSemanticsAction(SemanticsActions.RequestFocus)

    private fun SemanticsNodeInteraction.ok() = performKeyInput { pressKey(Key.DirectionCenter) }

    /** The text of every focusable row, top to bottom. */
    private fun rows(): List<String> = compose.onAllNodes(hasClickAction()).fetchSemanticsNodes()
        .sortedBy { it.positionInRoot.y }
        .map { n -> n.config[SemanticsProperties.Text].joinToString(" | ") { it.text } }

    @Test fun rowsAreInOrder() {
        show()
        val r = rows()
        assertEquals(r.toString(), 5, r.size)
        assertTrue(r[0], r[0].startsWith("Keep favourites and My list in step"))
        assertTrue(r[1], r[1].startsWith("Living room Shield"))
        assertTrue(r[2], r[2].startsWith("Bedroom Fire Stick"))
        assertEquals("Link another TV", r[3])
        assertEquals("Unlink this TV", r[4])
    }

    @Test fun statusTextsForEachState() {
        tvs.value = listOf(
            LinkedTvStatus("a", "A", LinkedTvState.IN_STEP, now - 5_000),
            LinkedTvStatus("b", "B", LinkedTvState.OFFLINE, null),
            LinkedTvStatus("c", "C", LinkedTvState.OFF, now - 3 * 60_000),
            LinkedTvStatus("d", "D", LinkedTvState.NEEDS_UPDATE, null),
        )
        show()
        compose.onNodeWithText("In step · Just now").assertExists()
        compose.onNodeWithText("Offline (Loophole closed)").assertExists()
        compose.onNodeWithText("Off · 3 minutes ago").assertExists()
        compose.onNodeWithText("Needs an update").assertExists()
    }

    @Test fun unlinkedTvShowsTheHintAndLinkAction() {
        linked.value = false
        tvs.value = emptyList()
        show()
        compose.onNodeWithText("This TV is not linked. Link it with another TV to share favourites and My list, and to reach both from one phone page.").assertExists()
        compose.onNodeWithText("Link another TV").assertExists().ok()
        assertEquals(1, linkAnother)
        compose.onNodeWithText("Unlink this TV").assertDoesNotExist()
        compose.onNodeWithText("Keep favourites and My list in step").assertDoesNotExist()
    }

    @Test fun switchToggles() {
        val vm = show()
        assertTrue(vm.state.value.options.syncEnabled)
        compose.onNodeWithText("Keep favourites and My list in step").focus().ok()
        compose.waitForIdle()
        assertFalse(settings.value.syncEnabled)
        assertEquals(1, compose.onAllNodesWithText("Off").fetchSemanticsNodes().size)
        compose.onNodeWithText("Keep favourites and My list in step").ok()
        compose.waitForIdle()
        assertTrue(settings.value.syncEnabled)
    }

    @Test fun unlinkAsksFirst() {
        show()
        compose.onNodeWithText("Unlink this TV").focus().ok()
        compose.waitForIdle()
        assertEquals(0, unlinks)
        compose.onNodeWithText("Unlink this TV?", substring = true).assertExists()
        // Cancel goes back to the row, and nothing was forgotten.
        compose.onNodeWithText("Cancel").focus().ok()
        compose.waitForIdle()
        assertEquals(0, unlinks)
        compose.onNodeWithText("Unlink this TV").assertIsFocused()

        compose.onNodeWithText("Unlink this TV").ok()
        compose.waitForIdle()
        compose.onNodeWithText("Unlink").focus().ok()
        compose.waitForIdle()
        assertEquals(1, unlinks)
    }

    @Test fun longNamesEllipsise() {
        tvs.value = listOf(LinkedTvStatus("tv-1", "The television in the room at the very far end of the long upstairs hallway " + "x".repeat(60), LinkedTvState.IN_STEP, null))
        show()
        val node = compose.onNode(hasText("The television", substring = true), useUnmergedTree = true).fetchSemanticsNode()
        val results = ArrayList<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        val layout = results.first()
        assertEquals(1, layout.lineCount)
        assertTrue(layout.isLineEllipsized(0))
    }

    @Test fun focusSurvivesStatusChanges() {
        show()
        compose.onNodeWithText("Bedroom Fire Stick", substring = true).focus().assertIsFocused()

        // The TV changes state and the list changes order: the row keeps its focus (rows are keyed by TV id).
        tvs.value = listOf(
            LinkedTvStatus("tv-2", "Bedroom Fire Stick", LinkedTvState.IN_STEP, now - 1_000),
            LinkedTvStatus("tv-1", "Living room Shield", LinkedTvState.OFFLINE, null),
        )
        compose.waitForIdle()

        compose.onNodeWithText("Bedroom Fire Stick", substring = true).assertIsFocused()
        compose.onNodeWithText("In step · Just now").assertExists()
    }

    @Test fun theUpdateLineShowsOnlyForASync1PeerWithTwoOrMoreProfiles() {
        tvs.value = listOf(
            LinkedTvStatus("a", "Den", LinkedTvState.IN_STEP, now - 5_000, peerSync = 1),
            LinkedTvStatus("b", "Garage", LinkedTvState.IN_STEP, now - 5_000, peerSync = 2),
            LinkedTvStatus("c", "Attic", LinkedTvState.OFFLINE, null, peerSync = null),
        )
        show()
        // One profile: nothing new is said.
        compose.onAllNodesWithText("Update Loophole on Den to share all profiles.", substring = true).assertCountEquals(0)

        liveProfiles.value = 2
        compose.waitForIdle()
        compose.onAllNodesWithText("Update Loophole on Den to share all profiles.", substring = true).assertCountEquals(1)
        compose.onAllNodesWithText("Update Loophole on Garage", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("Update Loophole on Attic", substring = true).assertCountEquals(0)
    }
}
