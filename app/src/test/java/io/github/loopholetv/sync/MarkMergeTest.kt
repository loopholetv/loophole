package io.github.loopholetv.sync

import io.github.loopholetv.data.db.SyncMarkEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class MarkMergeTest {
    private fun mark(key: String, present: Boolean, stamp: Long, node: String = "a") =
        SyncMarkEntity(SyncKind.FAVOURITE, "main", "t", key, present, stamp, node)

    /** Applies [marks] in order to an in-memory table keyed like the database. */
    private fun apply(marks: List<SyncMarkEntity>): Map<Triple<SyncKind, String, String>, SyncMarkEntity> {
        val table = HashMap<Triple<SyncKind, String, String>, SyncMarkEntity>()
        for (m in marks) {
            val k = Triple(m.kind, m.tag, m.itemKey)
            if (MarkMerge.wins(m, table[k])) table[k] = m
        }
        return table
    }

    private fun <T> permutations(list: List<T>): List<List<T>> =
        if (list.size <= 1) listOf(list)
        else list.flatMap { x -> permutations(list - x).map { listOf(x) + it } }

    @Test fun everyOrderGivesTheSameResult() {
        val marks = listOf(mark("A", true, 1), mark("B", false, 2), mark("C", true, 3), mark("B", true, 1))
        val expected = apply(marks)
        permutations(marks).forEach { assertEquals(expected, apply(it)) }
    }

    @Test fun addAndRemoveWhileApartLaterWins() {
        val add = mark("A", true, 10, "a")
        val remove = mark("A", false, 20, "b")
        assertFalse(apply(listOf(add, remove))[Triple(SyncKind.FAVOURITE, "t", "A")]!!.present)
        assertFalse(apply(listOf(remove, add))[Triple(SyncKind.FAVOURITE, "t", "A")]!!.present)
    }

    @Test fun addOnBothIsOnePresent() {
        val result = apply(listOf(mark("A", true, 10, "a"), mark("A", true, 11, "b")))
        assertEquals(1, result.size)
        assertTrue(result.values.single().present)
    }

    @Test fun removeBeforeAddResurrectsOnlyIfLater() {
        val remove = mark("A", false, 10)
        assertTrue(apply(listOf(remove, mark("A", true, 11))).values.single().present)
        assertFalse(apply(listOf(remove, mark("A", true, 9))).values.single().present)
    }

    @Test fun equalStampAndNodeIsNotAWin() {
        val existing = mark("A", true, 10, "a")
        assertFalse(MarkMerge.wins(mark("A", true, 10, "a"), existing))
        assertTrue(MarkMerge.wins(mark("A", false, 10, "a"), existing))
        assertFalse(MarkMerge.wins(existing, mark("A", false, 10, "a")))
        assertTrue(MarkMerge.wins(mark("A", false, 10, "b"), existing))
        assertFalse(MarkMerge.wins(mark("A", false, 10, "0"), existing))
        assertTrue(MarkMerge.wins(mark("A", false, 1, "a"), null))
    }

    @Test fun exchangeIsIdempotent() {
        val marks = listOf(mark("A", true, 1), mark("A", false, 5, "b"), mark("B", true, 3))
        val once = apply(marks)
        assertEquals(once, apply(marks + marks))
        assertEquals(once, apply(once.values.toList() + marks))
    }

    @Test fun commutative() {
        val random = Random(1234)
        repeat(200) {
            // Equal (stamp, node) with different content is allowed: the merge is a total order on content too.
            val marks = List(random.nextInt(2, 25)) {
                mark("k${random.nextInt(4)}", random.nextBoolean(), random.nextLong(0, 4), "n${random.nextInt(2)}")
                    .copy(name = listOf(null, "x", "y").random(random), year = listOf(null, 1, 2).random(random))
            }
            val expected = apply(marks)
            repeat(5) { assertEquals(expected, apply(marks.shuffled(random))) }
        }
    }

    @Test fun contentBreaksAnEqualStampAndNode() {
        val a = mark("A", true, 5).copy(name = "x")
        val b = mark("A", true, 5).copy(name = "y")
        assertTrue(MarkMerge.wins(b, a))
        assertFalse(MarkMerge.wins(a, b))
    }

    @Test fun implausibleStampsAreNotAdmissible() {
        val now = 1_800_000_000_000L
        val hour = 3600 * 1000L
        assertFalse(MarkMerge.admissible(mark("A", true, Long.MAX_VALUE), now))
        assertFalse(MarkMerge.admissible(mark("A", true, -5), now))
        assertFalse(MarkMerge.admissible(mark("A", true, (now + 48 * hour) shl 16), now))
        assertTrue(MarkMerge.admissible(mark("A", true, (now + 23 * hour) shl 16), now))
    }

    @Test fun staleRemovalsAreNotAdmissibleButStalePresenceIs() {
        val now = 1_800_000_000_000L
        val old = (now - TOMBSTONE_MS - 1000) shl 16
        assertFalse(MarkMerge.admissible(mark("A", false, old), now))
        assertTrue(MarkMerge.admissible(mark("A", true, old), now))
        assertTrue(MarkMerge.admissible(mark("A", false, (now - 1000) shl 16), now))
    }
}
