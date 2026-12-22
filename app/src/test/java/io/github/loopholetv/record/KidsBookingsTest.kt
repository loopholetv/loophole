package io.github.loopholetv.record

import android.app.Application
import io.github.loopholetv.data.db.AppDatabase
import io.github.loopholetv.data.db.ChannelPrefsEntity
import io.github.loopholetv.data.db.ChannelRef
import io.github.loopholetv.data.db.ReminderEntity
import io.github.loopholetv.data.db.addPlaylist
import io.github.loopholetv.data.db.channel
import io.github.loopholetv.data.db.insertChannels
import io.github.loopholetv.data.db.isChannelLockedNow
import io.github.loopholetv.data.parental.KidsKit
import io.github.loopholetv.data.parental.LockState
import io.github.loopholetv.data.parental.PinCheck
import io.github.loopholetv.data.settings.AppSettings
import io.github.loopholetv.ui.nav.Routes
import io.github.loopholetv.ui.nav.kidsBlocked
import java.io.File
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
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

/** Bookings made before a Kids profile started go on; nothing in Kids makes, changes or opens one. */
@OptIn(ExperimentalCoroutinesApi::class)
@Config(application = Application::class)
@RunWith(RobolectricTestRunner::class)
class KidsBookingsTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var kit: KidsKit
    private val db: AppDatabase get() = kit.db
    private val now = Instant.parse("2026-11-22T12:00:00Z")

    private class Surface : ReminderSurface {
        val shown = mutableListOf<ReminderPrompt>()
        override fun show(p: ReminderPrompt) { shown += p }
        override fun dismiss(id: Long) = Unit
    }

    @Before fun setUp() {
        kit = KidsKit(tmp.root)
        kit.withLockedPin()
        kit.lock.kids = true
    }

    @After fun tearDown() = kit.close()

    private suspend fun booked(playlistId: Long, key: String) = db.recordDao().upsertReminder(
        ReminderEntity(
            playlistId = playlistId, channelKey = key, channelName = "Channel One", epgChannelId = "e", title = "News",
            subTitle = null, episodeKey = null, start = now.plusSeconds(60), stop = now.plusSeconds(1860), notifiedAt = null,
        ),
    )

    private fun TestScope.reminders(shown: Surface) = Reminders(
        db, settings = { AppSettings() }, foreground = { true }, canOverlay = { false }, overlay = Surface(), notify = shown,
        clock = { now }, scope = backgroundScope, delayMs = { awaitCancellation() }, launch = {},
    )

    @Test fun aBookedReminderStillDrawsItsCardInKids() = runTest {
        assertTrue(kit.lock.kids)
        val p = db.addPlaylist()
        val id = booked(p, "c1")
        val r = reminders(Surface())
        r.alarm(id).join()
        // The card draws in the app although a Kids profile is in use.
        assertEquals("News", r.inApp.value?.title)
    }

    @Test fun aReminderWatchInKidsKeepsTheLocks() = runTest {
        val p = db.addPlaylist()
        db.insertChannels(channel(p, "c1", 1, groupTitle = "News"))
        db.channelPrefsDao().upsert(ChannelPrefsEntity(p, "c1", locked = true))
        val id = booked(p, "c1")
        val r = reminders(Surface())
        val emitted = mutableListOf<ChannelRef>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { r.watch.toList(emitted) }
        r.alarm(id).join()
        r.answer(id, watch = true)
        // Watch plays the channel through the normal player route, where the lock check stands.
        assertEquals(listOf(ChannelRef(p, "c1")), emitted)
        // A right PIN typed in the Kids profile opens nothing, so that check still refuses the channel.
        assertEquals(PinCheck.Ok, kit.lock.check(KidsKit.PIN))
        assertEquals(LockState.Locked, kit.lock.state.value)
        assertFalse(kit.lock.isUnlocked)
        assertTrue(db.lockDao().isChannelLockedNow(kit.lock.isUnlocked, p, "c1"))
    }

    @Test fun theRecordingRoutesAreBlockedInKids() {
        assertTrue(kidsBlocked(Routes.RECORDINGS))
        assertTrue(kidsBlocked(Routes.RECORDING_PLAYER))
        assertFalse(kidsBlocked(Routes.GUIDE))
        assertFalse(kidsBlocked(Routes.PLAYER))
    }

    @Test fun theBookingCodeNeverReadsTheKidsFlag() {
        val root = listOf("src/main/java", "app/src/main/java").map(::File).first { it.isDirectory }
        val record = root.resolve("io/github/loopholetv/record")
        val readers = record.walkTopDown().filter { it.extension == "kt" }
            .filter { Regex("""isKids|LocalProfileKids|\.kids\b|kidsAtExit""").containsMatchIn(it.readText()) }
            .map { it.name }.toList()
        assertEquals(emptyList<String>(), readers)
        for (name in listOf("RecordingService.kt", "RearmReceiver.kt", "Reminders.kt")) {
            val file = record.walkTopDown().first { it.name == name }
            assertFalse(name, "Kids" in file.readText())
        }
    }
}
