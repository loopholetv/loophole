package io.github.loopholetv.data.parental

import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.emptyPreferences
import io.github.loopholetv.data.db.AppDatabase
import io.github.loopholetv.data.db.inMemoryDb
import io.github.loopholetv.data.profile.CreateResult
import io.github.loopholetv.data.profile.KidsBinding
import io.github.loopholetv.data.profile.ProfileId
import io.github.loopholetv.data.profile.ProfileRepository
import io.github.loopholetv.data.profile.ProfileSession
import io.github.loopholetv.data.profile.ProfilesSignal
import io.github.loopholetv.data.repo.ChannelEdits
import io.github.loopholetv.data.repo.ChannelOverlay
import io.github.loopholetv.data.settings.SettingsStore
import io.github.loopholetv.setup.HoldReasons
import io.github.loopholetv.sync.SyncClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import java.io.File
import java.security.SecureRandom

/** The lock, the profiles, the session and the Kids binding wired as the app does, over an in-memory database. */
class KidsKit(dir: File, val now: () -> Long = { System.currentTimeMillis() }) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + kotlinx.coroutines.CoroutineExceptionHandler { _, _ -> })
    val db: AppDatabase = inMemoryDb()
    val store = SettingsStore(
        PreferenceDataStoreFactory.create(
            corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
            scope = scope,
        ) { File(dir, "settings.preferences_pb") },
    )
    private val overlay = ChannelOverlay(db)
    val lock = ParentalLock(store, ChannelEdits(db, overlay), overlay, scope) { now() }
    private var tick = 1L
    val repo = ProfileRepository(
        db, SyncClock({ "node-a" }, { 1_000L }, { db.profileDao().maxStamp() }), lock::hasPin, ProfilesSignal(), SecureRandom(),
        now = { tick++ },
    )
    val holds = HoldReasons()
    var session = ProfileSession(repo, store, lock::hasPin, scope)
        private set
    var binding = KidsBinding(session, lock, holds, scope)
        private set

    /** A PIN of 1234, locked again, as after a restart. */
    fun withLockedPin() = runBlocking {
        lock.setPin(PIN)
        lock.relock()
    }

    fun make(name: String, kids: Boolean = false): ProfileId =
        runBlocking { (repo.create(name, 0, kids) as CreateResult.Created).id }

    /** What a new process does: a new session and binding over the same stored state and the same lock. */
    fun restart() {
        session = ProfileSession(repo, store, lock::hasPin, scope)
        binding = KidsBinding(session, lock, holds, scope)
        runBlocking {
            lock.startLocked()
            session.load()
            binding.start()
        }
    }

    fun close() {
        scope.cancel()
        db.close()
    }

    /** A second lock over the same stored state, as a new process has: it has not been told about Kids yet. */
    class Restored(private val kit: KidsKit) {
        val holds = HoldReasons()
        val lock = ParentalLock(kit.store, ChannelEdits(kit.db, ChannelOverlay(kit.db)), ChannelOverlay(kit.db), kit.scope) { kit.now() }
        private val session = ProfileSession(kit.repo, kit.store, lock::hasPin, kit.scope)

        fun start() = runBlocking {
            lock.startLocked()
            session.load()
            KidsBinding(session, lock, holds, kit.scope).start()
        }
    }

    companion object {
        const val PIN = "1234"
        const val WRONG = "0000"
    }
}
