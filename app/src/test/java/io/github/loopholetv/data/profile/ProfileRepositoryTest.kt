package io.github.loopholetv.data.profile

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.loopholetv.data.db.AppDatabase
import io.github.loopholetv.data.db.addPlaylist
import io.github.loopholetv.data.db.highestStamp
import io.github.loopholetv.data.db.inMemoryDb
import io.github.loopholetv.data.db.rowCount
import io.github.loopholetv.sync.SyncClock
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.security.SecureRandom

@RunWith(AndroidJUnit4::class)
class ProfileRepositoryTest {
    private lateinit var db: AppDatabase
    private lateinit var signal: ProfilesSignal
    private var pin = true
    private lateinit var repo: ProfileRepository

    @Before fun setUp() {
        db = inMemoryDb()
        signal = ProfilesSignal()
        repo = ProfileRepository(
            db,
            SyncClock({ "node-a" }, { 1_000L }, { db.profileDao().maxStamp() }),
            { pin },
            signal,
            SecureRandom(),
        )
    }

    @After fun tearDown() = db.close()

    private suspend fun seeded() = repo.ensureMain()

    private suspend fun create(name: String, kids: Boolean = false): ProfileId =
        (repo.create(name, 1, kids) as CreateResult.Created).id

    @Test fun createAddsALiveProfileWithAStamp() = runTest {
        seeded()
        val id = create("Anna")
        val row = db.profileDao().get(id.value)!!
        assertEquals("Anna", row.name)
        assertEquals(1, row.colour)
        assertFalse(row.deleted)
        assertTrue(row.stamp > 0)
        assertEquals("node-a", row.stampNode)
        assertNull(row.mergedInto)
        assertEquals(listOf(null, "Anna"), repo.liveNow().map { it.name })
        assertEquals(listOf(null, "Anna"), repo.live.first().map { it.name })
    }

    @Test fun eighthIsAllowedNinthIsAtLimit() = runTest {
        seeded()
        (1..7).forEach { create("P$it") }
        assertEquals(8, repo.liveNow().size)
        assertEquals(CreateResult.AtLimit, repo.create("Ninth", 0, false))
        assertEquals(8, db.profileDao().liveCount())
    }

    @Test fun namesAreUniqueIgnoringCaseAndTombstonesDoNotCount() = runTest {
        seeded()
        val anna = create("Anna")
        assertEquals(CreateResult.NameTaken, repo.create("  aNNa ", 0, false))
        assertEquals(CreateResult.NameInvalid, repo.create("   ", 0, false))
        assertEquals(CreateResult.NameInvalid, repo.create("x".repeat(21), 0, false))
        assertEquals(DeleteResult.Deleted, repo.delete(anna, ProfileId.MAIN))
        assertTrue(repo.create("anna", 0, false) is CreateResult.Created)
        val bob = create("Bob")
        assertEquals(RenameResult.NameTaken, repo.rename(bob, "ANNA"))
        assertEquals(RenameResult.Renamed, repo.rename(bob, "BOB"))
        assertEquals(RenameResult.NameInvalid, repo.rename(bob, ""))
        assertEquals(RenameResult.Unknown, repo.rename(anna, "Zed"))
        assertEquals(RenameResult.Unknown, repo.rename(ProfileId.parse("0123456789abcdef")!!, "Zed"))
    }

    @Test fun theOriginalCanBeRenamedAndRecolouredNotDeleted() = runTest {
        seeded()
        assertEquals(RenameResult.Renamed, repo.rename(ProfileId.MAIN, "Dad"))
        assertTrue(repo.recolour(ProfileId.MAIN, 5))
        val main = db.profileDao().get("main")!!
        assertEquals("Dad", main.name)
        assertEquals(5, main.colour)
        assertEquals(DeleteResult.IsOriginal, repo.delete(ProfileId.MAIN, create("Other")))
        assertFalse(db.profileDao().get("main")!!.deleted)
        assertFalse(repo.recolour(ProfileId.MAIN, 8))
        assertFalse(repo.recolour(ProfileId.MAIN, -1))
    }

