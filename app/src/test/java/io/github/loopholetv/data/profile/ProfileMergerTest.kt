package io.github.loopholetv.data.profile

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.loopholetv.data.db.AppDatabase
import io.github.loopholetv.data.db.ChannelRef
import io.github.loopholetv.data.db.ContinueDismissalEntity
import io.github.loopholetv.data.db.MyListEntity
import io.github.loopholetv.data.db.SyncMarkEntity
import io.github.loopholetv.data.db.VodProgressEntity
import io.github.loopholetv.data.db.addPlaylist
import io.github.loopholetv.data.db.highestStamp
import io.github.loopholetv.data.db.inMemoryDb
import io.github.loopholetv.data.vod.TitleKind
import io.github.loopholetv.data.vod.VodKind
import io.github.loopholetv.sync.MarkKey
import io.github.loopholetv.sync.ProfileRecord
import io.github.loopholetv.sync.ProfileTarget
import io.github.loopholetv.sync.SyncClock
import io.github.loopholetv.sync.SyncKind
import kotlinx.coroutines.flow.first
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
import java.time.Instant

@RunWith(AndroidJUnit4::class)
class ProfileMergerTest {
    private lateinit var db: AppDatabase
    private lateinit var repo: ProfileRepository
    private lateinit var merger: ProfileMerger
    private val now = 1_700_000_000_000L
    private val ann = ProfileId.parse("0123456789abcdef")!!
    private val ann2 = ProfileId.parse("fedcba9876543210")!!
    private val ann3 = ProfileId.parse("aaaaaaaaaaaaaaaa")!!
    private var playlist = 0L

    @Before fun setUp() {
        db = inMemoryDb()
        repo = ProfileRepository(
            db, SyncClock({ "node-a" }, { now }, { db.highestStamp() }), { true }, ProfilesSignal(), SecureRandom(),
            now = { now },
        )
        merger = ProfileMerger(db, repo, { now })
    }

    @After fun tearDown() = db.close()

    private fun at(ms: Long) = ms shl 16

    private fun record(id: ProfileId, name: String = "Ann", kids: Boolean = false, stampMs: Long = now - 1_000) =
        ProfileRecord(id, name, 1, kids, false, null, at(stampMs), "node-b")

    private suspend fun remote(vararg records: ProfileRecord) {
        repo.ensureMain()
        repo.applyRemote(records.toList(), now)
    }

    private suspend fun playlist() = db.addPlaylist().also { playlist = it }

    private fun instant(ms: Long) = Instant.ofEpochMilli(ms)

    private suspend fun favourite(profile: ProfileId, key: String, at: Long = 1) {
        db.favouriteDao().add(profile.value, ChannelRef(playlist, key), instant(at))
    }

    private suspend fun favouriteKeys(profile: ProfileId): List<String> =
        db.favouriteDao().refs(profile.value).first().map { it.key }

    private suspend fun progress(profile: ProfileId, key: String, position: Long, watchedAt: Long) {
        db.vodProgressDao().upsert(VodProgressEntity(profile.value, VodKind.MOVIE, playlist, key, position, 100, false, instant(watchedAt)))
    }

    private suspend fun progressOf(profile: ProfileId, key: String) = db.vodProgressDao().get(profile.value, VodKind.MOVIE, playlist, key)

    private fun mark(profile: ProfileId, key: String, stamp: Long = at(now - 500), unresolved: Boolean = false) = SyncMarkEntity(
        SyncKind.FAVOURITE, profile.value, "tag", key, true, stamp, "node-b", unresolved = unresolved,
    )

    private suspend fun marks(profile: ProfileId) = db.syncMarkDao().marksOf(profile.value)

    private suspend fun row(id: ProfileId) = db.profileDao().get(id.value)

    private fun historyKeys(profile: ProfileId): List<String> {
        val cursor = db.openHelper.readableDatabase.query("SELECT channelKey FROM history WHERE profileId = '${profile.value}'")
        return cursor.use { c -> generateSequence { if (c.moveToNext()) c.getString(0) else null }.toList() }
    }

