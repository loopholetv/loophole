package io.github.loopholetv.data.profile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom

class ProfileIdTest {
    @Test fun mainAndSixteenHexAreAccepted() {
        assertEquals(ProfileId.MAIN, ProfileId.parse("main"))
        assertEquals("main", ProfileId.MAIN.value)
        assertEquals("0123456789abcdef", ProfileId.parse("0123456789abcdef")!!.value)
        assertNotNull(ProfileId.parse("ffffffffffffffff"))
    }

    @Test fun everythingElseIsRejected() {
        val bad = listOf(
            "", " ", "main ", " main", "Main", "MAIN",
            "0123456789abcde", "0123456789abcdef0", "0123456789ABCDEF", "0123456789abcdeg",
            "0123456789abcde'", "x'; DROP TABLE profiles; --", "'main'", "main'--",
            "0123456789abcdef\n", "01234567 89abcdef",
            // Arabic-Indic and full-width digits are digits to Char.isDigit, but never hex here.
            "٠١٢٣٤٥٦٧٨٩٠١٢٣٤٥",
            "０１２３４５６７８９ａｂｃｄｅｆ",
        )
        bad.forEach { assertNull("accepted: ${it.length} chars", ProfileId.parse(it)) }
    }

    @Test fun randomIdsAreValidAndDifferent() {
        val random = SecureRandom()
        val ids = (1..200).map { ProfileId.random(random) }
        ids.forEach {
            assertEquals(16, it.value.length)
            assertEquals(it, ProfileId.parse(it.value))
            assertNotEquals(ProfileId.MAIN, it)
        }
        assertEquals(200, ids.toSet().size)
        assertTrue(ids.all { id -> id.value.all { it in "0123456789abcdef" } })
    }

    @Test fun toStringNeverShowsTheDigits() {
        val id = ProfileId.parse("0123456789abcdef")!!
        assertEquals("profile", id.toString())
        assertFalse(id.toString().contains("0123"))
        assertEquals("main", ProfileId.MAIN.toString())
    }
}
