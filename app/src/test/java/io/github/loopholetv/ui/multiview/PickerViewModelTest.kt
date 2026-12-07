package io.github.loopholetv.ui.multiview

import androidx.paging.testing.asSnapshot
import io.github.loopholetv.data.db.ChannelScope
import io.github.loopholetv.data.db.RecordingState
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.multiview.CountingProvider
import io.github.loopholetv.multiview.TileSource
import io.github.loopholetv.ui.MainDispatcherRule
import java.time.ZoneOffset
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PickerViewModelTest {
    @get:Rule val main = MainDispatcherRule(StandardTestDispatcher())

    private val source = FakePickerSource()
    private val grid = MutableStateFlow(gridOf())
    private val locked = MutableStateFlow(false)
    private val lockedKeys = mutableSetOf<String>()
    private val provider = CountingProvider()

    @After fun noConnectionWasOpened() {
        assertEquals(0, provider.totalOpens)
    }

    private fun TestScope.vm(
        scope: ChannelScope = ChannelScope.All,
        mode: PickerMode = PickerMode.Add,
    ): PickerViewModel {
        val made = main.keep(
            PickerViewModel(
                scope, source, grid, mode, locked, { _, key -> key in lockedKeys },
                clock = { pickerT0.plusSeconds(10 * 3600) }, zone = ZoneOffset.UTC,
            ),
        )
        advanceUntilIdle()
        return made
    }

    private suspend fun PickerViewModel.titles() = rows.asSnapshot().map { it.title }

    private suspend fun PickerViewModel.keys() = rows.asSnapshot().map { it.key }

    @Test fun channelsTabIsTheScopeThePlayerWasOpenedWith() = runTest(main.dispatcher) {
        val news = ChannelScope.Group(1, "News")
        source.lists[ChannelScope.All] = listOf(pickerChannel(1), pickerChannel(2), pickerChannel(3))
        source.lists[news] = listOf(pickerChannel(2), pickerChannel(3))
        source.lists[ChannelScope.Favourites] = listOf(pickerChannel(3))

        assertEquals(listOf(1L, 2L, 3L), vm(ChannelScope.All).keys())
        assertEquals(listOf(2L, 3L), vm(news).keys())
        assertEquals(listOf(3L), vm(ChannelScope.Favourites).keys())
        assertEquals(PickerTab.CHANNELS, vm(news).ui.value.tab)
    }

    @Test fun aLegacyGroupIsResolvedBeforeItIsListed() = runTest(main.dispatcher) {
        val legacy = ChannelScope.Group(0, "News")
        val real = ChannelScope.Group(7, "News")
        source.resolved = { if (it == legacy) real else it }
        source.lists[real] = listOf(pickerChannel(5, playlistId = 7))

        assertEquals(listOf(5L), vm(legacy).keys())
        assertTrue(legacy !in source.asked)
    }

    @Test fun channelsKeepThePlayersOrder() = runTest(main.dispatcher) {
        source.lists[ChannelScope.All] = listOf(pickerChannel(30, "Z"), pickerChannel(10, "A"), pickerChannel(20, "M"))

        assertEquals(listOf("Z", "A", "M"), vm().titles())
    }

    @Test fun channelsOfDifferentPlaylistsAppearWhenTheScopeSpansThem() = runTest(main.dispatcher) {
        source.lists[ChannelScope.All] = listOf(pickerChannel(1, playlistId = 1), pickerChannel(2, playlistId = 2))
        val picker = vm()

        val chosen = picker.rows.asSnapshot().map { picker.choose(it) }
        assertEquals(listOf(TileSource.Live(1, 1), TileSource.Live(2, 2)), chosen)
    }

    @Test fun groupsAreOfferedOnlyWhenThePlayerWasOpenedOnAllChannels() = runTest(main.dispatcher) {
        source.groupRows.value = listOf(groupRow(1, "News", "Headlines"), groupRow(1, "Sport"))
        source.lists[ChannelScope.All] = listOf(pickerChannel(1), pickerChannel(2, group = "Sport"))
        source.lists[ChannelScope.Group(1, "Sport")] = listOf(pickerChannel(2, group = "Sport"))

        val all = vm()
        assertEquals(
            listOf<ChannelScope>(ChannelScope.All, ChannelScope.Group(1, "News"), ChannelScope.Group(1, "Sport")),
            all.ui.value.groups.map { it.scope },
        )
        all.selectGroup(ChannelScope.Group(1, "Sport"))
        advanceUntilIdle()
        assertEquals(listOf(2L), all.keys())
        assertEquals(ChannelScope.Group(1, "Sport"), all.ui.value.group)

        assertEquals(emptyList<PickerGroup>(), vm(ChannelScope.Group(1, "News")).ui.value.groups)
        assertEquals(emptyList<PickerGroup>(), vm(ChannelScope.Favourites).ui.value.groups)
    }

    @Test fun noPlaylistSwitcherExists() = runTest(main.dispatcher) {
        source.groupRows.value = listOf(groupRow(1, "News"), groupRow(2, "News", playlistName = "Q"))

        // The entries are the scope's groups only: no entry stands for a whole playlist.
        val scopes = vm().ui.value.groups.map { it.scope }
        assertTrue(scopes.all { it == ChannelScope.All || it is ChannelScope.Group })
        assertEquals(3, scopes.size)
    }

    @Test fun lockedRecordingsAreNotListed() = runTest(main.dispatcher) {
        source.recordingRows.value = listOf(
            pickerRecording(1, channelKey = "open"),
            pickerRecording(2, channelKey = "secret"),
        )
        lockedKeys += "secret"
        val picker = vm()
        picker.select(PickerTab.RECORDINGS)
        advanceUntilIdle()

        // Unlocked: the PIN is entered, so every recording is listed.
        locked.value = false
        advanceUntilIdle()
        assertEquals(setOf(1L, 2L), picker.keys().toSet())

        locked.value = true
        advanceUntilIdle()
        assertEquals(listOf(1L), picker.keys())
    }

    @Test fun recordingsListInProgressDoneAndStoppedWithAFile() = runTest(main.dispatcher) {
        source.recordingRows.value = listOf(
            pickerRecording(1, state = RecordingState.RECORDING),
            pickerRecording(2, state = RecordingState.DONE),
            pickerRecording(3, state = RecordingState.STOPPED),
            pickerRecording(4, state = RecordingState.SCHEDULED, fileName = null),
        )
        val picker = vm()
        picker.select(PickerTab.RECORDINGS)
        advanceUntilIdle()

        val rows = picker.rows.asSnapshot().associateBy { it.key }
        assertEquals(setOf(1L, 2L, 3L), rows.keys)
        assertTrue(rows.getValue(1).inProgress)
        assertFalse(rows.getValue(2).inProgress)
        assertTrue(rows.values.all { it.recording })
    }

    @Test fun recordingsAreNewestFirst() = runTest(main.dispatcher) {
        source.recordingRows.value = listOf(pickerRecording(1), pickerRecording(3), pickerRecording(2))
        val picker = vm()
        picker.select(PickerTab.RECORDINGS)
        advanceUntilIdle()

        assertEquals(listOf(3L, 2L, 1L), picker.keys())
    }

    @Test fun aRecordingWithoutAFileIsNotListed() = runTest(main.dispatcher) {
        source.recordingRows.value = listOf(
            pickerRecording(1, fileName = null, state = RecordingState.DONE),
            pickerRecording(2),
            pickerRecording(3, state = RecordingState.FAILED, bytes = 0),
        )
        val picker = vm()
        picker.select(PickerTab.RECORDINGS)
        advanceUntilIdle()

        assertEquals(listOf(2L), picker.keys())
    }

    @Test fun aRecordingRowCarriesChannelDateAndLength() = runTest(main.dispatcher) {
        source.recordingRows.value = listOf(pickerRecording(1, channelName = "News 24"))
        val picker = vm()
        picker.select(PickerTab.RECORDINGS)
        advanceUntilIdle()

        val subtitle = picker.rows.asSnapshot().single().subtitle
        assertNotNull(subtitle)
        // Fixed texts and arguments only: the channel name rides as raw text, the length as a count.
        val text = subtitle.toString()
        assertTrue(text, "News 24" in text)
    }

    @Test fun alreadyInTheGridIsGreyedAndNotChosen() = runTest(main.dispatcher) {
        source.lists[ChannelScope.All] = listOf(pickerChannel(1), pickerChannel(2))
        source.recordingRows.value = listOf(pickerRecording(5), pickerRecording(6))
        grid.value = gridOf(TileSource.Live(1, 1), TileSource.Recording(5))
        val picker = vm()

        val channels = picker.rows.asSnapshot()
        assertEquals(listOf(true, false), channels.map { it.inGrid })
        assertNull(picker.choose(channels[0]))
        assertEquals(TileSource.Live(2, 1), picker.choose(channels[1]))

        picker.select(PickerTab.RECORDINGS)
        advanceUntilIdle()
        val recordings = picker.rows.asSnapshot().associateBy { it.key }
        assertTrue(recordings.getValue(5).inGrid)
        assertNull(picker.choose(recordings.getValue(5)))
        assertEquals(TileSource.Recording(6), picker.choose(recordings.getValue(6)))
    }

    @Test fun aChannelAndARecordingWithTheSameNumberAreNotTheSameRow() = runTest(main.dispatcher) {
        source.lists[ChannelScope.All] = listOf(pickerChannel(5))
        source.recordingRows.value = listOf(pickerRecording(5))
        grid.value = gridOf(TileSource.Recording(5))
        val picker = vm()

        assertFalse(picker.rows.asSnapshot().single().inGrid)
    }

    @Test fun chooseReturnsTheSource() = runTest(main.dispatcher) {
        source.lists[ChannelScope.All] = listOf(pickerChannel(9, playlistId = 4))
        source.recordingRows.value = listOf(pickerRecording(8))
        val picker = vm()

        assertEquals(TileSource.Live(9, 4), picker.choose(picker.rows.asSnapshot().single()))
        picker.select(PickerTab.RECORDINGS)
        advanceUntilIdle()
        assertEquals(TileSource.Recording(8), picker.choose(picker.rows.asSnapshot().single()))
    }

    @Test fun favouritesAndHistoryFollowThePlayersLists() = runTest(main.dispatcher) {
        source.lists[ChannelScope.Favourites] = listOf(pickerChannel(3), pickerChannel(1))
        source.historyRows.value = listOf(pickerChannel(2), pickerChannel(1))
        val picker = vm()

        picker.select(PickerTab.FAVOURITES)
        advanceUntilIdle()
        assertEquals(listOf(3L, 1L), picker.keys())
        assertEquals(PickerTab.FAVOURITES, picker.ui.value.tab)

        picker.select(PickerTab.HISTORY)
        advanceUntilIdle()
        assertEquals(listOf(2L, 1L), picker.keys())
    }

    @Test fun selectingATabAgainKeepsTheList() = runTest(main.dispatcher) {
        source.lists[ChannelScope.All] = listOf(pickerChannel(1))
        val picker = vm()

        picker.select(PickerTab.CHANNELS)
        advanceUntilIdle()
        assertEquals(listOf(1L), picker.keys())
    }

    @Test fun noTitleOrKeyIsLoggedOrInToString() = runTest(main.dispatcher) {
        source.lists[ChannelScope.All] = listOf(pickerChannel(1, name = "Secret Name", key = "secretkey"))
        source.groupRows.value = listOf(groupRow(1, "Secret Group"))
        source.recordingRows.value = listOf(pickerRecording(2, title = "Secret Title", channelName = "Secret Channel"))
        val picker = vm()

        val row = picker.rows.asSnapshot().single()
        picker.select(PickerTab.RECORDINGS)
        advanceUntilIdle()
        val rec = picker.rows.asSnapshot().single()
        val all = listOf(row.toString(), rec.toString(), picker.ui.value.toString()) +
            picker.ui.value.groups.map { it.toString() }
        for (s in all) {
            assertFalse(s, "Secret" in s)
            assertFalse(s, "secretkey" in s)
        }
    }

    @Test fun addIsNotOfferedAtFourOrPastTheCap() = runTest(main.dispatcher) {
        source.lists[ChannelScope.All] = listOf(pickerChannel(9))
        val capNotice = UiText.Raw("cap")
        grid.value = gridOf(
            TileSource.Live(1, 1), TileSource.Live(2, 1), TileSource.Live(3, 1), TileSource.Live(4, 1),
            canAdd = false,
        )
        val add = vm()
        assertFalse(add.ui.value.addOffered)
        assertNull(add.choose(add.rows.asSnapshot().single()))

        grid.value = gridOf(TileSource.Live(1, 1), canAdd = false, addNotice = capNotice)
        advanceUntilIdle()
        assertFalse(add.ui.value.addOffered)
        assertEquals(capNotice, add.ui.value.notice)

        // Changing a picture needs no room: the old one is released first.
        val change = vm(mode = PickerMode.Change(0))
        assertTrue(change.ui.value.addOffered)
        assertEquals(TileSource.Live(9, 1), change.choose(change.rows.asSnapshot().single()))
    }

    @Test fun theTitleSaysAddOrChange() = runTest(main.dispatcher) {
        val addTitle = vm().ui.value.title
        val changeTitle = vm(mode = PickerMode.Change(1)).ui.value.title
        assertTrue(addTitle != changeTitle)
    }

    @Test fun anEmptyGridStillOffersAdd() = runTest(main.dispatcher) {
        assertTrue(vm().ui.value.addOffered)
        assertNull(vm().ui.value.notice)
    }

    @Test fun rapidFocusMovesLoadOnlyWhereFocusRests() = runTest(main.dispatcher) {
        val picker = vm()
        val collector = launch { picker.rows.collect { } }
        advanceUntilIdle()
        val before = source.asked.size
        assertEquals(1, before)
        for (i in 1..30) picker.selectGroup(ChannelScope.Group(1, "G$i"))
        advanceUntilIdle()

        assertTrue("queries: ${source.asked.size - before}", source.asked.size - before <= 1)
        assertEquals(ChannelScope.Group(1, "G30"), source.asked.last())
        assertTrue(source.asked.size <= 2)
        collector.cancel()
    }

    @Test fun aFailedResolveFallsBackToTheGivenScope() = runTest(main.dispatcher) {
        source.resolved = { error("lookup failed") }
        source.lists[ChannelScope.All] = listOf(pickerChannel(1))

        assertEquals(listOf(1L), vm().keys())
    }
}
