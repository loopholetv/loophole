package io.github.loopholetv.ui.guide

import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.media3.common.Player
import androidx.paging.testing.asPagingSourceFactory
import io.github.loopholetv.cast.NoCast
import io.github.loopholetv.data.db.ChannelEntity
import io.github.loopholetv.data.db.ChannelScope
import io.github.loopholetv.data.db.GroupRow
import io.github.loopholetv.data.db.GroupSort
import io.github.loopholetv.data.db.ProgrammeEntity
import io.github.loopholetv.data.settings.GuideAction
import io.github.loopholetv.data.settings.KeyBindings
import io.github.loopholetv.i18n.EnglishTexts
import io.github.loopholetv.i18n.resolve
import io.github.loopholetv.player.Playback
import io.github.loopholetv.player.PlaybackState
import io.github.loopholetv.record.BookResult
import io.github.loopholetv.record.Mark
import io.github.loopholetv.ui.manage.FakeEditActions
import io.github.loopholetv.ui.profile.LocalProfileKids
import io.github.loopholetv.ui.theme.LoopholeTheme
import io.github.loopholetv.R
import io.github.loopholetv.i18n.UiText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.ZoneOffset

/** The guide's view model and dialogs in a Kids profile: nothing is booked, edited or opened from Settings. */
@OptIn(ExperimentalCoroutinesApi::class)
class GuideKidsTest {
    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    private class IdlePlayback : Playback {
        override val player: Player get() = error("not used")
        override val state: StateFlow<PlaybackState> = MutableStateFlow(PlaybackState.Idle)
        override fun play(channel: ChannelEntity) = Unit
        override fun stop() = Unit
        override fun playArchive(channel: ChannelEntity, request: io.github.loopholetv.player.catchup.ArchiveRequest) = Unit
        override suspend fun handOff(channel: ChannelEntity): io.github.loopholetv.player.Handoff? = null
    }

    private val channels = listOf(channel(1, "News"), channel(2, "Sport"))
    private val now = Instant.parse("2026-11-08T01:47:00Z")
    private val kids = MutableStateFlow(true)
    private val edits = FakeEditActions()
    private val calls = mutableListOf<String>()

    private val schedule = object : ScheduleActions {
        override suspend fun remind(c: ChannelEntity, p: ProgrammeEntity) { calls += "remind" }
        override suspend fun remindSeries(c: ChannelEntity, p: ProgrammeEntity) { calls += "remindSeries" }
        override suspend fun record(c: ChannelEntity, p: ProgrammeEntity): BookResult { calls += "record"; return BookResult.AlreadyBooked }
        override suspend fun recordSeries(c: ChannelEntity, p: ProgrammeEntity) { calls += "recordSeries" }
        override suspend fun recordNow(c: ChannelEntity): BookResult { calls += "recordNow"; return BookResult.AlreadyBooked }
        override suspend fun stopRecording(c: ChannelEntity) { calls += "stopRecording" }
        override suspend fun extend(c: ChannelEntity, byMinutes: Int) { calls += "extend" }
        override suspend fun cancelFor(c: ChannelEntity, p: ProgrammeEntity, mark: Mark) { calls += "cancel" }
    }

    private val hasFilms = MutableStateFlow(true)
    private val hasShows = MutableStateFlow(true)
    private val hasPin = MutableStateFlow(true)

    private fun channel(id: Long, group: String) = ChannelEntity(
        id = id, playlistId = 1, key = "k$id", number = id.toInt(), name = "Channel $id", streamUrl = "http://s.example.test/$id",
        logo = null, groupTitle = group, groupOrder = 0, sortOrder = id.toInt(), tvgId = null, tvgName = null,
        userAgent = null, referrer = null, catchupType = null, catchupDays = null, catchupSource = null,
        epgChannelId = "e$id",
    )

    private fun showing() = ProgrammeEntity(
        epgChannelId = "e1", start = now.plusSeconds(3600), stop = now.plusSeconds(5400), title = "Match", subTitle = null,
        description = null, category = null, generation = 1,
    )

