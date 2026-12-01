package io.github.loopholetv.ui.common

import org.junit.Assert.assertEquals
import org.junit.Test

class ChannelMarksTest {
    private val logo = "http://x/logo.png"

    @Test fun badgeRules() {
        assertEquals(Badge.Logo(logo), badgeFor(logo, 101, showLogos = true, showNumbers = true))
        assertEquals(Badge.Number(101), badgeFor(null, 101, showLogos = true, showNumbers = true))
        assertEquals(Badge.Number(101), badgeFor(logo, 101, showLogos = false, showNumbers = true))
        assertEquals(Badge.Number(101), badgeFor(null, 101, showLogos = false, showNumbers = true))
        assertEquals(Badge.Logo(logo), badgeFor(logo, 101, showLogos = true, showNumbers = false))
        assertEquals(Badge.None, badgeFor(null, 101, showLogos = true, showNumbers = false))
        assertEquals(Badge.None, badgeFor(logo, 101, showLogos = false, showNumbers = false))
        assertEquals(Badge.None, badgeFor(null, 101, showLogos = false, showNumbers = false))
    }

    @Test fun numberedNameRules() {
        assertEquals("101  BBC One", numberedName(101, "BBC One", showNumber = true))
        assertEquals("BBC One", numberedName(101, "BBC One", showNumber = false))
    }
}
