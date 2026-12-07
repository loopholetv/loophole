package io.github.loopholetv.ui.multiview

import android.app.Application
import io.github.loopholetv.data.db.ChannelScope
import io.github.loopholetv.i18n.EnglishTexts
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.i18n.resolve
import io.github.loopholetv.multiview.GridRig
import io.github.loopholetv.multiview.TileSource
import io.github.loopholetv.multiview.TileStatus
import io.github.loopholetv.multiview.TileUi
import io.github.loopholetv.multiview.recordingInfo
import io.github.loopholetv.player.SleepState
import io.github.loopholetv.player.SleepTimer
import io.github.loopholetv.ui.player.GRID_ITEMS
import io.github.loopholetv.ui.player.QuickItem
import io.github.loopholetv.ui.player.QuickPanel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@Config(application = Application::class)
@RunWith(RobolectricTestRunner::class)
class MultiviewMenuTest {
    private class Rig(val test: TestScope, cap: Int = 4, limit: Int = 4) {
        val grid = GridRig(test, cap, limit)
        val timer = SleepTimer(test.backgroundScope, onExpire = {})
        val vm = MultiviewViewModel(
            grid = grid.controller,
            channelOf = { grid.channels[it] },
            enteringChannelId = 1,
            scope = ChannelScope.All,
            viewScope = test.backgroundScope,
            sleepTimer = timer,
        )
        val exits = mutableListOf<MultiviewExit>()

        init {
            test.backgroundScope.launch { vm.exits.collect { exits += it } }
        }

        fun enter(count: Int) {
            vm.start()
            idle()
            for (id in 2L..count.toLong()) {
                vm.onOk(null)
                vm.pick(grid.live(id))
                idle()
            }
        }

        fun idle() = test.testScheduler.runCurrent()

        /** The menu as it shows once the screen model has caught up. */
        val menu get() = idle().let { vm.menu.value }
        val items get() = menu?.entries?.map { it.item }
    }

    private fun tile(status: TileStatus = TileStatus.Playing, recording: Boolean = false) = TileUi(
        id = 1,
        source = if (recording) TileSource.Recording(1) else TileSource.Live(1, 1),
        status = status,
        name = UiText.Raw("A"),
        hasSound = false,
        recording = recording,
    )

    @Test fun listForALivePicture() {
        assertEquals(
            listOf(
                QuickItem.FULL_SCREEN, QuickItem.CHANGE_PICTURE, QuickItem.REMOVE_PICTURE, QuickItem.ADD_PICTURE,
                QuickItem.SLEEP, QuickItem.LEAVE,
            ),
            multiviewMenuItems(tile(), canAdd = true),
        )
    }

    @Test fun listForARecordingPictureHasPlayPause() {
        assertEquals(
            listOf(
                QuickItem.FULL_SCREEN, QuickItem.CHANGE_PICTURE, QuickItem.REMOVE_PICTURE, QuickItem.ADD_PICTURE,
                QuickItem.PLAY_PAUSE, QuickItem.SLEEP, QuickItem.LEAVE,
            ),
            multiviewMenuItems(tile(recording = true), canAdd = true),
        )
    }

    @Test fun aPictureThatIsNotPlayingHasNoFullScreen() {
        val closed = tile(TileStatus.Closed(UiText.Raw("x")))
        assertFalse(QuickItem.FULL_SCREEN in multiviewMenuItems(closed, canAdd = true))
        assertTrue(QuickItem.CHANGE_PICTURE in multiviewMenuItems(closed, canAdd = true))
    }

    @Test fun listOnTheAddTileIsTheShortOne() {
        assertEquals(
            listOf(QuickItem.ADD_PICTURE, QuickItem.SLEEP, QuickItem.LEAVE),
            multiviewMenuItems(null, canAdd = true),
        )
    }

    @Test fun addPictureIsNotOfferedAtFour() = runTest {
        val r = Rig(this)
        r.enter(4)
        r.vm.onOptions(0)
        assertFalse(QuickItem.ADD_PICTURE in r.items!!)
        assertTrue(QuickItem.REMOVE_PICTURE in r.items!!)
    }

    @Test fun addPictureIsNotOfferedPastTheCap() = runTest {
        val r = Rig(this, cap = 1)
        r.enter(1)
        r.vm.onOptions(0)
        assertFalse(QuickItem.ADD_PICTURE in r.items!!)
        r.vm.dismissMenu()
        // The add tile, which then shows the device's limit instead, offers no add either.
        r.vm.onOptions(null)
        assertEquals(listOf(QuickItem.SLEEP, QuickItem.LEAVE), r.items)
    }

    @Test fun noCastPauseStartOverRecordPipOrTrackItems() = runTest {
        val r = Rig(this)
        r.grid.addRecording(7, recordingInfo())
        r.enter(2)
        val seen = mutableSetOf<QuickItem>()
        for (index in listOf(0, 1, 2, null)) {
            r.vm.onOptions(index)
            seen += r.items.orEmpty()
            r.vm.dismissMenu()
        }
        val banned = setOf(
            QuickItem.CAST, QuickItem.PAUSE, QuickItem.START_OVER, QuickItem.RECORD, QuickItem.PIP, QuickItem.VIDEO,
            QuickItem.AUDIO, QuickItem.AUDIO_DELAY, QuickItem.SUBTITLES, QuickItem.MULTIVIEW, QuickItem.SEARCH,
            QuickItem.SETTINGS, QuickItem.CHANNELS, QuickItem.STREAM_INFO, QuickItem.OPTIONS, QuickItem.ASPECT,
            QuickItem.FAVOURITE, QuickItem.PREVIOUS,
        )
        assertTrue(seen.isNotEmpty())
        assertTrue(seen.none { it in banned })
        assertTrue(seen.all { it in GRID_ITEMS || it == QuickItem.SLEEP })
    }