    private fun vm(bindings: KeyBindings = KeyBindings.DEFAULT) = GuideViewModel(
        groupRows = MutableStateFlow(listOf(GroupRow(1, "News", "News", 0, 1, "P", GroupSort.PLAYLIST), GroupRow(1, "Sport", "Sport", 1, 1, "P", GroupSort.PLAYLIST))),
        channelPages = { _ -> channels.asPagingSourceFactory()() },
        programmes = { keys, _, _ -> flowOf(keys.associateWith { emptyList() }) },
        latestStop = { null },
        playback = IdlePlayback(),
        clock = { now },
        zone = ZoneOffset.UTC,
        edits = edits,
        hasFilms = hasFilms,
        hasShows = hasShows,
        hasPin = hasPin,
        keyBindings = flowOf(bindings),
        cast = NoCast,
        schedule = schedule,
        isKids = kids,
    )

    @Test fun theRailOfAKidsViewModelDropsUnlockSettingsTvsAndRecordings() = runTest {
        val vm = vm()
        runCurrent()
        val items = vm.railItems.value
        for (item in listOf(RailItem.LOCK, RailItem.SETTINGS, RailItem.TVS, RailItem.RECORDINGS)) assertFalse("$item", item in items)
        assertTrue(RailItem.SEARCH in items && RailItem.TV in items && RailItem.MOVIES in items)
        kids.value = false
        runCurrent()
        for (item in listOf(RailItem.LOCK, RailItem.SETTINGS, RailItem.TVS, RailItem.RECORDINGS)) assertTrue("$item", item in vm.railItems.value)
    }

    @Test fun aKidsProfileBooksAndCancelsNothing() = runTest {
        val vm = vm()
        runCurrent()
        val p = showing()
        vm.remind(channels[0], p)
        vm.remindSeries(channels[0], p)
        vm.record(channels[0], p)
        vm.recordSeries(channels[0], p)
        vm.recordNow(channels[0])
        vm.stopRecording(channels[0])
        vm.cancel(channels[0], p, Mark.REMINDER)
        vm.onDetailsButton(channels[0], p, DetailsButton.RECORD)
        runCurrent()
        assertEquals(emptyList<String>(), calls)
    }

    @Test fun outsideKidsTheSameCallsBook() = runTest {
        kids.value = false
        val vm = vm()
        runCurrent()
        val p = showing()
        vm.remind(channels[0], p)
        vm.record(channels[0], p)
        vm.recordNow(channels[0])
        runCurrent()
        assertEquals(listOf("remind", "record", "recordNow"), calls)
    }

    @Test fun aKidsProfileEditsNothingTheHouseSees() = runTest {
        val vm = vm()
        runCurrent()
        vm.hideChannel(channels[0])
        vm.hideGroup(GroupItem(ChannelScope.Group(1, "News"), UiText.Raw("News"), 1))
        vm.startGroupMove(GroupItem(ChannelScope.Group(1, "News"), UiText.Raw("News"), 1))
        vm.moveBy(1)
        runCurrent()
        assertEquals(emptyList<String>(), edits.calls)
        assertEquals(null, vm.movingGroup.value)
    }

    @Test fun outsideKidsAHideIsWritten() = runTest {
        kids.value = false
        val vm = vm()
        runCurrent()
        vm.hideChannel(channels[0])
        runCurrent()
        assertEquals(listOf("setHidden(1:k1, true)"), edits.calls)
    }

    @Test fun theSettingsButtonBindingOpensNothingInKids() = runTest {
        val bindings = KeyBindings.DEFAULT.copy(guide = mapOf(KeyEvent.KEYCODE_PROG_BLUE to GuideAction.SETTINGS))
        val vm = vm(bindings)
        runCurrent()
        val events = mutableListOf<GuideEvent>()
        backgroundScope.launch { vm.events.collect { events += it } }
        runCurrent()
        assertTrue(vm.onGuideKey(KeyEvent.KEYCODE_PROG_BLUE, null))
        runCurrent()
        assertEquals(emptyList<GuideEvent>(), events)
        kids.value = false
        assertTrue(vm.onGuideKey(KeyEvent.KEYCODE_PROG_BLUE, null))
        runCurrent()
        assertEquals(listOf<GuideEvent>(GuideEvent.OpenSettings), events)
    }