    @Test fun theSmallerIdWins() = runTest {
        remote(record(ann2), record(ann))
        val before = row(ann2)!!.stamp
        val report = merger.run(ProfileId.MAIN)
        assertEquals(1, report.merged)
        assertFalse(row(ann)!!.deleted)
        val loser = row(ann2)!!
        assertTrue(loser.deleted)
        assertEquals(ann.value, loser.mergedInto)
        // The merge is a change like any other: it takes a new stamp so it reaches the other TVs.
        assertTrue(loser.stamp > before)
        assertEquals("node-a", loser.stampNode)
        assertEquals(listOf(ann), repo.liveNow().map { it.id }.filter { it != ProfileId.MAIN })
    }

    @Test fun threeOfAKindLeaveTheSmallestId() = runTest {
        remote(record(ann2), record(ann3), record(ann))
        assertEquals(2, merger.run(null).merged)
        assertEquals(ann.value, row(ann2)!!.mergedInto)
        assertEquals(ann.value, row(ann3)!!.mergedInto)
    }

    @Test fun rowsOfBothAreUnitedAndTheWinnersRowStays() = runTest {
        remote(record(ann), record(ann2))
        playlist()
        favourite(ann, "a"); favourite(ann, "b"); favourite(ann2, "c"); favourite(ann2, "a"); favourite(ann2, "d")
        db.vodLibraryDao().add(MyListEntity(ann.value, TitleKind.FILM, playlist, "f", instant(10)))
        db.vodLibraryDao().add(MyListEntity(ann2.value, TitleKind.FILM, playlist, "f", instant(20)))
        db.vodLibraryDao().add(MyListEntity(ann2.value, TitleKind.FILM, playlist, "g", instant(30)))
        db.vodLibraryDao().dismiss(ContinueDismissalEntity(ann.value, TitleKind.FILM, playlist, "f", instant(5)))
        db.vodLibraryDao().dismiss(ContinueDismissalEntity(ann2.value, TitleKind.FILM, playlist, "f", instant(6)))
        db.vodLibraryDao().dismiss(ContinueDismissalEntity(ann2.value, TitleKind.FILM, playlist, "h", instant(7)))

        merger.run(ProfileId.MAIN)

        // The winner's own order first, then the loser's in its own order; the shared one keeps the winner's place.
        assertEquals(listOf("a", "b", "c", "d"), favouriteKeys(ann))
        assertEquals(emptyList<String>(), favouriteKeys(ann2))
        val list = db.vodLibraryDao().myListRows(ann.value).associate { it.key to it.addedAt }
        assertEquals(mapOf("f" to instant(10), "g" to instant(30)), list)
        assertEquals(emptyList<MyListEntity>(), db.vodLibraryDao().myListRows(ann2.value))
        assertEquals(instant(5), db.vodLibraryDao().dismissedAt(ann.value, TitleKind.FILM, playlist, "f"))
        assertEquals(instant(7), db.vodLibraryDao().dismissedAt(ann.value, TitleKind.FILM, playlist, "h"))
        assertNull(db.vodLibraryDao().dismissedAt(ann2.value, TitleKind.FILM, playlist, "h"))
    }

    @Test fun equalWatchTimesKeepTheWinnersRow() = runTest {
        remote(record(ann), record(ann2))
        playlist()
        progress(ann, "f", position = 10, watchedAt = 500)
        progress(ann2, "f", position = 99, watchedAt = 500)
        db.historyDao().record(ann.value, ChannelRef(playlist, "c"), instant(500), 30)
        db.historyDao().record(ann2.value, ChannelRef(playlist, "c"), instant(500), 30)
        merger.run(ProfileId.MAIN)
        assertEquals(10L, progressOf(ann, "f")!!.positionMs)
        assertNull(progressOf(ann2, "f"))
        assertEquals(listOf("c"), historyKeys(ann))
        assertEquals(emptyList<String>(), historyKeys(ann2))
    }

