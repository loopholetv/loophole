package io.github.loopholetv

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import io.github.loopholetv.data.db.ProfileEntity
import io.github.loopholetv.player.PlaybackState
import io.github.loopholetv.setup.HoldReasons
import io.github.loopholetv.ui.nav.showsProfilePicker
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** Which start the activity takes follows the live profiles and whether the start is fresh. */
@RunWith(RobolectricTestRunner::class)
class MainActivityProfileStartTest {
    @After fun settleUi() = settleMainLooper()

    private fun settle(until: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (until()) return
            Thread.sleep(25)
        }
    }

    private fun addSecondProfile(app: LoopholeApp) = runBlocking {
        app.container.db.profileDao().upsert(ProfileEntity("00000000000000aa", "Anna", 1, false, false, 1, "n", 1, null))
    }

    @Test fun aFreshStartWithTwoProfilesHoldsTheStartForThePick() {
        val app = ApplicationProvider.getApplicationContext<LoopholeApp>()
        addSecondProfile(app)
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup()
        settle { app.container.profiles.profiles.value.size == 2 && app.container.holds.has(HoldReasons.Reason.PICKER) }
        assertTrue(app.container.holds.has(HoldReasons.Reason.PICKER))
        assertTrue("nothing plays before the pick", app.container.playback.state.value !is PlaybackState.Playing)
        activity.pause().resume()
        assertTrue("a Home and return does not lift it", app.container.holds.has(HoldReasons.Reason.PICKER))
        activity.destroy()
    }

    @Test fun withOneProfileTheStartPathIsUnchanged() {
        val app = ApplicationProvider.getApplicationContext<LoopholeApp>()
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup()
        settle { app.container.profiles.profiles.value.isNotEmpty() && !app.container.holds.has(HoldReasons.Reason.PICKER) }
        assertFalse(app.container.holds.has(HoldReasons.Reason.PICKER))
        activity.destroy()
    }

    @Test fun languageOrThemeChangeNeverShowsThePicker() {
        assertFalse(showsProfilePicker(fresh = false, liveProfiles = 3))
        assertEquals(true, showsProfilePicker(fresh = true, liveProfiles = 3))
    }

    @Test fun finishingFromTheStartPickerLiftsItsHoldButARecreationKeepsIt() {
        val app = ApplicationProvider.getApplicationContext<LoopholeApp>()
        addSecondProfile(app)
        val recreated = Robolectric.buildActivity(MainActivity::class.java).setup()
        settle { app.container.profiles.profiles.value.size == 2 && app.container.holds.has(HoldReasons.Reason.PICKER) }
        recreated.destroy()
        assertTrue("a recreation carries the hold over to the next activity", app.container.holds.has(HoldReasons.Reason.PICKER))

        val finishing = Robolectric.buildActivity(MainActivity::class.java).setup()
        settle { app.container.holds.has(HoldReasons.Reason.PICKER) }
        finishing.get().finish()
        finishing.destroy()
        assertFalse("Back out of the picker leaves no hold behind", app.container.holds.has(HoldReasons.Reason.PICKER))
    }

    @Test fun oneProfileThatLeftKidsWithoutThePinStartsOnThePicker() {
        val app = ApplicationProvider.getApplicationContext<LoopholeApp>()
        runBlocking { app.container.settingsStore.update { it.copy(kidsAtExit = true) } }
        runBlocking { app.container.profiles.load() }
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup()
        settle { app.container.profiles.profiles.value.isNotEmpty() && app.container.holds.has(HoldReasons.Reason.PICKER) }
        assertEquals(1, app.container.profiles.profiles.value.size)
        assertTrue(app.container.holds.has(HoldReasons.Reason.PICKER))
        activity.destroy()
    }
}