    @Test fun theLastNonKidsProfileCannotBeDeletedOrTurnedKids() = runTest {
        seeded()
        val kid = create("Kid", kids = true)
        // Main is the only non-Kids profile.
        assertEquals(KidsResult.WouldLeaveNoNonKids, repo.setKids(ProfileId.MAIN, true))
        val adult = create("Adult")
        assertEquals(DeleteResult.IsOriginal, repo.delete(ProfileId.MAIN, kid))
        // With a second non-Kids profile, either can be Kids but not both.
        assertEquals(KidsResult.Changed, repo.setKids(ProfileId.MAIN, true))
        assertEquals(KidsResult.WouldLeaveNoNonKids, repo.setKids(adult, true))
        assertEquals(DeleteResult.WouldLeaveNoNonKids, repo.delete(adult, kid))
        assertTrue(db.profileDao().get("main")!!.kids)
        assertEquals(KidsResult.Changed, repo.setKids(kid, false))
        assertEquals(DeleteResult.Deleted, repo.delete(adult, kid))
    }

    @Test fun kidsOnNeedsAPinLocallyAndOffDoesNot() = runTest {
        seeded()
        pin = false
        assertEquals(CreateResult.NeedsPin, repo.create("Kid", 0, true))
        val a = create("A")
        assertEquals(KidsResult.NeedsPin, repo.setKids(a, true))
        pin = true
        assertEquals(KidsResult.Changed, repo.setKids(a, true))
        pin = false
        assertEquals(RenameResult.Renamed, repo.rename(a, "AA"))
        assertEquals(KidsResult.Changed, repo.setKids(a, false))
        assertEquals(KidsResult.Unknown, repo.setKids(ProfileId.parse("0123456789abcdef")!!, false))
    }

    @Test fun deleteOfTheActiveProfileIsRefused() = runTest {
        seeded()
        val a = create("A")
        assertEquals(DeleteResult.IsActive, repo.delete(a, a))
        assertFalse(db.profileDao().get(a.value)!!.deleted)
        assertEquals(DeleteResult.Unknown, repo.delete(ProfileId.parse("0123456789abcdef")!!, ProfileId.MAIN))
        assertEquals(DeleteResult.Deleted, repo.delete(a, ProfileId.MAIN))
        assertTrue(db.profileDao().get(a.value)!!.deleted)
        assertEquals(DeleteResult.Unknown, repo.delete(a, ProfileId.MAIN))
    }

    @Test fun everyChangeStampsHigherThanTheLastAndFiresTheSignal() = runTest {
        var fired = 0
        backgroundScope.launch { signal.changes.collect { fired++ } }
        runCurrent()
        fun firedSince(): Int {
            runCurrent()
            return fired.also { fired = 0 }
        }
        seeded()
        assertEquals(0, firedSince())
        val stamps = mutableListOf<Long>()
        val a = create("A")
        stamps += db.profileDao().maxStamp()!!
        assertEquals(1, firedSince())
        repo.rename(a, "AB")
        stamps += db.profileDao().maxStamp()!!
        assertEquals(1, firedSince())
        repo.recolour(a, 3)
        stamps += db.profileDao().maxStamp()!!
        assertEquals(1, firedSince())
        repo.setKids(a, true)
        stamps += db.profileDao().maxStamp()!!
        assertEquals(1, firedSince())
        repo.delete(a, ProfileId.MAIN)
        stamps += db.profileDao().maxStamp()!!
        assertEquals(1, firedSince())
        assertEquals(stamps.sorted().distinct(), stamps)
        // Refusals neither stamp nor fire.
        repo.rename(a, "  ")
        repo.delete(ProfileId.MAIN, a)
        assertEquals(0, firedSince())
        assertEquals(stamps.last(), db.profileDao().maxStamp())
    }

    @Test fun ensureMainIsIdempotentAndNeverOverwritesARenamedOriginal() = runTest {
        repo.ensureMain()
        repo.ensureMain()
        assertEquals(1, db.rowCount("profiles"))
        repo.rename(ProfileId.MAIN, "Dad")
        repo.ensureMain()
        assertEquals("Dad", db.profileDao().get("main")!!.name)
        assertEquals(1, db.rowCount("profiles"))
    }

    @Test fun toStringsShowNoName() = runTest {
        seeded()
        val id = create("Secretname", kids = true)
        val entity = db.profileDao().get(id.value)!!
        assertFalse(entity.toString().contains("Secretname"))
        assertFalse(entity.toString().contains(id.value))
        assertTrue(entity.toString().contains("kids=true"))
        assertTrue(entity.toString().contains("deleted=false"))
        val profile = repo.liveNow().last()
        assertFalse(profile.toString().contains("Secretname"))
        assertFalse(profile.toString().contains(id.value))
        assertNotNull(profile)
        assertFalse(id.toString().contains(id.value))
    }