    @Test fun theLaterWatchWinsForProgressAndHistory() = runTest {
        remote(record(ann), record(ann2))
        playlist()
        progress(ann, "later", position = 10, watchedAt = 500)
        progress(ann2, "later", position = 99, watchedAt = 900)
        progress(ann, "earlier", position = 10, watchedAt = 900)
        progress(ann2, "earlier", position = 99, watchedAt = 500)
        db.historyDao().record(ann.value, ChannelRef(playlist, "c"), instant(500), 30)
        db.historyDao().record(ann2.value, ChannelRef(playlist, "c"), instant(900), 30)
        merger.run(ProfileId.MAIN)
        assertEquals(99L, progressOf(ann, "later")!!.positionMs)
        assertEquals(10L, progressOf(ann, "earlier")!!.positionMs)
        assertNull(progressOf(ann2, "later"))
        assertNull(progressOf(ann2, "earlier"))
        val watched = db.openHelper.readableDatabase
            .query("SELECT watchedAt FROM history WHERE profileId = '${ann.value}' AND channelKey = 'c'")
            .use { c -> c.moveToFirst(); c.getLong(0) }
        assertEquals(900L, watched)
    }

    @Test fun historyStaysWithinItsSizeAfterTheUnion() = runTest {
        remote(record(ann), record(ann2))
        playlist()
        for (i in 1..30) db.historyDao().record(ann.value, ChannelRef(playlist, "w$i"), instant(1_000L + i), 30)
        for (i in 1..30) db.historyDao().record(ann2.value, ChannelRef(playlist, "l$i"), instant(2_000L + i), 30)
        merger.run(ProfileId.MAIN)
        val keys = historyKeys(ann)
        assertEquals(30, keys.size)
        // The newest thirty of the union: all of the loser's.
        assertTrue(keys.all { it.startsWith("l") })
        assertEquals(0, historyKeys(ann2).size)
    }

    @Test fun marksAreRedirectedWithTheirOriginalStamps() = runTest {
        remote(record(ann), record(ann2))
        val stamp = at(now - 700)
        db.syncMarkDao().put(mark(ann2, "x", stamp))
        db.syncMarkDao().put(mark(ann, "y"))
        merger.run(ProfileId.MAIN)
        val moved = db.syncMarkDao().get(MarkKey(SyncKind.FAVOURITE, ann.value, "tag", "x"))!!
        assertEquals(stamp, moved.stamp)
        assertEquals("node-b", moved.stampNode)
        assertEquals(emptyList<SyncMarkEntity>(), marks(ann2))
        assertEquals(setOf("x", "y"), marks(ann).map { it.itemKey }.toSet())
    }

    @Test fun aNewerMarkOfTheWinnerIsNotReplacedByTheLosers() = runTest {
        remote(record(ann), record(ann2))
        db.syncMarkDao().put(mark(ann2, "x", at(now - 900)))
        db.syncMarkDao().put(mark(ann, "x", at(now - 100)))
        db.syncMarkDao().put(mark(ann, "z"))
        merger.run(ProfileId.MAIN)
        assertEquals(at(now - 100), db.syncMarkDao().get(MarkKey(SyncKind.FAVOURITE, ann.value, "tag", "x"))!!.stamp)
        assertEquals(emptyList<SyncMarkEntity>(), marks(ann2))
    }

    @Test fun waitingMarksMoveToTheWinnerAndStayWaiting() = runTest {
        remote(record(ann), record(ann2))
        val stamp = at(now - 800)
        db.syncMarkDao().put(mark(ann2, "w", stamp, unresolved = true))
        db.syncMarkDao().put(mark(ann, "keep"))
        merger.run(ProfileId.MAIN)
        val moved = db.syncMarkDao().get(MarkKey(SyncKind.FAVOURITE, ann.value, "tag", "w"))!!
        assertTrue(moved.unresolved)
        assertEquals(stamp, moved.stamp)
        assertEquals(emptyList<SyncMarkEntity>(), marks(ann2))
    }

    @Test fun aDeletedProfilesMarksAreRemovedWaitingOnesToo() = runTest {
        remote(record(ann))
        remote(ProfileRecord(ann, null, 1, false, true, null, at(now - 10), "node-b"))
        db.syncMarkDao().put(mark(ann, "w", unresolved = true))
        db.syncMarkDao().put(mark(ann, "p"))
        db.syncMarkDao().put(mark(ProfileId.MAIN, "m"))
        val report = merger.run(ProfileId.MAIN)
        assertEquals(1, report.removed)
        assertEquals(emptyList<SyncMarkEntity>(), marks(ann))
        assertEquals(1, marks(ProfileId.MAIN).size)
    }

