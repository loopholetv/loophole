package io.github.loopholetv.sync

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncClockTest {
    private fun clock(wall: () -> Long, seen: () -> Long? = { null }, node: String = "tv-a") =
        SyncClock({ node }, wall, { seen() })

    @Test fun neverGoesBackwardsWhenWallClockIsBehind() = runTest {
        val c = clock(wall = { 1000L }, seen = { 5000L shl 16 })
        val s = c.next()
        assertTrue(s.value > 5000L shl 16)
    }

    @Test fun counterAdvancesWithinAMillisecond() = runTest {
        val c = clock(wall = { 42L })
        val a = c.next()
        val b = c.next()
        val d = c.next()
        assertEquals(42L shl 16, a.value)
        assertEquals((42L shl 16) + 1, b.value)
        assertEquals((42L shl 16) + 2, d.value)
    }

    @Test fun counterOverflowAdvancesWall() = runTest {
        val c = clock(wall = { 42L })
        c.observe((42L shl 16) or 0xFFFF)
        val s = c.next()
        assertEquals(43L shl 16, s.value)
    }

    @Test fun observeRaisesTheFloor() = runTest {
        val c = clock(wall = { 10L })
        c.observe(99L shl 16)
        assertTrue(c.next().value > 99L shl 16)
    }

    @Test fun wallClockAheadWins() = runTest {
        val c = clock(wall = { 7000L }, seen = { 5000L shl 16 })
        assertEquals(7000L shl 16, c.next().value)
    }

    @Test fun readsTheStoredHighestEachTime() = runTest {
        var stored: Long? = null
        val c = clock(wall = { 1L }, seen = { stored })
        c.next()
        stored = 500L shl 16
        assertTrue(c.next().value > 500L shl 16)
    }

    @Test fun tieBreakByNodeIsTotal() {
        val a = Stamp(5, "tv-a")
        val b = Stamp(5, "tv-b")
        assertTrue(Stamp.compare(a, b) < 0)
        assertTrue(Stamp.compare(b, a) > 0)
        assertEquals(0, Stamp.compare(a, Stamp(5, "tv-a")))
        assertTrue(Stamp.compare(Stamp(6, "tv-a"), b) > 0)
    }

    @Test fun aClockAHundredYearsAheadIsIgnoredAndLaterRealChangesStillWin() = runTest {
        val hundredYearsMs = 100L * 365 * 24 * 3600 * 1000
        val now = 1_800_000_000_000L
        val farStamp = (now + hundredYearsMs) shl 16

        val local = SyncClock({ "near" }, { now }, { null })
        // The far stamp is refused, so it never raises the floor: later local changes stay on the real clock.
        assertFalse(isPlausibleStamp(farStamp, now))
        local.observe(farStamp)
        assertEquals(now shl 16, local.next().value)
    }

    @Test fun observingANearFutureStampRaisesLaterChangesAboveIt() = runTest {
        val now = 1_800_000_000_000L
        val ahead = (now + 23 * 3600 * 1000L) shl 16
        val local = SyncClock({ "near" }, { now }, { null })
        local.observe(ahead)
        assertTrue(local.next().value > ahead)
    }

    @Test fun tombstoneCutoffIsNinetyDaysBack() {
        val now = 1_800_000_000_000L
        assertEquals((now - TOMBSTONE_MS) shl 16, tombstoneCutoff(now))
        assertEquals(0L, tombstoneCutoff(1000L))
    }

    @Test fun wallGoingBackwardsWithinAProcessKeepsIncreasing() = runTest {
        var wall = 5000L
        val c = clock(wall = { wall })
        val a = c.next()
        wall = 100L
        val b = c.next()
        val d = c.next()
        assertTrue(b.value > a.value)
        assertTrue(d.value > b.value)
    }

    @Test fun restartRereadsTheStoredMax() = runTest {
        var stored: Long? = null
        val first = clock(wall = { 10L }, seen = { stored })
        stored = first.next().value
        val second = clock(wall = { 10L }, seen = { stored })
        assertTrue(second.next().value > stored!!)
    }

    @Test fun counterOverflowStartingFromTheStoredMax() = runTest {
        val c = clock(wall = { 1L }, seen = { (42L shl 16) or 0xFFFF })
        assertEquals(43L shl 16, c.next().value)
    }

    @Test fun nextAfterANearFutureStampStillIncreases() = runTest {
        val now = 1_800_000_000_000L
        val near = (now + 23 * 3600 * 1000L) shl 16
        val c = SyncClock({ "a" }, { now }, { near })
        val a = c.next()
        val b = c.next()
        assertTrue(a.value > near)
        assertTrue(b.value > a.value)
    }

    @Test fun exhaustedStampSpaceFailsInsteadOfWrapping() = runTest {
        val c = clock(wall = { 1L }, seen = { Long.MAX_VALUE })
        try {
            c.next()
            org.junit.Assert.fail("expected an error")
        } catch (_: IllegalStateException) {
        }
    }

    @Test fun observeIgnoresImplausibleStamps() = runTest {
        val c = clock(wall = { 1_800_000_000_000L })
        c.observe(Long.MAX_VALUE)
        c.observe(-1)
        assertEquals(1_800_000_000_000L shl 16, c.next().value)
    }

    @Test fun plausibleStampsAreBounded() {
        val now = 1_800_000_000_000L
        val hour = 3600 * 1000L
        assertTrue(isPlausibleStamp((now + 23 * hour) shl 16, now))
        assertFalse(isPlausibleStamp((now + 48 * hour) shl 16, now))
        assertFalse(isPlausibleStamp(Long.MAX_VALUE, now))
        assertFalse(isPlausibleStamp(-1, now))
        assertTrue(isPlausibleStamp(0, now))
    }

    @Test fun purgeIsBoundedByTheNewestStampHeld() {
        val now = 1_800_000_000_000L
        val newest = (now - 200L * 24 * 3600 * 1000) shl 16
        // A clock far ahead of everything held purges nothing newer than the newest stamp's window.
        assertEquals(tombstoneCutoff(newest shr 16), purgeCutoff(now, newest))
        assertEquals(tombstoneCutoff(now), purgeCutoff(now, now shl 16))
        assertNull(purgeCutoff(now, null))
    }
}
