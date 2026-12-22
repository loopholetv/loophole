package io.github.loopholetv.data.profile

import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.emptyPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.loopholetv.data.db.AppDatabase
import io.github.loopholetv.data.db.inMemoryDb
import io.github.loopholetv.data.settings.SettingsStore
import io.github.loopholetv.sync.SyncClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File
import java.security.SecureRandom

@RunWith(AndroidJUnit4::class)
class ProfileSessionTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var db: AppDatabase
    private lateinit var store: SettingsStore
    private lateinit var repo: ProfileRepository
    private lateinit var session: ProfileSession
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var pin = true
    private var pinGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    private val pinLookupStarted = kotlinx.coroutines.CompletableDeferred<Unit>()

    @Before fun setUp() {
        db = inMemoryDb()
        store = SettingsStore(
            PreferenceDataStoreFactory.create(
                corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
                scope = scope,
            ) { File(tmp.root, "settings.preferences_pb") },
        )
        repo = ProfileRepository(
            db,
            SyncClock({ "node-a" }, { 1_000L }, { db.profileDao().maxStamp() }),
            { pin },
            ProfilesSignal(),
            SecureRandom(),
        )
        session = ProfileSession(repo, store, { pinLookup() }, scope)
    }

    /** The first lookup made while a gate is set waits for it; later ones answer at once. */
    private suspend fun pinLookup(): Boolean {
        val gate = pinGate
        if (gate != null) {
            pinGate = null
            pinLookupStarted.complete(Unit)
            gate.await()
        }
        return pin
    }

    @After fun tearDown() {
        scope.cancel()
        db.close()
    }

    private suspend fun makeProfile(name: String, kids: Boolean = false): ProfileId =
        (repo.create(name, 0, kids) as CreateResult.Created).id

    @Test fun loadFallsBackToMainForUnknownDeletedOrMalformedIds() = runBlocking {
        repo.ensureMain()
        val gone = makeProfile("Gone")
        repo.delete(gone, ProfileId.MAIN)
        listOf("0123456789abcdef", gone.value, "not an id", "", "Main").forEach { stored ->
            store.update { it.copy(activeProfile = stored) }
            session.load()
            assertEquals(stored, ProfileId.MAIN, session.activeId.value)
        }
        val live = makeProfile("Live")
        store.update { it.copy(activeProfile = live.value) }
        session.load()
        assertEquals(live, session.activeId.value)
    }

    @Test fun switchPersistsTheActiveIdAndSetsKidsAtExitForAKidsProfile() = runBlocking {
        session.load()
        val adult = makeProfile("Adult")
        val kid = makeProfile("Kid", kids = true)
        session.switchTo(adult)
        assertEquals(adult, session.activeId.value)
        assertEquals(adult.value, store.current().activeProfile)
        assertFalse(session.isKids.value)
        assertFalse(session.kidsAtExit.value)
        session.switchTo(kid)
        assertEquals(kid.value, store.current().activeProfile)
        assertTrue(session.isKids.value)
        assertTrue(session.kidsAtExit.value)
        assertTrue(store.current().kidsAtExit)
        // Back to a normal profile does not clear it: only a successful leave does.
        session.switchTo(adult)
        assertFalse(session.isKids.value)
        assertTrue(session.kidsAtExit.value)
    }

    @Test fun effectiveKidsIsFalseWithoutAPin() = runBlocking {
        session.load()
        val kid = makeProfile("Kid", kids = true)
        pin = false
        session.switchTo(kid)
        assertFalse(session.isKids.value)
        assertFalse(session.kidsAtExit.value)
        pin = true
        session.refresh()
        assertTrue(session.isKids.value)
    }

    @Test fun noLiveNonKidsProfileMakesTheOriginalEffectivelyNonKids() = runBlocking {
        session.load()
        // A flag the sync could bring in: main is Kids and no other non-Kids profile is live.
        db.profileDao().upsert(db.profileDao().get("main")!!.copy(kids = true, stamp = 5))
        session.refresh()
        assertFalse(session.isKids.value)
        val other = makeProfile("Other")
        session.refresh()
        assertTrue(session.isKids.value)
        assertTrue(session.profiles.value.any { it.id == other })
    }

    @Test fun clearKidsAtExitPersists() = runBlocking {
        session.load()
        val kid = makeProfile("Kid", kids = true)
        session.switchTo(kid)
        assertTrue(store.current().kidsAtExit)
        session.clearKidsAtExit()
        assertFalse(session.kidsAtExit.value)
        assertFalse(store.current().kidsAtExit)
        // A fresh session reads the stored flags back.
        val second = ProfileSession(repo, store, { pin }, scope)
        second.load()
        assertEquals(kid, second.activeId.value)
        assertTrue(second.isKids.value)
        // A start into a Kids profile is leaving it only with the PIN, so the exit flag is raised again.
        assertTrue(second.kidsAtExit.value)
    }

    @Test fun kidsStateIsRightBeforeLoadCompletes() = runBlocking {
        repo.ensureMain()
        val kid = makeProfile("Kid", kids = true)
        store.update { it.copy(activeProfile = kid.value, kidsAtExit = true) }
        val seen = mutableListOf<Triple<ProfileId, Boolean, Boolean>>()
        val collector = scope.launch(Dispatchers.Unconfined) {
            kotlinx.coroutines.flow.combine(session.activeId, session.isKids, session.kidsAtExit) { a, k, e -> Triple(a, k, e) }
                .collect { synchronized(seen) { seen += it } }
        }
        session.load()
        // Right when load returns, the state is already the final one ...
        assertEquals(kid, session.activeId.value)
        assertTrue(session.isKids.value)
        assertTrue(session.kidsAtExit.value)
        withTimeout(5_000) { session.profiles.first { it.size == 2 } }
        collector.cancel()
        // ... and no collector ever saw the Kids profile active while Kids was off.
        synchronized(seen) {
            assertTrue(seen.none { (id, kids, _) -> id == kid && !kids })
            assertEquals(Triple(kid, true, true), seen.last())
        }
    }

    @Test fun switchingOutOfKidsNeverShowsTheKidsProfileActiveWithKidsOff() = runBlocking {
        session.load()
        val kid = makeProfile("Kid", kids = true)
        val adult = makeProfile("Adult")
        session.switchTo(kid)
        val seen = mutableListOf<Pair<ProfileId, Boolean>>()
        val collector = scope.launch(Dispatchers.Unconfined) {
            kotlinx.coroutines.flow.combine(session.activeId, session.isKids) { a, k -> a to k }
                .collect { synchronized(seen) { seen += it } }
        }
        session.switchTo(adult)
        session.switchTo(kid)
        session.switchTo(ProfileId.MAIN)
        collector.cancel()
        synchronized(seen) {
            assertTrue(seen.none { (id, kids) -> id == kid && !kids })
            assertEquals(ProfileId.MAIN to false, seen.last())
        }
    }

    @Test fun aRecomputeRacingASwitchIntoKidsNeverLeavesKidsOff() = runBlocking {
        session.load()
        val kid = makeProfile("Kid", kids = true)
        // A recompute that has read the original as active is held in its PIN lookup.
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        pinGate = release
        val refreshing = scope.launch { session.refresh() }
        withTimeout(5_000) { pinLookupStarted.await() }
        val switching = scope.launch { session.switchTo(kid) }
        release.complete(Unit)
        refreshing.join()
        switching.join()
        assertEquals(kid, session.activeId.value)
        assertTrue(session.isKids.value)
        assertEquals(kid.value, store.current().activeProfile)
    }
}
