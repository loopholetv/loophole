package io.github.loopholetv.ui.player

import io.github.loopholetv.data.settings.AspectMode
import io.github.loopholetv.i18n.EnglishTexts
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.i18n.resolve
import io.github.loopholetv.player.Playback
import io.github.loopholetv.player.SleepState
import java.lang.reflect.Proxy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickMenuMultiviewTest {
    private val zeroArgs = listOf(false, true).flatMap { pip -> listOf(false, true).map { pip to it } }

    @Test fun quickMenuIsTheOldListPlusMultiview() {
        for ((pip, pause) in zeroArgs) {
            val old = quickItems(pipSupported = pip, pause = pause)
            val withMultiview = quickItems(pipSupported = pip, pause = pause, multiview = true)
            assertEquals(old.size + 1, withMultiview.size)
            assertEquals(old, withMultiview.filter { it != QuickItem.MULTIVIEW })
            // Right after Channels.
            assertEquals(withMultiview.indexOf(QuickItem.CHANNELS) + 1, withMultiview.indexOf(QuickItem.MULTIVIEW))
        }
    }

    @Test fun anUnrelatedFlagLeavesTheOldListUnchanged() {
        val old = listOf(
            QuickItem.SEARCH, QuickItem.CAST, QuickItem.CHANNELS, QuickItem.VIDEO, QuickItem.AUDIO,
            QuickItem.AUDIO_DELAY, QuickItem.SUBTITLES, QuickItem.ASPECT, QuickItem.SLEEP, QuickItem.FAVOURITE,
            QuickItem.RECORD, QuickItem.OPTIONS, QuickItem.STREAM_INFO, QuickItem.SETTINGS,
        )
        assertEquals(old, quickItems(false))
        assertEquals(old, quickItems(false, startOver = false, previous = false, pause = false))
        assertEquals(old.take(5).let { it.take(3) + QuickItem.PREVIOUS + it.drop(3) }.take(4), quickItems(false, previous = true).take(4))
    }

    @Test fun theCastTileCanBeLeftOutAndNothingElseChanges() {
        val withCast = quickItems(pipSupported = true, pause = true, multiview = true)
        val without = quickItems(pipSupported = true, pause = true, multiview = true, cast = false)
        assertTrue(QuickItem.CAST in withCast)
        assertEquals(withCast.filter { it != QuickItem.CAST }, without)
    }

    @Test fun theGridsOwnItemsNeverShowInThePlayersMenu() {
        val all = quickItems(pipSupported = true, startOver = true, previous = true, pause = true, multiview = true)
        assertTrue(all.none { it in GRID_ITEMS })
    }

    @Test fun notInTheRecordingOrFilmPlayerNorInAReplay() {
        // Only the live player's menu asks for it; the others never pass the flag.
        assertFalse(QuickItem.MULTIVIEW in quickItems(pipSupported = true))
        assertTrue(multiviewTileOffered(offered = true, inPip = false, replaying = false))
        assertFalse(multiviewTileOffered(offered = false, inPip = false, replaying = false))
        assertFalse(multiviewTileOffered(offered = true, inPip = false, replaying = true))
    }

    @Test fun notInPictureInPicture() {
        assertFalse(multiviewTileOffered(offered = true, inPip = true, replaying = false))
    }

    @Test fun whileCastingTheTileSaysStopCastingFirst() {
        val items = quickItems(false, multiview = true)
        val idle = quickEntries(items, QuickValues()).first { it.item == QuickItem.MULTIVIEW }
        assertNull(idle.value)
        assertEquals("Multiview", idle.label.resolve(EnglishTexts))
        val casting = quickEntries(items, QuickValues(casting = true)).first { it.item == QuickItem.MULTIVIEW }
        assertEquals("Stop casting first", casting.value?.resolve(EnglishTexts))
        assertEquals("Multiview", casting.label.resolve(EnglishTexts))
    }

    private class Host(var casting: Boolean = false) : QuickMenuHost {
        var started = 0
        var blocked = 0
        override fun values() = QuickValues(casting = casting, aspect = AspectMode.FIT, sleep = SleepState.Off)
        override fun showChannels() {}
        override fun previousChannel() {}
        override fun watchFromStart() {}
        override fun toggleFavourite() {}
        override fun toggleCasting() {}
        override fun recordNow() {}
        override fun stopRecording() {}
        override fun extendRecording() {}
        override fun openOptions() {}
        override fun showStreamInfo() {}
        override fun saveAspect(mode: AspectMode) {}
        override fun send(event: PlayerEvent) {}
        override fun stayAwake() {}
        override fun startMultiview() { started++ }
        override fun multiviewBlockedByCast() { blocked++ }
    }

    private fun controller(host: Host): QuickMenuController {
        // The menu reads the playback only for track and delay choices; none is made here.
        val playback = Proxy.newProxyInstance(Playback::class.java.classLoader, arrayOf(Playback::class.java)) { _, _, _ -> error("not used") } as Playback
        return QuickMenuController(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            playback = playback,
            itemsNow = { quickItems(false, multiview = true) },
            sleepTimer = null,
            updatePlayback = {},
            host = host,
        )
    }

    @Test fun choosingItNavigatesToMultiviewAndNotWhileCasting() {
        val host = Host()
        val menu = controller(host)
        menu.open()
        menu.pick(QuickItem.MULTIVIEW)
        assertEquals(1, host.started)
        assertEquals(0, host.blocked)
        // The menu closed first.
        assertNull(menu.ui.value)
    }

    @Test fun okWhileCastingOnlyShowsTheNotice() {
        val host = Host(casting = true)
        val menu = controller(host)
        menu.open()
        menu.pick(QuickItem.MULTIVIEW)
        assertEquals(0, host.started)
        assertEquals(1, host.blocked)
        // No navigation, no dialog: the menu stays on its tiles with no list over them.
        val ui = menu.ui.value
        assertNotNull(ui)
        assertNull(ui!!.panel)
        assertEquals(QuickItem.MULTIVIEW, ui.focus)
        assertEquals("Stop casting first", ui.entries.first { it.item == QuickItem.MULTIVIEW }.value?.resolve(EnglishTexts))
    }

    @Test fun theNoticeIsAFixedText() {
        assertEquals("Stop casting first", (UiText.Res(io.github.loopholetv.R.string.multiview_stop_casting_value)).resolve(EnglishTexts))
    }
}