    @Test fun fullScreenOpensItFullScreen() = runTest {
        val r = Rig(this)
        r.enter(2)
        r.vm.onOptions(1)
        r.vm.pickMenuItem(QuickItem.FULL_SCREEN)
        r.idle()
        assertEquals(GridMode.FullLive(2), r.vm.mode.value)
        assertNull(r.menu)
    }

    @Test fun changePictureOpensThePickerAndReplaces() = runTest {
        val r = Rig(this)
        r.enter(2)
        r.vm.onOptions(1)
        r.vm.pickMenuItem(QuickItem.CHANGE_PICTURE)
        r.idle()
        assertNull(r.menu)
        assertEquals(PickerRequest.Replace(1), r.vm.picker.value)
        r.vm.pick(r.grid.live(3))
        r.idle()
        assertEquals(listOf(r.grid.live(1), r.grid.live(3)), r.grid.controller.ui.value.tiles.map { it.source })
    }

    @Test fun addPictureOpensThePickerInAddMode() = runTest {
        val r = Rig(this)
        r.enter(2)
        r.vm.onOptions(0)
        r.vm.pickMenuItem(QuickItem.ADD_PICTURE)
        assertEquals(PickerRequest.Add, r.vm.picker.value)
    }

    @Test fun removePictureFreesTheConnectionAtOnce() = runTest {
        val r = Rig(this)
        r.enter(2)
        assertEquals(2, r.grid.provider.openNow(r.grid.host))
        r.vm.onOptions(1)
        r.vm.pickMenuItem(QuickItem.REMOVE_PICTURE)
        r.idle()
        assertEquals(1, r.grid.provider.openNow(r.grid.host))
        assertEquals(1, r.grid.controller.ui.value.tiles.size)
        assertNull(r.menu)
    }

    @Test fun leaveMultiviewForgetsAndReturns() = runTest {
        val r = Rig(this)
        r.enter(2)
        r.vm.onOptions(0)
        r.vm.pickMenuItem(QuickItem.LEAVE)
        r.idle()
        assertEquals(1, r.exits.size)
        assertTrue(r.exits.single() is MultiviewExit.ToPlayer)
        assertEquals(0, r.grid.provider.openNow(r.grid.host))
        assertTrue(r.grid.controller.ui.value.tiles.isEmpty())
    }

    @Test fun sleepTimerShowsItsValueAndCycles() = runTest {
        val r = Rig(this)
        r.enter(2)
        r.vm.onOptions(0)
        fun value() = r.menu!!.entries.first { it.item == QuickItem.SLEEP }.value?.resolve(EnglishTexts)
        assertEquals("Off", value())
        r.vm.pickMenuItem(QuickItem.SLEEP)
        val panel = r.menu!!.panel as QuickPanel.Choices
        assertEquals(QuickItem.SLEEP, panel.item)
        r.vm.chooseMenu(QuickItem.SLEEP, "30")
        r.idle()
        assertTrue(r.timer.state.value is SleepState.Running)
        assertEquals("30 min left", value())
        // The list closed back to the tiles with the timer's value showing.
        assertNull(r.menu!!.panel)
        r.vm.pickMenuItem(QuickItem.SLEEP)
        r.vm.chooseMenu(QuickItem.SLEEP, "off")
        r.idle()
        assertEquals(SleepState.Off, r.timer.state.value)
        assertEquals("Off", value())
    }

    @Test fun backClosesTheListThenTheMenu() = runTest {
        val r = Rig(this)
        r.enter(2)
        r.vm.onOptions(0)
        r.vm.pickMenuItem(QuickItem.SLEEP)
        r.vm.closeMenuPanel()
        assertNull(r.menu!!.panel)
        r.vm.dismissMenu()
        assertNull(r.menu)
        // A Back that reaches the screen model while the menu is open closes the menu, not the grid.
        r.vm.onOptions(0)
        r.vm.onBack()
        assertNull(r.menu)
        assertTrue(r.exits.isEmpty())
    }

    @Test fun theMenuClosesWhenItsPictureIsGone() = runTest {
        val r = Rig(this)
        r.enter(3)
        r.vm.onOptions(2)
        r.grid.controller.remove(2)
        r.idle()
        assertNull(r.menu)
        // And a new one can be opened.
        r.vm.onOptions(0)
        assertTrue(r.menu != null)
    }

    @Test fun theMenuClosesWhenALowerPictureIsRemovedFromOutside() = runTest {
        val r = Rig(this)
        r.enter(3)
        r.vm.onOptions(2)
        assertTrue(r.menu != null)
        // Picture 1 goes (a lock, a recording taking it): the menu's index now names another picture.
        r.grid.controller.remove(0)
        r.idle()
        assertNull(r.menu)
    }

    @Test fun noMenuOverThePickerOrFullScreen() = runTest {
        val r = Rig(this)
        r.enter(2)
        r.vm.onOk(null) // opens the picker (the add tile exists)
        r.vm.onOptions(0)
        assertNull(r.menu)
    }
}
