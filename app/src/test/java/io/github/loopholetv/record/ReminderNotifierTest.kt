package io.github.loopholetv.record

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.LocaleList
import androidx.test.core.app.ApplicationProvider
import io.github.loopholetv.R
import io.github.loopholetv.data.settings.AppLanguage
import io.github.loopholetv.i18n.AppLocale
import io.github.loopholetv.i18n.LanguageMirror
import io.github.loopholetv.i18n.SystemAppLocales
import io.github.loopholetv.i18n.resourcesFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.time.Instant
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
class ReminderNotifierTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val prompt = ReminderPrompt(7, "Channel One", "News", Instant.parse("2026-11-22T20:05:00Z"), 0)

    private object NoSystemLocales : SystemAppLocales {
        override fun get(): LocaleList = LocaleList.getEmptyLocaleList()
        override fun set(locales: LocaleList) = Unit
    }

    @Test fun reminderUsesTheMirroredLanguage() {
        // The setting was never loaded: only the synchronous copy knows the language, as at boot.
        LanguageMirror(context).write(AppLanguage.GERMAN)
        val appLocale = AppLocale(context, LanguageMirror(context), NoSystemLocales)
        val notifier = ReminderNotification(context, { ZoneOffset.UTC }, texts = { appLocale.texts() }, localized = { appLocale.context() })

        notifier.show(prompt)

        val texts = appLocale.texts()
        assertEquals("de", texts.locale.language)
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val posted = shadowOf(manager).getNotification("reminder", 7)
        val title = posted.extras.getCharSequence(Notification.EXTRA_TITLE).toString()
        assertEquals(texts.get(R.string.reminder_starting_now, "Channel One"), title)
        assertEquals(resourcesFor("de").getString(R.string.reminder_starting_now, "Channel One"), title)
        assertNotEquals(resourcesFor("en").getString(R.string.reminder_starting_now, "Channel One"), title)
        assertEquals("News · 20:05", posted.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
    }
}