    @Test fun anEmptyKidsGuideNamesNeitherSettingsNorCopyFromAnotherTv() {
        val hint = emptyHintFor(false, ChannelScope.All, listEmpty = true, noPlaylists = true, kids = true)
        assertEquals(UiText.Res(R.string.kids_no_playlist_hint), hint)
        assertFalse(showsCopyFromAnotherTv(hint))
        val text = hint!!.resolve(EnglishTexts)
        assertFalse("Settings" in text || "Copy" in text)
        // Outside Kids the hint and its button are as they were.
        val plain = emptyHintFor(false, ChannelScope.All, listEmpty = true, noPlaylists = true)
        assertTrue(showsCopyFromAnotherTv(plain))
        assertEquals(plain, emptyHintFor(false, ChannelScope.All, listEmpty = true, noPlaylists = true, kids = false))
        // Another empty state is the same in Kids.
        assertEquals(
            emptyHintFor(true, ChannelScope.All, listEmpty = true),
            emptyHintFor(true, ChannelScope.All, listEmpty = true, kids = true),
        )
    }

    @Test fun detailsButtonsAreNoneInKidsAndFourOtherwise() {
        assertEquals(emptyList<DetailsButton>(), detailsButtons(CellBookings.NONE, kids = true))
        assertEquals(emptyList<DetailsButton>(), detailsButtons(CellBookings(reminder = true, recording = true), kids = true))
        assertEquals(4, detailsButtons(CellBookings.NONE).size)
        assertEquals(4, detailsButtons(CellBookings.NONE, kids = false).size)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-mdpi")
class GuideKidsScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val p = ProgrammeEntity(
        epgChannelId = "e1", start = Instant.parse("2026-11-08T05:00:00Z"), stop = Instant.parse("2026-11-08T06:00:00Z"),
        title = "Match", subTitle = null, description = "A game", category = null, generation = 1,
    )
    private val format = GuideFormat(true, ZoneOffset.UTC)

    private fun show(kids: Boolean) {
        compose.setContent {
            LoopholeTheme {
                CompositionLocalProvider(LocalProfileKids provides kids) {
                    ProgrammeDetailsDialog(p, format, booked = CellBookings.NONE, bookable = true, warning = null, onButton = {}, onClose = {})
                }
            }
        }
        compose.waitForIdle()
    }

    @Test fun theProgrammePageOffersNoBookingInKids() {
        show(kids = true)
        compose.onNodeWithText("Match").assertIsDisplayed()
        for (label in listOf("Remind me", "Remind series", "Record", "Record series")) {
            assertTrue(label, compose.onAllNodesWithTextSafe(label).isEmpty())
        }
        compose.onNodeWithText("Close").assertIsDisplayed()
    }

    @Test fun theProgrammePageOffersTheBookingsOutsideKids() {
        show(kids = false)
        for (label in listOf("Remind me", "Remind series", "Record series")) {
            assertTrue(label, compose.onAllNodesWithTextSafe(label).isNotEmpty())
        }
    }

    @Test fun theEmptyStateOfAKidsGuideHasNoCopyButton() {
        val focus = FocusRequester()
        compose.setContent {
            LoopholeTheme {
                GuideEmptyState(UiText.Res(R.string.kids_no_playlist_hint), onCopyFromAnotherTv = {}, buttonFocus = focus)
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("No playlist yet. Ask a grown-up to set one up.").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithTextSafe("Copy from another TV").isEmpty())
    }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithTextSafe(text: String) =
        onAllNodes(androidx.compose.ui.test.hasText(text)).fetchSemanticsNodes()
}