    @Test fun effectiveKidsFollowsTheActiveProfileThePinAndTheOriginalRule() = runTest {
        seeded()
        val kid = create("Kid", kids = true)
        val rows = db.profileDao().allOnce()
        assertTrue(effectiveKids(rows, kid, hasPin = true))
        assertFalse(effectiveKids(rows, kid, hasPin = false))
        assertFalse(effectiveKids(rows, ProfileId.MAIN, hasPin = true))
        assertFalse(effectiveKids(rows, ProfileId.parse("0123456789abcdef")!!, hasPin = true))
        // Only Kids profiles are live: the original is forced to non-Kids.
        val onlyKids = rows.map { if (it.id == "main") it.copy(kids = true) else it }
        assertFalse(effectiveKids(onlyKids, ProfileId.MAIN, hasPin = true))
        assertTrue(effectiveKids(onlyKids, kid, hasPin = true))
        // A deleted profile is never Kids.
        val gone = rows.map { if (it.id == kid.value) it.copy(deleted = true) else it }
        assertFalse(effectiveKids(gone, kid, hasPin = true))
    }

    @Test fun aNewProfileCannotTakeTheOriginalsShownName() = runTest {
        seeded()
        assertEquals(CreateResult.NameTaken, repo.create("main", 0, false))
        assertEquals(CreateResult.NameTaken, repo.create(" MAIN ", 0, false))
        val other = create("Other")
        assertEquals(RenameResult.NameTaken, repo.rename(other, "Main"))
        // Once the original has a name of its own, the label is free and its name is taken.
        repo.rename(ProfileId.MAIN, "Dad")
        assertEquals(RenameResult.Renamed, repo.rename(other, "Main"))
        assertEquals(CreateResult.NameTaken, repo.create("dad", 0, false))
        // A different shown label is honoured too.
        val labelled = ProfileRepository(
            db, SyncClock({ "n" }, { 1_000L }, { db.profileDao().maxStamp() }), { pin }, signal, SecureRandom(),
            originalLabel = { "Hauptprofil" },
        )
        repo.rename(ProfileId.MAIN, "Dad")
        db.profileDao().upsert(db.profileDao().get("main")!!.copy(name = null))
        assertEquals(CreateResult.NameTaken, labelled.create("hauptprofil", 0, false))
    }

    @Test fun createdAtIsWallClockMillisecondsAndListsTieBreakOnId() = runTest {
        val timed = ProfileRepository(
            db, SyncClock({ "n" }, { 1_000L }, { db.profileDao().maxStamp() }), { pin }, signal, SecureRandom(),
            now = { 1_234_567L },
        )
        timed.ensureMain()
        val a = (timed.create("A", 0, false) as CreateResult.Created).id
        val b = (timed.create("B", 0, false) as CreateResult.Created).id
        assertEquals(1_234_567L, db.profileDao().get(a.value)!!.createdAt)
        val ids = db.profileDao().allOnce().map { it.id }
        assertEquals(listOf("main") + listOf(a.value, b.value).sorted(), ids)
    }

    @Test fun profileAndMarkStampsStayAboveEachOtherOnTheSharedClock() = runTest {
        val shared = SyncClock({ "n" }, { 1_000L }, { db.highestStamp() })
        val profiles = ProfileRepository(db, shared, { pin }, signal, SecureRandom())
        profiles.ensureMain()
        val markStamp = 9_000_000_000L
        db.syncMarkDao().put(
            io.github.loopholetv.data.db.SyncMarkEntity(io.github.loopholetv.sync.SyncKind.MY_FILM, "main", "t", "k", true, markStamp, "n"),
        )
        val id = (profiles.create("A", 0, false) as CreateResult.Created).id
        val profileStamp = db.profileDao().get(id.value)!!.stamp
        assertTrue(profileStamp > markStamp)
        // A mark stamped next is above the profile's.
        assertTrue(shared.next().value > profileStamp)
    }

