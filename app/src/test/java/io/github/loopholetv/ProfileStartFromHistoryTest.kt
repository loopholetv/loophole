package io.github.loopholetv

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import io.github.loopholetv.data.db.ChannelPrefsEntity
import io.github.loopholetv.data.db.ChannelScope
import io.github.loopholetv.data.db.addPlaylist
import io.github.loopholetv.data.db.channel
import io.github.loopholetv.data.db.insertChannels
import io.github.loopholetv.data.profile.ProfileId
import io.github.loopholetv.player.PlaybackState
import io.github.loopholetv.ui.nav.StartPlayback
import io.github.loopholetv.ui.nav.StartSlot
import io.github.loopholetv.ui.nav.resolveStartFor
import io.github.loopholetv.ui.profile.ProfilePickerViewModel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** The start channel comes from the history of the profile chosen, through the real container. */
@RunWith(RobolectricTestRunner::class)
class ProfileStartFromHistoryTest {
    private val app get() = ApplicationProvider.getApplicationContext<LoopholeApp>()
    private val anna = ProfileId.parse("00000000000000aa")!!
    private val ben = ProfileId.parse("00000000000000bb")!!

    @After fun settleUi() = settleMainLooper()

    private fun settle(until: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (until()) return
            Thread.sleep(25)
        }
    }

    private class Seeded(val a: io.github.loopholetv.data.db.ChannelEntity, val b: io.github.loopholetv.data.db.ChannelEntity)

    private fun seed(): Seeded = runBlocking {
        val c = app.container
        c.parentalReady.await()
        for ((id, name) in listOf(anna to "Anna", ben to "Ben")) {
            c.db.profileDao().upsert(
                io.github.loopholetv.data.db.ProfileEntity(id.value, name, 1, false, false, 1, "n", 1, null),
            )
        }
        c.profiles.refresh()
        c.settingsStore.update { it.copy(lastChannelOnStart = true) }
        val playlist = c.db.addPlaylist()
        val rows = c.db.insertChannels(channel(playlist, "a", 1), channel(playlist, "b", 2))
        c.history.record(anna, rows.getValue("a"))
        c.history.record(ben, rows.getValue("b"))
        Seeded(rows.getValue("a"), rows.getValue("b"))
    }

    @Test fun theStartChannelIsResolvedFromThePickedProfilesHistory() {
        val s = seed()
        val c = app.container
        assertEquals(StartPlayback(s.a.id, ChannelScope.All), runBlocking { resolveStartFor(c, anna) })
        assertEquals(StartPlayback(s.b.id, ChannelScope.All), runBlocking { resolveStartFor(c, ben) })
        assertNull("a profile with no history opens the guide", runBlocking { resolveStartFor(c, ProfileId.MAIN) })
    }

    @Test fun aLockedLastChannelIsNotOpened() {
        val s = seed()
        val c = app.container
        runBlocking { c.db.channelPrefsDao().upsert(ChannelPrefsEntity(s.b.playlistId, s.b.key, locked = true)) }
        assertNull(runBlocking { resolveStartFor(c, ben) })
        assertEquals(StartPlayback(s.a.id, ChannelScope.All), runBlocking { resolveStartFor(c, anna) })
    }

    @Test fun thePickerAndAPickOpenNoConnection() {
        val s = seed()
        val c = app.container
        val seen = mutableListOf<PlaybackState>()
        val slot = StartSlot(null)
        val vm = ProfilePickerViewModel(
            c.profiles, c.profileRepository, { slot }, ProfileId.MAIN, { false }, c.parentalLock::relock,
            { id -> resolveStartFor(c, id) },
        )
        settle { vm.state.value.entries.size == 3 }
        seen += c.playback.state.value
        val job = vm.pick(ben)
        settle { job.isCompleted }
        seen += c.playback.state.value
        assertEquals(StartPlayback(s.b.id, ChannelScope.All), slot.take("guide"))
        assertEquals("only the guide opens the channel, after the pick", listOf<PlaybackState>(PlaybackState.Idle, PlaybackState.Idle), seen)
    }
}
