package io.github.loopholetv.record

import android.app.Application
import io.github.loopholetv.data.db.AppDatabase
import io.github.loopholetv.data.db.ChannelRef
import io.github.loopholetv.data.db.ReminderEntity
import io.github.loopholetv.data.db.inMemoryDb
import io.github.loopholetv.data.settings.AppSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

private class PickerSurface : ReminderSurface {
    val shown = mutableListOf<ReminderPrompt>()
    override fun show(p: ReminderPrompt) { shown += p }
    override fun dismiss(id: Long) {}
}

@Config(application = Application::class)
@RunWith(RobolectricTestRunner::class)
class RemindersPickerTest {
    private lateinit var db: AppDatabase
    private val now = Instant.parse("2026-11-22T12:00:00Z")
    private val overlay = PickerSurface()
    private val notify = PickerSurface()
    private val launched = mutableListOf<ChannelRef>()
    private var canPlay = false
    private var foreground = true
    private var canOverlay = false
    private var autoSwitch = false

    @Before fun setUp() { db = inMemoryDb() }

    @After fun tearDown() { db.close() }

    private suspend fun booked(key: String = "c1"): Long = db.recordDao().upsertReminder(
        ReminderEntity(
            playlistId = 3, channelKey = key, channelName = "Channel One", epgChannelId = "e", title = "News",
            subTitle = null, episodeKey = null, start = now.plusSeconds(60), stop = now.plusSeconds(1860), notifiedAt = null,
        ),
    )

    private fun kotlinx.coroutines.test.TestScope.reminders(delayMs: suspend (Long) -> Unit = { awaitCancellation() }) = Reminders(
        db, settings = { AppSettings(reminderAutoSwitch = autoSwitch) },
        foreground = { foreground }, canOverlay = { canOverlay }, overlay = overlay, notify = notify,
        clock = { now }, scope = backgroundScope, delayMs = delayMs, launch = { launched += it }, canPlay = { canPlay },
    )

    @Test fun aReminderFiringOnThePickerStartsNothingAndDrawsNoCard() = runTest {
        val r = reminders()
        val emitted = mutableListOf<ChannelRef>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { r.watch.toList(emitted) }
        r.alarm(booked()).join()
        assertNull(r.inApp.value)
        assertTrue("no notification either: it waits for the pick", notify.shown.isEmpty() && overlay.shown.isEmpty())
        assertTrue(emitted.isEmpty() && launched.isEmpty())
    }

    @Test fun aReminderFiringOnThePickerIsShownAsACardAfterThePick() = runTest {
        autoSwitch = true
        val gate = CompletableDeferred<Unit>()
        val r = reminders { gate.await() }
        val emitted = mutableListOf<ChannelRef>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { r.watch.toList(emitted) }
        val id = booked()
        r.alarm(id).join()
        r.releaseHeld()
        assertNull("still no choice", r.inApp.value)
        canPlay = true
        r.releaseHeld()
        assertEquals(id, r.inApp.value?.id)
        assertTrue("it never switched before the card was on screen", emitted.isEmpty() && r.timerJob(id) == null)
        r.shown(id)
        assertTrue(r.timerJob(id) != null)
        r.answer(id, watch = true)
        assertEquals(listOf(ChannelRef(3, "c1")), emitted)
    }

    @Test fun aSecondReminderOnThePickerPostsTheFirstAndHoldsTheSecond() = runTest {
        autoSwitch = true
        val r = reminders()
        val first = booked("a")
        val second = booked("b")
        r.alarm(first).join()
        assertTrue(notify.shown.isEmpty())
        r.alarm(second).join()
        assertEquals("the replaced one is notified", listOf(first), notify.shown.map { it.id })
        assertNull("no card while the page is up", r.inApp.value)
        assertTrue("a notification never switches by itself", launched.isEmpty())
        canPlay = true
        r.releaseHeld()
        assertEquals(second, r.inApp.value?.id)
        r.answer(second, watch = false)
        r.releaseHeld()
        assertNull("the slot was emptied by the release", r.inApp.value)
    }

    @Test fun backgroundedWhileHeldDeliversThroughTheBackgroundPathAndClearsTheSlot() = runTest {
        val r = reminders()
        val id = booked()
        r.alarm(id).join()
        r.postHeldAway()
        assertTrue("still in front: it stays held", notify.shown.isEmpty())
        foreground = false
        r.postHeldAway()
        assertEquals(listOf(id), notify.shown.map { it.id })
        canPlay = true
        r.releaseHeld()
        assertNull("the slot is empty", r.inApp.value)

        canOverlay = true
        val other = booked("o")
        canPlay = false
        foreground = true
        r.alarm(other).join()
        foreground = false
        r.postHeldAway()
        assertEquals("with the permission it goes over the other app", listOf(other), overlay.shown.map { it.id })
    }

    @Test fun aDeniedNotificationNeverLosesTheHeldReminder() = runTest {
        var attempts = 0
        val denied = object : ReminderSurface {
            override fun show(p: ReminderPrompt) { attempts++; throw IllegalStateException("denied") }
            override fun dismiss(id: Long) {}
        }
        val r = Reminders(
            db, settings = { AppSettings() }, foreground = { true }, canOverlay = { false }, overlay = overlay, notify = denied,
            clock = { now }, scope = backgroundScope, delayMs = { awaitCancellation() }, canPlay = { canPlay },
        )
        val first = booked("a")
        val second = booked("b")
        r.alarm(first).join()
        r.alarm(second).join()
        assertEquals("the replaced one went to the denied notifier", 1, attempts)
        canPlay = true
        r.releaseHeld()
        assertEquals("the held one is still shown after the pick", second, r.inApp.value?.id)
    }

    @Test fun aWatchTappedBeforeThePickIsTakenAfterIt() = runTest {
        canPlay = true
        val r = reminders()
        val emitted = mutableListOf<ChannelRef>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { r.watch.toList(emitted) }
        val id = booked()
        r.alarm(id).join()
        canPlay = false
        r.answer(id, watch = true)
        assertTrue(emitted.isEmpty())
        assertEquals(ChannelRef(3, "c1"), r.takePending())
        assertNull("given out once", r.takePending())
    }

    @Test fun reminderAutoSwitchCannotFireBeforeAPick() = runTest {
        canPlay = true
        autoSwitch = true
        val gate = CompletableDeferred<Unit>()
        val r = reminders { gate.await() }
        val emitted = mutableListOf<ChannelRef>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { r.watch.toList(emitted) }
        val id = booked()
        r.alarm(id).join()
        r.shown(id)
        canPlay = false
        val timer = r.timerJob(id)!!
        gate.complete(Unit)
        timer.join()
        assertTrue(emitted.isEmpty())
        assertEquals(ChannelRef(3, "c1"), r.takePending())
    }

    @Test fun onlyOneRefIsKept() = runTest {
        canPlay = true
        val r = reminders()
        val a = booked("a")
        val b = booked("b")
        r.alarm(a).join()
        canPlay = false
        r.answer(a, true)
        canPlay = true
        r.alarm(b).join()
        canPlay = false
        r.answer(b, true)
        assertEquals(ChannelRef(3, "b"), r.takePending())
        assertNull(r.takePending())
    }

    @Test fun withTheDefaultGateEverythingIsAsBefore() = runTest {
        val r = Reminders(
            db, settings = { AppSettings() }, foreground = { true }, canOverlay = { false }, overlay = overlay, notify = notify,
            clock = { now }, scope = backgroundScope, delayMs = { awaitCancellation() },
        )
        r.alarm(booked()).join()
        assertTrue(r.inApp.value != null)
    }
}
