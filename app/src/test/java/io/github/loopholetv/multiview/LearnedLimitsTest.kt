package io.github.loopholetv.multiview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class LearnedLimitsTest {
    @Test fun learnsPerHost() {
        val l = LearnedLimits()
        l.learn("one.example.test", 2, 3)
        assertEquals(2, l.valueFor("one.example.test", 3))
        assertNull(l.valueFor("two.example.test", 3))
    }

    @Test fun editingTheLimitClearsIt() {
        val l = LearnedLimits()
        l.learn("one.example.test", 2, 3)
        assertNull(l.valueFor("one.example.test", 4))
        // The entry is gone for good, not just hidden while the limit differs.
        assertNull(l.valueFor("one.example.test", 3))
    }

    @Test fun heldIsAtLeastOne() {
        val l = LearnedLimits()
        l.learn("one.example.test", 0, 2)
        assertEquals(1, l.valueFor("one.example.test", 2))
    }

    @Test fun survivesUntilCleared() {
        val l = LearnedLimits()
        l.learn("one.example.test", 1, 2)
        assertEquals(1, l.valueFor("one.example.test", 2))
        assertEquals(1, l.valueFor("one.example.test", 2))
        l.clear()
        assertNull(l.valueFor("one.example.test", 2))
    }

    @Test fun toStringHidesTheHost() {
        val l = LearnedLimits()
        l.learn("secret.example.test", 1, 2)
        assertFalse("secret" in l.toString())
    }
}
