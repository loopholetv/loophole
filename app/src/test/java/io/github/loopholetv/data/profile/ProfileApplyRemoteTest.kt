package io.github.loopholetv.data.profile

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.loopholetv.data.db.AppDatabase
import io.github.loopholetv.data.db.highestStamp
import io.github.loopholetv.data.db.inMemoryDb
import io.github.loopholetv.sync.ProfileRecord
import io.github.loopholetv.sync.SyncClock
import io.github.loopholetv.sync.TOMBSTONE_MS
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.security.SecureRandom

@RunWith(AndroidJUnit4::class)
class ProfileApplyRemoteTest {
    private lateinit var db: AppDatabase
    private lateinit var signal: ProfilesSignal
    private lateinit var repo: ProfileRepository
    private val now = 1_700_000_000_000L
    private val ann = ProfileId.parse("0123456789abcdef")!!
    private val bob = ProfileId.parse("fedcba9876543210")!!

    private fun at(ms: Long) = ms shl 16

    @Before fun setUp() {
        db = inMemoryDb()
        signal = ProfilesSignal()
        repo = ProfileRepository(db, SyncClock({ "node-a" }, { now }, { db.highestStamp() }), { true }, signal, SecureRandom())
    }

    @After fun tearDown() = db.close()

    private fun record(
        id: ProfileId = ann,
        name: String? = "Ann",
        colour: Int = 1,
        kids: Boolean = false,
        deleted: Boolean = false,
        into: ProfileId? = null,
        stamp: Long = at(now - 1_000),
        node: String = "node-b",
    ) = ProfileRecord(id, name, colour, kids, deleted, into, stamp, node)

    private suspend fun row(id: ProfileId) = db.profileDao().get(id.value)

    @Test fun aDeletedRecordBeatsALaterRename() = runTest {
        repo.applyRemote(listOf(record(stamp = at(now - 5_000))), now)
        val result = repo.applyRemote(listOf(record(deleted = true, stamp = at(now - 4_000))), now)
        assertTrue(result.changed)
        // A rename made after the deletion, elsewhere, does not bring it back.
        repo.applyRemote(listOf(record(name = "Annie", stamp = at(now - 100))), now)
        assertTrue(row(ann)!!.deleted)
        // And a deletion older than the rename still wins when it arrives later.
        repo.applyRemote(listOf(record(id = bob, name = "Bob", stamp = at(now - 500))), now)
        repo.applyRemote(listOf(record(id = bob, name = null, deleted = true, stamp = at(now - 900))), now)
        assertTrue(row(bob)!!.deleted)
    }

    @Test fun aDeletedRowIsNeverRevivedByALiveRecord() = runTest {
        repo.applyRemote(listOf(record(deleted = true, stamp = at(now - 5_000))), now)
        val result = repo.applyRemote(listOf(record(stamp = at(now - 10))), now)
        assertFalse(result.changed)
        assertTrue(row(ann)!!.deleted)
        assertEquals(1, repo.liveNow().size)
    }

    @Test fun aRecordDeletingMainIsIgnored() = runTest {
        val result = repo.applyRemote(listOf(record(id = ProfileId.MAIN, name = null, deleted = true)), now)
        assertFalse(result.changed)
        assertFalse(row(ProfileId.MAIN)!!.deleted)
        assertEquals(0, signal.version)
    }

    @Test fun anIncomingMainRecordMayRenameButStaysLive() = runTest {
        repo.applyRemote(listOf(record(id = ProfileId.MAIN, name = "Home", colour = 4)), now)
        val main = row(ProfileId.MAIN)!!
        assertEquals("Home", main.name)
        assertEquals(4, main.colour)
        assertFalse(main.deleted)
    }

    @Test fun lastWriterWinsOnARename() = runTest {
        repo.applyRemote(listOf(record(name = "Ann", stamp = at(now - 5_000))), now)
        repo.applyRemote(listOf(record(name = "Annie", stamp = at(now - 3_000))), now)
        assertEquals("Annie", row(ann)!!.name)
        val older = repo.applyRemote(listOf(record(name = "Anna", stamp = at(now - 4_000))), now)
        assertFalse(older.changed)
        assertEquals("Annie", row(ann)!!.name)
    }

    @Test fun aConcurrentRenameAndRecolourKeepsOneWholeRecord() = runTest {
        repo.applyRemote(listOf(record(name = "Ann", colour = 1, stamp = at(now - 5_000))), now)
        // Two TVs changed different fields from the same base; whichever stamp is newer wins whole.
        val rename = record(name = "Annie", colour = 1, stamp = at(now - 2_000), node = "node-b")
        val recolour = record(name = "Ann", colour = 6, stamp = at(now - 1_000), node = "node-c")
        repo.applyRemote(listOf(recolour), now)
        repo.applyRemote(listOf(rename), now)
        val kept = row(ann)!!
        assertEquals("Ann", kept.name)
        assertEquals(6, kept.colour)
        assertEquals("node-c", kept.stampNode)
    }

