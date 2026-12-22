package io.github.loopholetv

import android.app.Application
import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.loopholetv.data.db.AppDatabase
import io.github.loopholetv.data.db.ProfileEntity
import io.github.loopholetv.data.parental.LockState
import io.github.loopholetv.data.parental.PinHasher
import io.github.loopholetv.data.profile.ProfileId
import io.github.loopholetv.data.settings.SettingsStore
import io.github.loopholetv.setup.HoldReasons
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A fresh container over stored state that has a Kids profile in use: the lock knows about Kids by the time
 * `parentalReady` completes, so no read can come before it. The plain application is used so that nothing builds
 * a container before the state is stored.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AppContainerKidsStartTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val kid = ProfileId.parse("00000000000000cc")!!

    private fun seed(kidsInUse: Boolean) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val db = Room.databaseBuilder(context, AppDatabase::class.java, "loophole.db").build()
        try {
            db.profileDao().upsert(ProfileEntity(kid.value, "Kid", 1, true, false, 1, "n", 1, null))
        } finally {
            db.close()
        }
        val store = SettingsStore(PreferenceDataStoreFactory.create(scope = scope) { context.preferencesDataStoreFile("settings") })
        val salt = PinHasher.newSalt()
        val hash = PinHasher.hash("1234", salt)
        store.update {
            it.copy(
                parental = it.parental.copy(pinHash = hash, pinSalt = salt),
                activeProfile = if (kidsInUse) kid.value else it.activeProfile,
                kidsAtExit = kidsInUse,
            )
        }
        scope.cancel()
    }

    @Test fun aRestoredActivityInKidsHasKidsSetBeforeAnyRead() {
        seed(kidsInUse = true)
        val c = AppContainer(context)
        runBlocking { c.parentalReady.await() }
        assertTrue("the lock knows before anything reads it", c.parentalLock.kids)
        assertTrue(c.parentalLock.kidsAtExit)
        assertTrue(c.holds.has(HoldReasons.Reason.KIDS))
        assertEquals(LockState.Locked, c.parentalLock.state.value)
        assertFalse(c.parentalLock.isUnlocked)
        assertEquals(kid, c.profiles.activeId.value)
    }

    @Test fun aPlainStartIsNotKids() {
        seed(kidsInUse = false)
        val c = AppContainer(context)
        runBlocking { c.parentalReady.await() }
        assertFalse(c.parentalLock.kids)
        assertFalse(c.parentalLock.kidsAtExit)
        assertFalse(c.holds.has(HoldReasons.Reason.KIDS))
        assertEquals(ProfileId.MAIN, c.profiles.activeId.value)
    }
}
