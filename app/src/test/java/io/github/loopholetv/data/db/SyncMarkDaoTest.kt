package io.github.loopholetv.data.db

import io.github.loopholetv.sync.SyncClock
import io.github.loopholetv.sync.MarkKey
import io.github.loopholetv.sync.SyncKind
import io.github.loopholetv.sync.TOMBSTONE_MS
import io.github.loopholetv.sync.tombstoneCutoff
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SyncMarkDaoTest {
    private companion object {
        /** Small so the tiny test stamps are inside the plausible window and no removal is stale. */
        const val NOW = 1000L
    }

    private lateinit var db: AppDatabase
    private val dao get() = db.syncMarkDao()

    @Before fun setUp() {
        db = inMemoryDb()
    }

    @After fun tearDown() = db.close()

    private fun mark(
        key: String,
        present: Boolean = true,
        stamp: Long = 10,
        node: String = "a",
        kind: SyncKind = SyncKind.FAVOURITE,
    ) = SyncMarkEntity(kind, "main", "tag", key, present, stamp, node, name = "N", group = "G", guideId = "g", year = 1999)

    @Test fun putIfNewerKeepsTheLaterStamp() = runTest {
        assertTrue(dao.putIfNewer(mark("A", present = true, stamp = 10), NOW))
        assertTrue(dao.putIfNewer(mark("A", present = false, stamp = 20), NOW))
        assertFalse(dao.putIfNewer(mark("A", present = true, stamp = 15), NOW))
        val stored = dao.get(MarkKey(SyncKind.FAVOURITE, "main", "tag", "A"))!!
        assertFalse(stored.present)
        assertEquals(20, stored.stamp)
        assertEquals("N", stored.name)
        assertEquals(1999, stored.year)
    }

    @Test fun identicalMarkIsIgnored() = runTest {
        assertTrue(dao.putIfNewer(mark("A", present = true, stamp = 10, node = "a"), NOW))
        assertFalse(dao.putIfNewer(mark("A", present = true, stamp = 10, node = "a"), NOW))
        assertEquals(1L, dao.maxSeq())
    }

    @Test fun equalStampAndNodeRemovalBeatsPresence() = runTest {
        dao.putIfNewer(mark("A", present = true, stamp = 10, node = "a"), NOW)
        assertTrue(dao.putIfNewer(mark("A", present = false, stamp = 10, node = "a"), NOW))
        assertFalse(dao.putIfNewer(mark("A", present = true, stamp = 10, node = "a"), NOW))
        assertFalse(dao.get(MarkKey(SyncKind.FAVOURITE, "main", "tag", "A"))!!.present)
    }

    @Test fun tieBrokenByNode() = runTest {
        dao.putIfNewer(mark("A", present = true, stamp = 10, node = "a"), NOW)
        assertTrue(dao.putIfNewer(mark("A", present = false, stamp = 10, node = "b"), NOW))
        assertFalse(dao.putIfNewer(mark("A", present = true, stamp = 10, node = "a"), NOW))
        assertEquals("b", dao.get(MarkKey(SyncKind.FAVOURITE, "main", "tag", "A"))!!.stampNode)
    }

    @Test fun kindsAreSeparateRows() = runTest {
        dao.put(mark("A", kind = SyncKind.FAVOURITE))
        dao.put(mark("A", kind = SyncKind.MY_FILM))
        assertEquals(2, dao.count())
        assertNull(dao.get(MarkKey(SyncKind.MY_SHOW, "main", "tag", "A")))
    }

    @Test fun aboveReturnsInArrivalOrderAndLimited() = runTest {
        // 501 marks: one more than a batch, so the boundary is covered.
        for (i in 1..501) dao.put(mark("k%04d".format(i), stamp = i.toLong()))
        val first = dao.above(0, 500)
        assertEquals(500, first.size)
        assertEquals((1L..500L).toList(), first.map { it.seq })
        val rest = dao.above(first.last().seq, 500)
        assertEquals(listOf(501L), rest.map { it.seq })
        assertEquals(501L, dao.maxStamp())
        assertEquals(501L, dao.maxSeq())
        assertTrue(dao.above(501, 500).isEmpty())
    }

    @Test fun aLowerStampThatArrivedLaterIsAfterTheCursor() = runTest {
        dao.putIfNewer(mark("new", stamp = 1000), NOW)
        val cursor = dao.maxSeq()!!
        dao.putIfNewer(mark("relayed", stamp = 5), NOW)
        assertEquals(listOf("relayed"), dao.above(cursor, 10).map { it.itemKey })
    }

    @Test fun aWinningUpdateGetsANewSeq() = runTest {
        dao.putIfNewer(mark("A", stamp = 1), NOW)
        dao.putIfNewer(mark("B", stamp = 2), NOW)
        dao.putIfNewer(mark("A", present = false, stamp = 3), NOW)
        assertEquals(listOf("B", "A"), dao.above(0, 10).map { it.itemKey })
        dao.putIfNewer(mark("B", stamp = 1), NOW)
        assertEquals(listOf("B", "A"), dao.above(0, 10).map { it.itemKey })
    }

    @Test fun maxStampIsNullWhenEmpty() = runTest {
        assertNull(dao.maxStamp())
    }

    @Test fun purgeKeepsPresentAndRecentRemovals() = runTest {
        val now = 1_800_000_000_000L
        val cutoff = tombstoneCutoff(now)
        dao.put(mark("oldPresent", present = true, stamp = cutoff - 100))
        dao.put(mark("oldRemoved", present = false, stamp = cutoff - 100))
        dao.put(mark("recentRemoved", present = false, stamp = cutoff + 100))
        assertEquals(1, dao.purgeRemovedBefore(cutoff))
        assertNull(dao.get(MarkKey(SyncKind.FAVOURITE, "main", "tag", "oldRemoved")))
        assertTrue(dao.get(MarkKey(SyncKind.FAVOURITE, "main", "tag", "oldPresent"))!!.present)
        assertFalse(dao.get(MarkKey(SyncKind.FAVOURITE, "main", "tag", "recentRemoved"))!!.present)
    }

    @Test fun tombstoneOlderThan90DaysIsForgotten() = runTest {
        val now = 1_800_000_000_000L
        val day = 24L * 3600 * 1000
        dao.put(mark("ninetyOne", present = false, stamp = (now - 91 * day) shl 16))
        dao.put(mark("eightyNine", present = false, stamp = (now - 89 * day) shl 16))
        dao.purgeRemovedBefore(tombstoneCutoff(now))
        assertNull(dao.get(MarkKey(SyncKind.FAVOURITE, "main", "tag", "ninetyOne")))
        assertEquals(false, dao.get(MarkKey(SyncKind.FAVOURITE, "main", "tag", "eightyNine"))!!.present)
    }

    @Test fun anImplausibleStampIsNotStoredAndTheClockKeepsWorking() = runTest {
        val now = 1_800_000_000_000L
        assertFalse(dao.putIfNewer(mark("A", stamp = Long.MAX_VALUE), now))
        assertFalse(dao.putIfNewer(mark("B", stamp = -3), now))
        assertEquals(0, dao.count())
        val clock = SyncClock({ "a" }, { now }, { dao.maxStamp() })
        clock.observe(Long.MAX_VALUE)
        val s = clock.next()
        dao.put(mark("C", stamp = s.value))
        assertTrue(clock.next().value > s.value)
    }

    @Test fun aStaleRemovalIsNotStored() = runTest {
        val now = 1_800_000_000_000L
        assertFalse(dao.putIfNewer(mark("A", present = false, stamp = (now - TOMBSTONE_MS - 5000) shl 16), now))
        assertEquals(0, dao.count())
        assertTrue(dao.putIfNewer(mark("A", present = false, stamp = (now - 5000) shl 16), now))
    }

    @Test fun seqIsNeverReusedAfterAPurge() = runTest {
        dao.put(mark("keep", present = true, stamp = 100))
        dao.put(mark("old", present = false, stamp = 1))
        val top = dao.maxSeq()!!
        assertEquals(0, dao.purgeRemovedBefore(1000))
        assertEquals(top, dao.maxSeq())
        dao.put(mark("next", stamp = 200))
        assertTrue(dao.maxSeq()!! > top)
        // The old tombstone is no longer the top row, so now it can go.
        assertEquals(1, dao.purgeRemovedBefore(1000))
        dao.put(mark("again", stamp = 300))
        assertEquals(top + 2, dao.maxSeq())
    }

    @Test fun noForeignKeyDeletingAPlaylistKeepsMarks() = runTest {
        val p = db.addPlaylist()
        dao.put(mark("A"))
        db.playlistDao().delete(p)
        assertEquals(1, dao.count())
    }

    @Test fun toStringHidesKeysAndNames() {
        val s = mark("secret-key").toString()
        assertFalse(s.contains("secret-key"))
        assertFalse(s.contains("tag"))
        assertFalse(s.contains("N,"))
        assertTrue(s.contains("FAVOURITE"))
    }
    @Test fun unresolvedMarksPageInArrivalOrderAndSettleKeepsStampAndSeq() = runTest {
        for (k in listOf("a", "b", "c")) dao.putIfNewer(mark(k).copy(unresolved = true), NOW)
        dao.putIfNewer(mark("d"), NOW)

        assertEquals(3, dao.unresolvedCount().first())
        val firstPage = dao.unresolvedAfter(0, 2)
        assertEquals(listOf("a", "b"), firstPage.map { it.itemKey })
        assertEquals(listOf("c"), dao.unresolvedAfter(firstPage.last().seq, 2).map { it.itemKey })

        val before = dao.get(MarkKey(SyncKind.FAVOURITE, "main", "tag", "b"))!!
        dao.settle(MarkKey(SyncKind.FAVOURITE, "main", "tag", "b"))
        val after = dao.get(MarkKey(SyncKind.FAVOURITE, "main", "tag", "b"))!!
        assertFalse(after.unresolved)
        assertEquals(before.copy(unresolved = false), after)
        assertEquals(2, dao.unresolvedCount().first())
    }

    @Test fun marksDifferingOnlyInProfileAreDistinct() = runTest {
        val other = "0123456789abcdef"
        assertTrue(dao.putIfNewer(mark("A", present = true, stamp = 10), NOW))
        assertTrue(dao.putIfNewer(mark("A", present = false, stamp = 10).copy(profileId = other), NOW))
        assertEquals(2, dao.count())
        assertTrue(dao.get(MarkKey(SyncKind.FAVOURITE, "main", "tag", "A"))!!.present)
        assertFalse(dao.get(MarkKey(SyncKind.FAVOURITE, other, "tag", "A"))!!.present)
        // An older mark of one profile never loses to the newer mark of the other.
        assertFalse(dao.putIfNewer(mark("A", present = true, stamp = 5), NOW))
        assertTrue(dao.putIfNewer(mark("A", present = true, stamp = 20).copy(profileId = other), NOW))
        assertEquals(10L, dao.get(MarkKey(SyncKind.FAVOURITE, "main", "tag", "A"))!!.stamp)
        assertEquals(20L, dao.get(MarkKey(SyncKind.FAVOURITE, other, "tag", "A"))!!.stamp)
    }

    @Test fun fillHintsAndSettleAreScopedToTheKey() = runTest {
        val other = "0123456789abcdef"
        val bare = mark("A").copy(name = null, group = null, guideId = null, year = null, unresolved = true)
        dao.put(bare)
        dao.put(bare.copy(profileId = other))

        dao.fillHints(MarkKey(SyncKind.FAVOURITE, other, "tag", "A"), "Name", "Group", "gid", 2001)
        val mine = dao.get(MarkKey(SyncKind.FAVOURITE, "main", "tag", "A"))!!
        val theirs = dao.get(MarkKey(SyncKind.FAVOURITE, other, "tag", "A"))!!
        assertNull(mine.name)
        assertEquals(listOf("Name", "Group", "gid", 2001), listOf(theirs.name, theirs.group, theirs.guideId, theirs.year))

        dao.settle(MarkKey(SyncKind.FAVOURITE, "main", "tag", "A"))
        assertFalse(dao.get(MarkKey(SyncKind.FAVOURITE, "main", "tag", "A"))!!.unresolved)
        assertTrue(dao.get(MarkKey(SyncKind.FAVOURITE, other, "tag", "A"))!!.unresolved)
        assertEquals(1, dao.unresolvedCount().first())
    }

    @Test fun aNewerMarkReplacesTheWaitingState() = runTest {
        dao.putIfNewer(mark("a", stamp = 10).copy(unresolved = true), NOW)
        dao.putIfNewer(mark("a", present = false, stamp = 20), NOW)
        assertFalse(dao.get(MarkKey(SyncKind.FAVOURITE, "main", "tag", "a"))!!.unresolved)
    }
}