    private suspend fun fillAllSixTables(profile: ProfileId, playlist: Long) {
        val id = profile.value
        val at = java.time.Instant.ofEpochMilli(5)
        db.favouriteDao().add(id, io.github.loopholetv.data.db.ChannelRef(playlist, "c"), at)
        db.historyDao().record(id, io.github.loopholetv.data.db.ChannelRef(playlist, "c"), at, 30)
        db.vodProgressDao().upsert(
            io.github.loopholetv.data.db.VodProgressEntity(id, io.github.loopholetv.data.vod.VodKind.MOVIE, playlist, "f", 1, 2, false, at),
        )
        db.vodLibraryDao().add(io.github.loopholetv.data.db.MyListEntity(id, io.github.loopholetv.data.vod.TitleKind.FILM, playlist, "f", at))
        db.vodLibraryDao().dismiss(
            io.github.loopholetv.data.db.ContinueDismissalEntity(id, io.github.loopholetv.data.vod.TitleKind.FILM, playlist, "f", at),
        )
        db.syncMarkDao().put(
            io.github.loopholetv.data.db.SyncMarkEntity(io.github.loopholetv.sync.SyncKind.FAVOURITE, id, "t", "k$id", true, 5, "n"),
        )
    }

    private fun countsOf(profile: ProfileId): List<Int> = listOf(
        "favourites", "history", "vod_progress", "vod_my_list", "vod_continue_dismissed", "sync_marks",
    ).map { table ->
        db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM $table WHERE profileId = '${profile.value}'")
            .use { it.moveToFirst(); it.getInt(0) }
    }

    @Test fun deleteRemovesTheRowsOfAllSixTables() = runTest {
        seeded()
        val playlist = db.addPlaylist()
        val id = create("Anna")
        fillAllSixTables(id, playlist)
        // A later mark of another profile, so the deleted profile's marks are not the newest row.
        db.syncMarkDao().put(
            io.github.loopholetv.data.db.SyncMarkEntity(io.github.loopholetv.sync.SyncKind.FAVOURITE, "main", "t", "z", true, 6, "n"),
        )
        assertEquals(listOf(1, 1, 1, 1, 1, 1), countsOf(id))
        assertEquals(DeleteResult.Deleted, repo.delete(id, ProfileId.MAIN))
        assertEquals(listOf(0, 0, 0, 0, 0, 0), countsOf(id))
        assertTrue(db.profileDao().get(id.value)!!.deleted)
    }

    @Test fun deleteLeavesOtherProfilesAlone() = runTest {
        seeded()
        val playlist = db.addPlaylist()
        val gone = create("Anna")
        val other = create("Bea")
        fillAllSixTables(gone, playlist)
        fillAllSixTables(other, playlist)
        fillAllSixTables(ProfileId.MAIN, playlist)
        assertEquals(DeleteResult.Deleted, repo.delete(gone, ProfileId.MAIN))
        assertEquals(listOf(1, 1, 1, 1, 1, 1), countsOf(other))
        assertEquals(listOf(1, 1, 1, 1, 1, 1), countsOf(ProfileId.MAIN))
    }

    @Test fun theActiveProfileIsNeverDeletedAndKeepsItsRows() = runTest {
        seeded()
        val playlist = db.addPlaylist()
        val id = create("Anna")
        fillAllSixTables(id, playlist)
        assertEquals(DeleteResult.IsActive, repo.delete(id, id))
        assertEquals(listOf(1, 1, 1, 1, 1, 1), countsOf(id))
    }

    @Test fun purgeForgetsOldTombstonesButNotTheOneInUse() = runTest {
        seeded()
        val old = ProfileId.parse("0123456789abcdef")!!
        val kept = ProfileId.parse("fedcba9876543210")!!
        val young = ProfileId.parse("1111111111111111")!!
        val now = 1_700_000_000_000L
        fun tomb(id: ProfileId, ms: Long) = io.github.loopholetv.data.db.ProfileEntity(id.value, null, 0, false, true, ms shl 16, "n", 0, null)
        db.profileDao().upsert(tomb(old, now - 100L * 24 * 3600 * 1000))
        db.profileDao().upsert(tomb(kept, now - 100L * 24 * 3600 * 1000))
        db.profileDao().upsert(tomb(young, now - 1_000))
        assertEquals(1, repo.purgeTombstones(now, kept))
        assertEquals(setOf("main", kept.value, young.value), repo.rowsNow().map { it.id }.toSet())
    }
}