    @Test fun anAliasSurvivesARenameOfTheWinner() = runTest {
        remote(record(ann), record(ann2))
        merger.run(ProfileId.MAIN)
        assertEquals(ProfileTarget.Redirect(ann.value), repo.resolve(ann2.value))
        assertEquals(RenameResult.Renamed, repo.rename(ann, "Annie"))
        assertEquals(ProfileTarget.Redirect(ann.value), repo.resolve(ann2.value))
        assertEquals(0, merger.run(ProfileId.MAIN).merged)
        assertTrue(row(ann2)!!.deleted)
    }

    @Test fun deletingAWinnerRemovesWhatWasMergedIntoIt() = runTest {
        remote(record(ann), record(ann2))
        playlist()
        favourite(ann2, "c")
        db.syncMarkDao().put(mark(ann2, "x"))
        // The loser is in use, so its rows wait where they are.
        merger.run(ann2)
        assertEquals(listOf("c"), favouriteKeys(ann2))
        assertEquals(DeleteResult.Deleted, repo.delete(ann, ann2))
        // The winner is gone, so what waited under the loser has nowhere to go.
        db.syncMarkDao().put(mark(ProfileId.MAIN, "tail"))
        val report = merger.run(ProfileId.MAIN)
        assertEquals(1, report.removed)
        assertEquals(emptyList<String>(), favouriteKeys(ann2))
        assertEquals(emptyList<SyncMarkEntity>(), marks(ann2))
    }

    @Test fun differentKidsFlagsNeverMerge() = runTest {
        remote(record(ann), record(ann2, kids = true))
        val report = merger.run(ProfileId.MAIN)
        assertEquals(0, report.merged)
        assertFalse(row(ann)!!.deleted)
        assertFalse(row(ann2)!!.deleted)
        assertEquals(2, repo.liveNow().count { it.id != ProfileId.MAIN })
    }

    @Test fun theOriginalNeverMerges() = runTest {
        // The original carries a name that a second profile has too.
        remote(ProfileRecord(ProfileId.MAIN, "Ann", 1, false, false, null, at(now - 500), "node-b"), record(ann))
        assertEquals("Ann", row(ProfileId.MAIN)!!.name)
        val report = merger.run(ProfileId.MAIN)
        assertEquals(0, report.merged)
        assertFalse(row(ProfileId.MAIN)!!.deleted)
        assertFalse(row(ann)!!.deleted)
    }

    @Test fun aMergedLoserStopsCountingTowardTheLimits() = runTest {
        remote(record(ann), record(ann2))
        merger.run(ProfileId.MAIN)
        // The original, the winner and six more make eight; a ninth is refused.
        for (i in 1..6) assertTrue(repo.create("P$i", 0, false) is CreateResult.Created)
        assertEquals(CreateResult.AtLimit, repo.create("Last", 0, false))
        assertEquals(8, repo.liveNow().size)
    }

    @Test fun runningTwiceChangesNothing() = runTest {
        remote(record(ann), record(ann2))
        playlist()
        favourite(ann2, "c")
        db.syncMarkDao().put(mark(ann2, "x"))
        merger.run(ProfileId.MAIN)
        val rows = repo.rowsNow()
        val seq = db.syncMarkDao().maxSeq()
        val again = merger.run(ProfileId.MAIN)
        assertEquals(MergeReport(0, 0, 0), again)
        assertEquals(rows, repo.rowsNow())
        assertEquals(seq, db.syncMarkDao().maxSeq())
        assertEquals(listOf("c"), favouriteKeys(ann))
    }

