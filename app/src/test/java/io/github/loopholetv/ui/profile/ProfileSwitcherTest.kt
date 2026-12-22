package io.github.loopholetv.ui.profile

import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.emptyPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.loopholetv.data.db.AppDatabase
import io.github.loopholetv.data.db.inMemoryDb
import io.github.loopholetv.data.profile.CreateResult
import io.github.loopholetv.data.profile.ProfileId
import io.github.loopholetv.data.profile.ProfileRepository
import io.github.loopholetv.data.profile.ProfileSession
import io.github.loopholetv.data.profile.ProfilesSignal
import io.github.loopholetv.data.settings.SettingsStore
import io.github.loopholetv.sync.SyncClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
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
import java.io.File
import java.security.SecureRandom

/** What a stream provider would count: the switcher closes things and never opens one. */
private class CountingProvider {
    var opens = 0
    var closes = 0
    fun close() { closes++ }
}

@RunWith(AndroidJUnit4::class)
class ProfileSwitcherTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var db: AppDatabase
    private lateinit var repo: ProfileRepository
    private lateinit var session: ProfileSession
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val calls = mutableListOf<String>()
    private val provider = CountingProvider()
    private var activeAtRelock: ProfileId? = null

    @Before fun setUp() {
        db = inMemoryDb()
        val store = SettingsStore(
            PreferenceDataStoreFactory.create(
                corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
                scope = scope,
            ) { File(tmp.root, "settings.preferences_pb") },
        )
        var tick = 1L
        repo = ProfileRepository(
            db, SyncClock({ "node-a" }, { 1_000L }, { db.profileDao().maxStamp() }), { true }, ProfilesSignal(), SecureRandom(),
            now = { tick++ },
        )
        session = ProfileSession(repo, store, { true }, scope)
        runBlocking { session.load() }
    }

    @After fun tearDown() {
        scope.cancel()
        db.close()
    }

    private fun make(name: String): ProfileId = runBlocking { (repo.create(name, 0, false) as CreateResult.Created).id }

    private fun switcher(
        endBuffer: suspend () -> Unit = { calls += "endBuffer" },
        release: suspend () -> Unit = { calls += "release" },
    ) = ProfileSwitcher(
        stopPlayback = { calls += "stop"; provider.close() },
        endBuffer = endBuffer,
        releaseMultiview = release,
        relock = { calls += "relock"; activeAtRelock = session.activeId.value },
        current = { session.activeId.value },
        setProfile = { session.switchTo(it) },
    )

    @Test fun switchStopsPlaybackBeforeTheActiveProfileChanges() {
        val anna = make("Anna")
        val outcome = runBlocking { switcher().switchTo(anna) }
        assertEquals(SwitchOutcome.Switched, outcome)
        assertEquals(listOf("stop", "endBuffer", "release", "relock"), calls)
        assertEquals(anna, session.activeId.value)
    }

    @Test fun aSwitchAlwaysRelocks() {
        val anna = make("Anna")
        val ben = make("Ben")
        val s = switcher()
        runBlocking { s.switchTo(anna); s.switchTo(ben); s.switchTo(ProfileId.MAIN) }
        assertEquals(3, calls.count { it == "relock" })
    }

    @Test fun theLockIsClosedBeforeTheNewProfileIsSet() {
        val anna = make("Anna")
        runBlocking { switcher().switchTo(anna) }
        assertEquals("the lock closed while the old profile was still the one set", ProfileId.MAIN, activeAtRelock)
        assertEquals(anna, session.activeId.value)
    }

    @Test fun aSwitchLeavesCastingAsBackDoes() {
        // Casting out follows the player's stream; the switcher has no cast call of its own, only the same stop.
        val anna = make("Anna")
        runBlocking { switcher().switchTo(anna) }
        assertEquals(1, calls.count { it == "stop" })
        assertEquals(listOf("stop", "endBuffer", "release", "relock"), calls)
    }

    @Test fun choosingTheActiveProfileDoesNothing() {
        val outcome = runBlocking { switcher().switchTo(ProfileId.MAIN) }
        assertEquals(SwitchOutcome.AlreadyActive, outcome)
        assertTrue(calls.isEmpty())
        assertEquals(0, provider.closes)
    }

    @Test fun aSwitchNeverStartsTheLastChannel() {
        val anna = make("Anna")
        runBlocking { switcher().switchTo(anna) }
        assertTrue("nothing but closing calls", calls.all { it in setOf("stop", "endBuffer", "release", "relock") })
        assertEquals(0, provider.opens)
    }

    @Test fun switchOpensNoConnection() {
        val anna = make("Anna")
        val ben = make("Ben")
        val s = switcher()
        runBlocking { s.switchTo(anna); s.switchTo(ben); s.switchTo(ben) }
        assertEquals(0, provider.opens)
        assertEquals(2, provider.closes)
    }

    @Test fun aFailingHousekeepingStepStillRelocksAndSwitches() {
        val anna = make("Anna")
        val s = switcher(endBuffer = { error("buffer") }, release = { error("grid") })
        runBlocking { s.switchTo(anna) }
        assertEquals(listOf("stop", "relock"), calls)
        assertEquals(anna, session.activeId.value)
    }

    @Test fun aCancelledSwitchIsNotSwallowed() {
        val anna = make("Anna")
        val s = switcher(endBuffer = { throw CancellationException("cancelled") })
        var thrown = false
        try {
            runBlocking { s.switchTo(anna) }
        } catch (_: CancellationException) {
            thrown = true
        }
        assertTrue(thrown)
        assertFalse("the profile stays until the switch completes", session.activeId.value == anna)
    }
}
