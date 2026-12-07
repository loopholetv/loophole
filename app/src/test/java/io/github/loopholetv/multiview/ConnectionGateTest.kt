package io.github.loopholetv.multiview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionGateTest {
    @Test fun grantedOnlyWhileRecordingsPlusTilesAreBelowTheLimit() {
        for (limit in 1..4) {
            for (recordings in 0..limit) {
                for (tiles in 0..limit) {
                    val r = ConnectionGate.decide(limit, null, recordings, tiles, limitIsDefault = false)
                    if (recordings + tiles < limit) {
                        assertEquals("$limit/$recordings/$tiles", GateResult.Granted, r)
                    } else {
                        assertTrue("$limit/$recordings/$tiles", r is GateResult.AtLimit)
                    }
                }
            }
        }
    }

    @Test fun learnedLimitBelowTheLimitWins() {
        assertEquals(GateResult.Granted, ConnectionGate.decide(3, 2, 0, 1, false))
        val r = ConnectionGate.decide(3, 2, 0, 2, false) as GateResult.AtLimit
        assertEquals(2, r.limit)
        assertTrue(r.learned)
    }

    @Test fun learnedLimitAboveTheLimitIsIgnored() {
        assertEquals(GateResult.Granted, ConnectionGate.decide(2, 5, 0, 1, false))
        val r = ConnectionGate.decide(2, 5, 1, 1, false) as GateResult.AtLimit
        assertEquals(2, r.limit)
        assertEquals(false, r.learned)
    }

    @Test fun atLimitReportsWhoHoldsIt() {
        val r = ConnectionGate.decide(2, null, 1, 1, limitIsDefault = true)
        assertEquals(GateResult.AtLimit(limit = 2, byRecordings = 1, byTiles = 1, learned = false, limitIsDefault = true), r)
    }

    @Test fun severalHostsAreCountedSeparately() {
        val held = mapOf("a" to (1 to 0), "b" to (0 to 0))
        val results = held.mapValues { (_, h) -> ConnectionGate.decide(1, null, h.first, h.second, false) }
        assertTrue(results.getValue("a") is GateResult.AtLimit)
        assertEquals(GateResult.Granted, results.getValue("b"))
    }
}