    @Test fun aMergeNeverTurnsKidsOffOrChangesTheActiveProfile() = runTest {
        remote(record(ann, kids = true), record(ann2, kids = true))
        playlist()
        favourite(ann2, "c")
        // The loser is the profile in use: it is stored as merged, but nothing under it moves.
        val report = merger.run(ann2)
        assertEquals(1, report.merged)
        assertEquals(0, report.moved)
        assertEquals(listOf("c"), favouriteKeys(ann2))
        assertEquals(emptyList<String>(), favouriteKeys(ann))
        assertTrue(row(ann)!!.kids)
        assertTrue(row(ann2)!!.kids)
        assertNotNull(row(ann2)!!.mergedInto)
        // Once it is left, the next run finishes the move.
        assertEquals(1, merger.run(ProfileId.MAIN).moved)
        assertEquals(listOf("c"), favouriteKeys(ann))
        assertEquals(emptyList<String>(), favouriteKeys(ann2))
    }

    @Test fun aChainOfMergesMovesRowsToTheLastWinner() = runTest {
        remote(record(ann), record(ann2))
        playlist()
        favourite(ann2, "c")
        merger.run(ann2)
        // The winner is itself merged into another one before the loser's rows moved.
        val smaller = ProfileId.parse("0000000000000001")!!
        remote(record(smaller))
        merger.run(ann2)
        assertEquals(ProfileTarget.Redirect(smaller.value), repo.resolve(ann2.value))
        merger.run(ProfileId.MAIN)
        assertEquals(listOf("c"), favouriteKeys(smaller))
    }

    @Test fun aLoserWhoseWinnerIsNotHereYetKeepsItsRowsUntilTheWinnerArrives() = runTest {
        playlist()
        remote(ProfileRecord(ann2, null, 1, false, true, ann, at(now - 500), "node-b"))
        favourite(ann2, "c")
        db.syncMarkDao().put(mark(ann2, "x"))
        db.syncMarkDao().put(mark(ProfileId.MAIN, "tail"))
        val first = merger.run(ProfileId.MAIN)
        assertEquals(MergeReport(0, 0, 0), first)
        assertEquals(listOf("c"), favouriteKeys(ann2))
        assertEquals(1, marks(ann2).size)
        // The winner arrives: what waited moves to it.
        remote(record(ann))
        assertEquals(1, merger.run(ProfileId.MAIN).moved)
        assertEquals(listOf("c"), favouriteKeys(ann))
        assertEquals(emptyList<String>(), favouriteKeys(ann2))
        assertEquals(setOf("x"), marks(ann).map { it.itemKey }.toSet())
    }

    @Test fun aChainEndingInADeletionStillRemovesWhatTheLoserHeld() = runTest {
        playlist()
        remote(ProfileRecord(ann2, null, 1, false, true, ann, at(now - 500), "node-b"), ProfileRecord(ann, null, 1, false, true, null, at(now - 400), "node-b"))
        favourite(ann2, "c")
        assertEquals(1, merger.run(ProfileId.MAIN).removed)
        assertEquals(emptyList<String>(), favouriteKeys(ann2))
    }

    @Test fun aSwitchBetweenTheApplyAndTheRunIsSeen() = runTest {
        var current: ProfileId? = null
        val watching = ProfileMerger(db, repo, { now }, { current })
        playlist()
        remote(record(ann), record(ann2))
        favourite(ann2, "c")
        // The profile in use changed to the loser after the caller read the old one.
        current = ann2
        assertEquals(0, watching.run(ProfileId.MAIN).moved)
        assertEquals(listOf("c"), favouriteKeys(ann2))
        current = ProfileId.MAIN
        assertEquals(1, watching.run(ProfileId.MAIN).moved)
        assertEquals(listOf("c"), favouriteKeys(ann))
    }

    @Test fun aRemovedProfilesKeptMarkIsNotCountedAgain() = runTest {
        remote(record(ann))
        remote(ProfileRecord(ann, null, 1, false, true, null, at(now - 10), "node-b"))
        db.syncMarkDao().put(mark(ann, "p1"))
        db.syncMarkDao().put(mark(ann, "p2"))
        assertEquals(1, merger.run(ProfileId.MAIN).removed)
        assertEquals(1, marks(ann).size)
        assertEquals(MergeReport(0, 0, 0), merger.run(ProfileId.MAIN))
    }
}
