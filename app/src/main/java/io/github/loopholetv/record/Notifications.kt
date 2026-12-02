package io.github.loopholetv.record

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import io.github.loopholetv.R
import io.github.loopholetv.i18n.ResourcesTexts

/** The notification channels for recordings and reminders. */
object Notifications {
    const val RECORDINGS = "recordings"
    const val REMINDERS = "reminders"

    /**
     * Creates both channels, named in the language of [context]'s resources; safe to call at every start and
     * whenever the language changes (a channel that exists is renamed). Recordings is quiet (it stays up for
     * hours), Reminders is not.
     */
    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val t = ResourcesTexts(context.resources)
        manager.createNotificationChannel(
            NotificationChannel(RECORDINGS, t.get(R.string.common_recordings), NotificationManager.IMPORTANCE_LOW),
        )
        manager.createNotificationChannel(
            NotificationChannel(REMINDERS, t.get(R.string.common_reminders), NotificationManager.IMPORTANCE_HIGH),
        )
    }
}
