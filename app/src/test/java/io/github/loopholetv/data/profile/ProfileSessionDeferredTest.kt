package io.github.loopholetv.data.profile

import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.emptyPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.loopholetv.data.db.AppDatabase
import io.github.loopholetv.data.db.ChannelRef
import io.github.loopholetv.data.db.addPlaylist
import io.github.loopholetv.data.db.highestStamp
import io.github.loopholetv.data.db.inMemoryDb
import io.github.loopholetv.data.settings.SettingsStore
import io.github.loopholetv.sync.ProfileRecord
import io.github.loopholetv.sync.SyncClock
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
import java.io.File
import java.security.SecureRandom
import java.time.Instant

/** What the session does with changes that arrive from other TVs while a profile is in use. */
@RunWith(AndroidJUnit4::class)
class ProfileSessionDeferredTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var db: AppDatabase
    private lateinit var store: SettingsStore
    private lateinit var repo: ProfileRepository
    private lateinit var merger: ProfileMerger
    private lateinit var session: ProfileSession
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val now = 1_700_000_000_000L
    private var pin = true
    private var playlist = 0L
    private val winner = ProfileId.parse("0123456789abcdef")!!
    private val loser = ProfileId.parse("fedcba9876543210")!!
    private val kid = ProfileId.parse("1111111111111111")!!

    @Before fun setUp() {
        db = inMemoryDb()
        store = SettingsStore(
            PreferenceDataStoreFactory.create(
                corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
                scope = scope,
            ) { File(tmp.root, "settings.preferences_pb") },
        )
        repo = ProfileRepository(
            db, SyncClock({ "node-a" }, { now }, { db.highestStamp() }), { pin }, ProfilesSignal(), SecureRandom(),
            now = { now },
        )
        merger = ProfileMerger(db, repo, { now })
        session = newSession()
    }

    private fun newSession() = ProfileSession(repo, store, { pin }, scope, applyDeferred = { merger.run(it) })

    @After fun tearDown() {
        scope.cancel()
        db.close()
    }

    private fun at(ms: Long) = ms shl 16

    private fun record(
        id: ProfileId,
        name: String? = "Name",
        kids: Boolean = false,
        deleted: Boolean = false,
        stampMs: Long = now + 5_000,
    ) = ProfileRecord(id, name, 1, kids, deleted, null, at(stampMs), "node-b")

    /** What the sync does with records from another TV: stores them with the profile in use, then merges. */
    private suspend fun arrive(vararg records: ProfileRecord): ApplyProfiles {
        val active = session.activeId.value
        val result = repo.applyRemote(records.toList(), now, active)
        if (result.changed) merger.run(active)
        session.refresh()
        return result
    }

    private suspend fun playlist() = db.addPlaylist().also { playlist = it }

    private suspend fun favourite(profile: ProfileId, key: String) {
        db.favouriteDao().add(profile.value, ChannelRef(playlist, key), Instant.ofEpochMilli(1))
    }

    private suspend fun favouriteKeys(profile: ProfileId) = db.favouriteDao().refs(profile.value).first().map { it.key }

    private suspend fun create(name: String, kids: Boolean = false) = (repo.create(name, 0, kids) as CreateResult.Created).id

    @Test fun aRemoteKidsOnAppliesAtOnce() = runBlocking {
        session.load()
        val adult = create("Adult")
        session.switchTo(adult)
        assertFalse(session.isKids.value)
        val result = arrive(record(adult, name = "Adult", kids = true))
        assertTrue(result.activeAffected)
        assertTrue(session.isKids.value)
        assertEquals(adult, session.activeId.value)
    }

    @Test fun aRemoteKidsOffForTheActiveProfileWaitsForTheNextStart() = runBlocking {
        session.load()
        val child = create("Child", kids = true)
        session.switchTo(child)
        assertTrue(session.isKids.value)
        val result = arrive(record(child, name = "Child", kids = false))
        assertTrue(result.activeAffected)
        // The row was updated; the TV stays in Kids and in the same profile.
        assertFalse(db.profileDao().get(child.value)!!.kids)
        assertTrue(session.isKids.value)
        assertEquals(child, session.activeId.value)
        assertTrue(session.kidsAtExit.value)
        // A start reads the stored profile: now it is not Kids.
        val second = newSession()
        second.load()
        assertEquals(child, second.activeId.value)
        assertFalse(second.isKids.value)
    }

    @Test fun aRemoteKidsOffWaitsForTheNextSwitchToo() = runBlocking {
        session.load()
        val child = create("Child", kids = true)
        session.switchTo(child)
        arrive(record(child, name = "Child", kids = false))
        assertTrue(session.isKids.value)
        session.switchTo(ProfileId.MAIN)
        session.switchTo(child)
        assertFalse(session.isKids.value)
        assertEquals(child, session.activeId.value)
    }

    @Test fun aRemoteDeleteOfTheActiveProfileWaitsUntilItIsLeft() = runBlocking {
        session.load()
        val child = create("Child", kids = true)
        playlist()
        session.switchTo(child)
        favourite(child, "c")
        val result = arrive(record(child, name = null, kids = true, deleted = true))
        assertTrue(result.activeAffected)
        assertTrue(db.profileDao().get(child.value)!!.deleted)
        // Still that profile, still Kids, and what it holds is still there.
        assertEquals(child, session.activeId.value)
        assertTrue(session.isKids.value)
        assertEquals(listOf("c"), favouriteKeys(child))
        // Leaving it removes what it held.
        session.switchTo(ProfileId.MAIN)
        assertEquals(emptyList<String>(), favouriteKeys(child))
        assertFalse(session.isKids.value)
    }

    @Test fun deletingTheProfileAnotherTvIsWatchingWaitsUntilItLeaves() = runBlocking {
        session.load()
        val adult = create("Adult")
        playlist()
        session.switchTo(adult)
        arrive(record(adult, name = null, deleted = true))
        assertEquals(adult, session.activeId.value)
        assertFalse(session.profiles.value.any { it.id == adult })
        // It still takes writes while it is in use; they go when it is left.
        favourite(adult, "later")
        assertEquals(listOf("later"), favouriteKeys(adult))
        session.switchTo(ProfileId.MAIN)
        assertEquals(emptyList<String>(), favouriteKeys(adult))
    }

    /** Two Kids profiles of one name on this TV, the one with the larger id in use, then the merge arrives. */
    private suspend fun theLoserIsInUseWhenTheMergeArrives(): Unit {
        session.load()
        playlist()
        repo.applyRemote(listOf(record(loser, name = "Twin", kids = true, stampMs = now - 10_000)), now)
        session.refresh()
        session.switchTo(loser)
        favourite(loser, "c")
        arrive(record(winner, name = "Twin", kids = true, stampMs = now - 5_000))
    }

    @Test fun aRemoteMergeOfTheActiveProfileWaitsUntilItIsLeft() = runBlocking {
        theLoserIsInUseWhenTheMergeArrives()
        assertTrue(db.profileDao().get(loser.value)!!.deleted)
        assertEquals(winner.value, db.profileDao().get(loser.value)!!.mergedInto)
        assertEquals(loser, session.activeId.value)
        assertTrue(session.isKids.value)
        assertEquals(listOf("c"), favouriteKeys(loser))
        assertEquals(emptyList<String>(), favouriteKeys(winner))
    }

    @Test fun mergeNeverChangesTheActiveProfileOrTurnsKidsOffLive() = runBlocking {
        theLoserIsInUseWhenTheMergeArrives()
        repeat(3) { session.refresh() }
        assertEquals(loser, session.activeId.value)
        assertTrue(session.isKids.value)
        assertTrue(session.kidsAtExit.value)
        assertTrue(db.profileDao().get(winner.value)!!.kids)
    }

    @Test fun theActiveLosersRowsAreMovedAtTheNextSwitch() = runBlocking {
        theLoserIsInUseWhenTheMergeArrives()
        session.switchTo(ProfileId.MAIN)
        assertEquals(listOf("c"), favouriteKeys(winner))
        assertEquals(emptyList<String>(), favouriteKeys(loser))
    }

    @Test fun theWinnerBecomesActiveAfterARestart() = runBlocking {
        theLoserIsInUseWhenTheMergeArrives()
        val second = newSession()
        second.load()
        assertEquals(winner, second.activeId.value)
        assertTrue(second.isKids.value)
        assertEquals(winner.value, store.current().activeProfile)
        // The start also finished the move.
        assertEquals(listOf("c"), favouriteKeys(winner))
        assertEquals(emptyList<String>(), favouriteKeys(loser))
    }

    @Test fun aDeletedActiveProfileFallsBackToTheOriginalAfterARestart() = runBlocking {
        session.load()
        val adult = create("Adult")
        session.switchTo(adult)
        arrive(record(adult, name = null, deleted = true))
        val second = newSession()
        second.load()
        assertEquals(ProfileId.MAIN, second.activeId.value)
    }

    @Test fun kidsAtExitSurvivesARemoteDeleteOrUnKids() = runBlocking {
        session.load()
        val child = create("Child", kids = true)
        session.switchTo(child)
        assertTrue(session.kidsAtExit.value)
        arrive(record(child, name = "Child", kids = false, stampMs = now + 5_000))
        assertTrue(session.kidsAtExit.value)
        arrive(record(child, name = null, deleted = true, stampMs = now + 6_000))
        assertTrue(session.kidsAtExit.value)
        assertTrue(store.current().kidsAtExit)
        val second = newSession()
        second.load()
        assertTrue(second.kidsAtExit.value)
        // Not in Kids any more, but leaving Kids was never done with the PIN.
        assertFalse(second.isKids.value)
        assertEquals(ProfileId.MAIN, second.activeId.value)
    }

    @Test fun heldKidsStillGoesOffWhenThePinIsGone() = runBlocking {
        session.load()
        val child = create("Child", kids = true)
        session.switchTo(child)
        arrive(record(child, name = "Child", kids = false))
        assertTrue(session.isKids.value)
        pin = false
        session.refresh()
        assertFalse(session.isKids.value)
    }

    @Test fun anUnrelatedRecordLeavesTheActiveProfileAlone() = runBlocking {
        session.load()
        val child = create("Child", kids = true)
        session.switchTo(child)
        val result = arrive(record(kid, name = "Other"))
        assertTrue(result.changed)
        assertFalse(result.activeAffected)
        assertTrue(session.isKids.value)
        assertEquals(child, session.activeId.value)
    }

    @Test fun kidsBecomingEffectiveMidSessionSetsKidsAtExit() = runBlocking {
        session.load()
        val adult = create("Adult")
        session.switchTo(adult)
        assertFalse(session.kidsAtExit.value)
        arrive(record(adult, name = "Adult", kids = true))
        assertTrue(session.isKids.value)
        assertTrue(session.kidsAtExit.value)
        assertTrue(store.current().kidsAtExit)
        // A refresh never clears it, and neither does Kids going off by a record.
        arrive(record(adult, name = "Adult", kids = false, stampMs = now + 6_000))
        assertTrue(session.kidsAtExit.value)
        assertTrue(store.current().kidsAtExit)
    }

    @Test fun aPinSetWhileTheActiveProfileIsFlaggedKidsSetsKidsAtExit() = runBlocking {
        session.load()
        val child = create("Child", kids = true)
        pin = false
        session.switchTo(child)
        assertFalse(session.isKids.value)
        assertFalse(session.kidsAtExit.value)
        pin = true
        session.refresh()
        assertTrue(session.isKids.value)
        assertTrue(store.current().kidsAtExit)
    }
}
