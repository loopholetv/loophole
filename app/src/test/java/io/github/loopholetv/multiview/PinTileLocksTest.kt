package io.github.loopholetv.multiview

import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.emptyPreferences
import io.github.loopholetv.data.db.AppDatabase
import io.github.loopholetv.data.db.ChannelPrefsEntity
import io.github.loopholetv.data.db.GroupPrefsEntity
import io.github.loopholetv.data.db.addPlaylist
import io.github.loopholetv.data.db.channel
import io.github.loopholetv.data.db.inMemoryDb
import io.github.loopholetv.data.db.insertChannels
import io.github.loopholetv.data.parental.ParentalLock
import io.github.loopholetv.data.repo.ChannelEdits
import io.github.loopholetv.data.repo.ChannelOverlay
import io.github.loopholetv.data.settings.SettingsStore
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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

/** The grid's lock lookups over the real lock tables and the app's PIN state. */
@RunWith(RobolectricTestRunner::class)
class PinTileLocksTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var db: AppDatabase
    private lateinit var pin: ParentalLock
    private lateinit var locks: PinTileLocks
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var p = 0L

    @Before fun setUp() = runBlocking {
        db = inMemoryDb()
        val overlay = ChannelOverlay(db)
        val store = SettingsStore(
            PreferenceDataStoreFactory.create(
                corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
                scope = scope,
            ) { File(tmp.root, "settings.preferences_pb") },
        )
        pin = ParentalLock(store, ChannelEdits(db, overlay), overlay, scope) { System.currentTimeMillis() }
        locks = PinTileLocks(pin, db.lockDao())
        p = db.addPlaylist()
        val byKey = db.insertChannels(
            channel(p, "open", 1, name = "Open one", groupTitle = "News"),
            channel(p, "secret", 2, name = "Secret one", groupTitle = "News"),
            channel(p, "kid", 3, name = "Kid one", groupTitle = "Kids"),
        )
        db.channelPrefsDao().upsert(ChannelPrefsEntity(p, "secret", locked = true))
        db.groupPrefsDao().upsert(GroupPrefsEntity(p, "Kids", locked = true))
        for (key in byKey.keys) overlay.applyChannel(p, key)
    }

    @After fun tearDown() {
        scope.cancel()
        db.close()
    }

    @Test fun aLockedChannelAndAChannelInALockedGroupAreLockedWhileThePinIsNotEntered() = runBlocking {
        assertTrue(locks.channelLocked(p, "secret"))
        assertTrue(locks.channelLocked(p, "kid"))
        assertFalse(locks.channelLocked(p, "open"))
        assertTrue(locks.pinLocked.first())
    }

    @Test fun nothingIsLockedOnceThePinIsEntered() = runBlocking {
        pin.setPin("1234")
        assertFalse(locks.pinLocked.first())
        assertFalse(locks.channelLocked(p, "secret"))
        assertFalse(locks.channelLocked(p, "kid"))
        assertFalse(locks.recordingLocked(RecordingLock(p, "secret", "Secret one")))
        pin.relock()
        assertTrue(locks.pinLocked.first())
        assertTrue(locks.channelLocked(p, "secret"))
    }

    @Test fun aRecordingFollowsItsChannelByKey() = runBlocking {
        assertTrue(locks.recordingLocked(RecordingLock(p, "secret", "Whatever")))
        assertFalse(locks.recordingLocked(RecordingLock(p, "open", "Secret one")))
    }

    @Test fun aRecordingWithNoKeyFallsBackToTheChannelName() = runBlocking {
        assertTrue(locks.recordingLocked(RecordingLock(null, null, "Secret one")))
        assertFalse(locks.recordingLocked(RecordingLock(null, null, "Open one")))
        assertFalse(locks.recordingLocked(RecordingLock(p, null, "Open one")))
    }

    @Test fun aDaoThatThrowsCountsAsLocked() = runBlocking {
        // Reads of the tables now fail, as a broken database would.
        db.openHelper.writableDatabase.execSQL("DROP TABLE channels")
        assertTrue(locks.channelLocked(p, "open"))
        assertTrue(locks.recordingLocked(RecordingLock(p, "open", "Open one")))
        assertTrue(locks.recordingLocked(RecordingLock(null, null, "Open one")))
        assertEquals(true, locks.pinLocked.first())
    }
}
