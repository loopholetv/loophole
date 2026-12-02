package io.github.loopholetv.record

import android.app.NotificationManager
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import androidx.test.core.app.ApplicationProvider
import io.github.loopholetv.R
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class NotificationsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val manager get() = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    /** A context whose resources name the two channels differently, standing in for another language. */
    private fun renamed(recordings: String, reminders: String): Context {
        val base = context.resources
        @Suppress("DEPRECATION")
        val stub = object : Resources(base.assets, base.displayMetrics, base.configuration) {
            override fun getString(id: Int): String = when (id) {
                R.string.common_recordings -> recordings
                R.string.common_reminders -> reminders
                else -> base.getString(id)
            }
        }
        return object : ContextWrapper(context) {
            override fun getResources(): Resources = stub
        }
    }

    @Test fun channelsAreNamedInTheLanguageOfTheContext() {
        Notifications.ensureChannels(context)

        assertEquals("Recordings", manager.getNotificationChannel(Notifications.RECORDINGS).name.toString())
        assertEquals("Reminders", manager.getNotificationChannel(Notifications.REMINDERS).name.toString())
    }

    @Test fun channelsAreRenamed() {
        Notifications.ensureChannels(context)
        Notifications.ensureChannels(renamed("Aufnahmen", "Erinnerungen"))

        assertEquals("Aufnahmen", manager.getNotificationChannel(Notifications.RECORDINGS).name.toString())
        assertEquals("Erinnerungen", manager.getNotificationChannel(Notifications.REMINDERS).name.toString())
    }
}
