package io.github.loopholetv.ui.multiview

import androidx.paging.testing.asSnapshot
import io.github.loopholetv.data.db.ChannelScope
import io.github.loopholetv.multiview.CountingProvider
import io.github.loopholetv.ui.MainDispatcherRule
import java.time.ZoneOffset
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** The Multiview picker of a Kids profile: live channels only. */
@OptIn(ExperimentalCoroutinesApi::class)
class PickerKidsTest {
    @get:Rule val main = MainDispatcherRule(StandardTestDispatcher())

    private val source = FakePickerSource()
    private val grid = MutableStateFlow(gridOf())
    private val kids = MutableStateFlow(true)
    private val provider = CountingProvider()

    @After fun noConnectionWasOpened() {
        assertEquals(0, provider.totalOpens)
    }

    private fun TestScope.vm(): PickerViewModel {
        val made = main.keep(
            PickerViewModel(
                ChannelScope.All, source, grid, PickerMode.Add, MutableStateFlow(false), { _, _ -> false },
                clock = { pickerT0.plusSeconds(10 * 3600) }, zone = ZoneOffset.UTC, isKids = kids,
            ),
        )
        advanceUntilIdle()
        return made
    }

    @Test fun multiviewPickerHasNoRecordingsTabOrTilesInKids() = runTest(main.dispatcher) {
        source.lists[ChannelScope.All] = listOf(pickerChannel(1))
        source.recordingRows.value = listOf(pickerRecording(1), pickerRecording(2))
        val vm = vm()
        assertEquals(listOf(PickerTab.CHANNELS, PickerTab.FAVOURITES, PickerTab.HISTORY), vm.ui.value.tabs)
        // Asking for the tab anyway changes nothing, and a list that was asked for is empty.
        vm.select(PickerTab.RECORDINGS)
        advanceUntilIdle()
        assertEquals(PickerTab.CHANNELS, vm.ui.value.tab)
        assertEquals(listOf(1L), vm.rows.asSnapshot().map { it.key })
        assertTrue(vm.rows.asSnapshot().none { it.recording })
    }

    @Test fun aKidsPickerThatWasOnTheRecordingsTabListsNoRecording() = runTest(main.dispatcher) {
        kids.value = false
        source.recordingRows.value = listOf(pickerRecording(1))
        val vm = vm()
        vm.select(PickerTab.RECORDINGS)
        advanceUntilIdle()
        assertEquals(listOf(1L), vm.rows.asSnapshot().map { it.key })
        kids.value = true
        advanceUntilIdle()
        assertEquals(emptyList<Long>(), vm.rows.asSnapshot().map { it.key })
    }

    @Test fun kidsTurningOnMovesThePickerOffTheRecordingsTab() = runTest(main.dispatcher) {
        kids.value = false
        source.recordingRows.value = listOf(pickerRecording(1))
        val vm = vm()
        vm.select(PickerTab.RECORDINGS)
        advanceUntilIdle()
        assertEquals(PickerTab.RECORDINGS, vm.ui.value.tab)
        kids.value = true
        advanceUntilIdle()
        assertEquals(PickerTab.CHANNELS, vm.ui.value.tab)
        assertTrue(PickerTab.RECORDINGS !in vm.ui.value.tabs)
    }

    @Test fun anotherProfilesPickerStillOffersRecordings() = runTest(main.dispatcher) {
        kids.value = false
        source.recordingRows.value = listOf(pickerRecording(1))
        val vm = vm()
        assertEquals(PickerTab.entries, vm.ui.value.tabs)
        vm.select(PickerTab.RECORDINGS)
        advanceUntilIdle()
        assertEquals(PickerTab.RECORDINGS, vm.ui.value.tab)
        assertEquals(listOf(1L), vm.rows.asSnapshot().map { it.key })
        assertFalse(vm.rows.asSnapshot().isEmpty())
    }
}
