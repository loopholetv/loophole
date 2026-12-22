package io.github.loopholetv.ui.manage

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import io.github.loopholetv.data.db.GroupSort
import io.github.loopholetv.data.parental.KidsKit
import io.github.loopholetv.i18n.EnglishTexts
import io.github.loopholetv.ui.parental.LocalPinPrompter
import io.github.loopholetv.ui.parental.PIN_OVERLAY_TAG
import io.github.loopholetv.ui.parental.PinPromptHost
import io.github.loopholetv.ui.parental.PinPrompter
import io.github.loopholetv.ui.profile.LocalProfileKids
import io.github.loopholetv.ui.theme.LoopholeTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The channel and group options, and the hosts that carry them out, in a Kids profile. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-mdpi")
class EditOptionsKidsTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var kit: KidsKit
    private lateinit var prompter: PinPrompter
    private val edits = FakeEditActions()
    private val done = mutableListOf<String>()

    @Before fun setUp() {
        kit = KidsKit(tmp.root)
        prompter = PinPrompter(kit.lock)
    }

    @After fun tearDown() = kit.close()

    private fun channelLabels(kids: Boolean, locked: Boolean = false) = channelEditOptions(
        EnglishTexts, testChannel(customName = "x", customLogo = "http://l.example.test/a.png"), hidden = false, canMove = true,
        locked = locked, lockAvailable = true, kids = kids,
    ) {}.map { it.label }

    private fun groupLabels(kids: Boolean, locked: Boolean = false) = groupEditOptions(
        EnglishTexts, hidden = false, sort = GroupSort.NAME, locked = locked, lockAvailable = true, kids = kids,
    ) {}.map { it.label }

    @Test fun kidsEditOptionsAreOnlyFavouriteAndMyList() {
        // The edit rows are none: Favourite (channels, from the host's own list) and My list (films and shows) are
        // added by their own menus, which carry no edit.
        assertEquals(emptyList<String>(), channelLabels(kids = true))
        assertEquals(emptyList<String>(), channelLabels(kids = true, locked = true))
        assertEquals(emptyList<String>(), groupLabels(kids = true))
        assertEquals(emptyList<String>(), groupLabels(kids = true, locked = true))
    }

    @Test fun aNonKidsMenuIsUnchanged() {
        val channel = channelLabels(kids = false)
        for (label in listOf("Hide channel", "Lock channel", "Rename", "Change logo", "Move")) assertTrue(label, label in channel)
        assertEquals(channelLabels(kids = false), channelEditOptions(
            EnglishTexts, testChannel(customName = "x", customLogo = "http://l.example.test/a.png"), hidden = false, canMove = true,
            locked = false, lockAvailable = true,
        ) {}.map { it.label })
        val group = groupLabels(kids = false)
        for (label in listOf("Hide group", "Lock group", "Rename group", "Move group")) assertTrue(label, label in group)
    }

    @Test fun aLockedGroupOffersNoEnterPinAction() {
        // Neither the options nor the lock rows offer a PIN in Kids: a locked group has no Unlock row.
        assertFalse(groupLabels(kids = true, locked = true).any { "nlock" in it || "PIN" in it })
        assertFalse(channelLabels(kids = true, locked = true).any { "nlock" in it || "PIN" in it })
    }

    private fun padShowing() = compose.onAllNodesWithTag(PIN_OVERLAY_TAG).fetchSemanticsNodes().isNotEmpty()

    private val channelEdit = mutableStateOf<ChannelEdit?>(null)
    private val groupEdit = mutableStateOf<GroupEdit?>(null)

    private fun setHost(kidsLocal: Boolean) {
        val actions = ChannelEditActions(edits, CoroutineScope(Dispatchers.Main.immediate)) {}
        compose.setContent {
            LoopholeTheme {
                CompositionLocalProvider(LocalPinPrompter provides prompter, LocalProfileKids provides kidsLocal) {
                    PinPromptHost(prompter)
                    ChannelEditHost(channelEdit.value, testChannel(), actions) { done += "channel" }
                    GroupEditHost(groupEdit.value, 1, "News", "News", GroupSort.NAME, actions) { done += "group" }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun settle() {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
    }

    @Test fun kidsAskReturnsFalseWithNoPadForTheEditHost() {
        kit.withLockedPin()
        kit.lock.kids = true
        setHost(kidsLocal = true)
        for (edit in listOf(ChannelEdit.Lock, ChannelEdit.Unlock, ChannelEdit.Hide, ChannelEdit.Rename, ChannelEdit.TimeShift)) {
            done.clear()
            compose.runOnUiThread { channelEdit.value = edit }
            settle()
            assertFalse("no pad for $edit", padShowing())
            assertEquals("closed at once for $edit", listOf("channel"), done)
            compose.runOnUiThread { channelEdit.value = null }
            settle()
        }
        for (edit in listOf(GroupEdit.Lock, GroupEdit.Unlock, GroupEdit.Hide, GroupEdit.Rename, GroupEdit.Sort)) {
            done.clear()
            compose.runOnUiThread { groupEdit.value = edit }
            settle()
            assertFalse("no pad for $edit", padShowing())
            assertEquals(listOf("group"), done)
            compose.runOnUiThread { groupEdit.value = null }
            settle()
        }
        assertEquals(emptyList<String>(), edits.calls)
    }

    @Test fun theLockActionsAskNothingEvenIfTheScreenMissedTheFlag() {
        // The prompter's own refusal covers a host that was composed before the profile became Kids.
        kit.withLockedPin()
        kit.lock.kids = true
        setHost(kidsLocal = false)
        compose.runOnUiThread { channelEdit.value = ChannelEdit.Lock }
        settle()
        assertFalse(padShowing())
        compose.runOnUiThread { channelEdit.value = null; groupEdit.value = GroupEdit.Unlock }
        settle()
        assertFalse(padShowing())
        assertEquals(emptyList<String>(), edits.calls)
    }
}