    @Test fun anImplausibleOrExpiredRecordIsDropped() = runTest {
        val tooFar = record(stamp = at(now + 3 * 24 * 3_600_000L))
        val expired = record(id = bob, name = null, deleted = true, stamp = at(now - TOMBSTONE_MS - 60_000))
        val negative = record(id = ProfileId.parse("1111111111111111")!!, stamp = -1)
        val result = repo.applyRemote(listOf(tooFar, expired, negative), now)
        assertFalse(result.changed)
        assertNull(row(ann))
        assertNull(row(bob))
        assertEquals(1, db.profileDao().allOnce().size)
    }

    @Test fun aRecordWithABadNameOrColourIsDroppedAndTheRestApplies() = runTest {
        val blank = record(id = bob, name = "   ")
        val long = record(id = ProfileId.parse("2222222222222222")!!, name = "x".repeat(21))
        val wide = record(id = ProfileId.parse("3333333333333333")!!, name = "👨‍👩‍👧‍👦".repeat(6))
        val unnamed = record(id = ProfileId.parse("4444444444444444")!!, name = null)
        val colour = record(id = ProfileId.parse("5555555555555555")!!, colour = 8)
        val good = record(name = "  Ann  ")
        val result = repo.applyRemote(listOf(blank, long, wide, unnamed, colour, good), now)
        assertTrue(result.changed)
        assertEquals(setOf("main", ann.value), db.profileDao().allOnce().map { it.id }.toSet())
        assertEquals("Ann", row(ann)!!.name)
    }

    @Test fun duplicateIdsInOneMessageAreSettledTheSameInEveryOrder() = runTest {
        val old = record(name = "Old", stamp = at(now - 5_000))
        val new = record(name = "New", stamp = at(now - 1_000))
        val gone = record(name = null, deleted = true, stamp = at(now - 9_000))
        // Six orders, six ids: the outcome for each is the same however the records were listed.
        val orders = listOf(listOf(old, new, gone), listOf(old, gone, new), listOf(new, old, gone), listOf(new, gone, old), listOf(gone, old, new), listOf(gone, new, old))
        val ids = orders.indices.map { ProfileId.parse("%016x".format(it + 100))!! }
        val message = orders.flatMapIndexed { i, order -> order.map { it.copy(id = ids[i]) } }
        repo.applyRemote(message, now)
        ids.forEach { assertTrue(row(it)!!.deleted) }
        // Without the deletion the newest stamp wins in either order.
        val a = ProfileId.parse("aaaaaaaaaaaaaaaa")!!
        val b = ProfileId.parse("bbbbbbbbbbbbbbbb")!!
        repo.applyRemote(listOf(old.copy(id = a), new.copy(id = a), new.copy(id = b), old.copy(id = b)), now)
        assertEquals("New", row(a)!!.name)
        assertEquals("New", row(b)!!.name)
    }

    @Test fun profilesBeyondSixteenLiveAreIgnoredButTombstonesDoNotCount() = runTest {
        fun id(n: Int) = ProfileId.parse("%016x".format(n + 1))!!
        // The original plus 15 more fill the 16.
        val first = (1..15).map { record(id = id(it), name = "P$it") }
        assertTrue(repo.applyRemote(first, now).changed)
        assertEquals(16, repo.liveNow().size)
        assertFalse(repo.applyRemote(listOf(record(id = id(99), name = "Late")), now).changed)
        assertNull(row(id(99)))
        // A tombstone for an unknown id is kept and does not count; a deleted live one frees a place.
        assertTrue(repo.applyRemote(listOf(record(id = id(98), name = null, deleted = true)), now).changed)
        assertEquals(16, repo.liveNow().size)
        repo.applyRemote(listOf(record(id = id(1), name = null, deleted = true, stamp = at(now - 10))), now)
        assertEquals(15, repo.liveNow().size)
        assertTrue(repo.applyRemote(listOf(record(id = id(99), name = "Late")), now).changed)
    }

    @Test fun aMergeTombstoneKeepsItsWinner() = runTest {
        repo.applyRemote(listOf(record(id = ann), record(id = bob, name = "Bob")), now)
        repo.applyRemote(listOf(record(id = bob, name = null, deleted = true, into = ann, stamp = at(now - 10))), now)
        assertEquals(ann.value, row(bob)!!.mergedInto)
        // A tombstone cannot merge into itself.
        repo.applyRemote(listOf(record(id = ann, name = null, deleted = true, into = ann, stamp = at(now - 5))), now)
        assertNull(row(ann)!!.mergedInto)
    }

    @Test fun appliedStampsAreObservedByTheClock() = runTest {
        val far = at(now + 3_600_000L)
        repo.applyRemote(listOf(record(stamp = far)), now)
        // The next stamp this TV issues is above the one just taken in.
        val next = repo.create("Zed", 0, false) as CreateResult.Created
        assertTrue(row(next.id)!!.stamp > far)
    }

    @Test fun applyingARemoteRecordFiresTheSignal() = runTest {
        val before = signal.version
        repo.applyRemote(listOf(record()), now)
        assertEquals(before + 1, signal.version)
        // Nothing new, nothing fired.
        repo.applyRemote(listOf(record()), now)
        assertEquals(before + 1, signal.version)
    }

    @Test fun noLiveNonKidsProfileMakesMainEffectivelyNonKids() = runTest {
        repo.applyRemote(listOf(record(id = ProfileId.MAIN, name = null, kids = true), record(kids = true)), now)
        val rows = db.profileDao().allOnce()
        assertTrue(rows.first { it.id == "main" }.kids)
        assertFalse(effectiveKids(rows, ProfileId.MAIN, hasPin = true))
        assertTrue(effectiveKids(rows, ann, hasPin = true))
    }

    @Test fun theActiveProfileIsReportedNeverSwitched() = runTest {
        repo.applyRemote(listOf(record()), now)
        val result = repo.applyRemote(listOf(record(name = "Annie", stamp = at(now - 10))), now, activeId = ann)
        assertTrue(result.activeAffected)
        assertFalse(repo.applyRemote(listOf(record(id = bob, name = "Bob")), now, activeId = ann).activeAffected)
    }

    @Test fun recordsForSyncLeaveOutAnUntouchedOriginalAndExpiredTombstones() = runTest {
        assertTrue(repo.recordsForSync(now).isEmpty())
        repo.applyRemote(listOf(record(), record(id = bob, name = null, deleted = true, into = ann)), now)
        val sent = repo.recordsForSync(now).associateBy { it.id }
        assertEquals(setOf(ann, bob), sent.keys)
        assertEquals(ann, sent.getValue(bob).into)
        // Long after, the tombstone is no longer offered.
        assertEquals(setOf(ann), repo.recordsForSync(now + 2 * TOMBSTONE_MS).map { it.id }.toSet())
    }

    @Test fun recordsForSyncComeNewestFirstSoACutFallsOnTheOldest() = runTest {
        val ids = (1..5).map { ProfileId.parse("%016x".format(it))!! }
        val stamps = listOf(3L, 5L, 1L, 4L, 2L)
        repo.applyRemote(ids.zip(stamps).map { (id, s) -> record(id = id, name = "P$s", stamp = at(now - 10_000 + s * 100)) }, now)
        repo.applyRemote(listOf(record(id = bob, name = null, deleted = true, stamp = at(now - 10_000 + 450))), now)
        val sent = repo.recordsForSync(now)
        assertEquals(sent.map { it.stamp }.sortedDescending(), sent.map { it.stamp })
        assertEquals(bob, sent.first { it.deleted }.id)
        assertEquals("P5", sent.first().name)
    }

    @Test fun tombstonesOlderThanTheWindowArePurgedAndNewerOnesStay() = runTest {
        repo.applyRemote(listOf(record(deleted = true, name = null, stamp = at(now - TOMBSTONE_MS + 10_000))), now)
        repo.applyRemote(listOf(record(id = bob, name = "Bob", stamp = at(now + 20_000))), now)
        // Some time later the first is past the window; the live one never goes.
        val later = now + 20_000
        assertEquals(1, repo.purgeTombstones(later, null))
        assertNull(db.profileDao().get(ann.value))
        assertFalse(db.profileDao().get(bob.value)!!.deleted)
    }

    @Test fun aRecordWithAHiddenOrControlCharacterIsDroppedAndTheRestApplies() = runTest {
        val bidi = record(id = bob, name = "An\u202Ena")
        val tab = record(id = ProfileId.parse("2222222222222222")!!, name = "An\tna")
        val joiner = record(id = ProfileId.parse("3333333333333333")!!, name = "An\u200Bna")
        val emoji = record(id = ProfileId.parse("4444444444444444")!!, name = "\uD83D\uDC68\u200D\uD83D\uDC69")
        val result = repo.applyRemote(listOf(bidi, tab, joiner, emoji, record()), now)
        assertTrue(result.changed)
        assertEquals(setOf("main", ann.value, "4444444444444444"), db.profileDao().allOnce().map { it.id }.toSet())
    }

    @Test fun aBadNameOnAnExistingProfileDoesNotRenameIt() = runTest {
        repo.applyRemote(listOf(record(stamp = at(now - 5_000))), now)
        repo.applyRemote(listOf(record(name = "Zero\u200Bwidth", stamp = at(now - 1_000))), now)
        assertEquals("Ann", row(ann)!!.name)
    }

    @Test fun aBundleProfileWithAHiddenCharacterIsSkipped() = runTest {
        repo.awaitReady()
        val changed = repo.applyBundle(
            listOf(
                io.github.loopholetv.setup.SetupProfile(bob.value, "Bo\u202Eb", 2, false),
                io.github.loopholetv.setup.SetupProfile(ann.value, "Ann", 1, false),
            ),
            now,
        )
        assertTrue(changed)
        assertEquals(setOf("main", ann.value), db.profileDao().allOnce().map { it.id }.toSet())
    }
}
