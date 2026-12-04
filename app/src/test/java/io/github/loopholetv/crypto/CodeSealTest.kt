package io.github.loopholetv.crypto

import java.security.SecureRandom
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CodeSealTest {
    private val plain = "a secret that travels under a four digit code".toByteArray()
    private val aad = "loophole-test|one".toByteArray()

    @Test fun roundTrips() {
        val sealed = CodeSeal.seal(plain, "4821", aad)
        assertEquals(16 + 12 + plain.size + 16, sealed.size)
        assertArrayEquals(plain, CodeSeal.open(sealed, "4821", aad))
    }

    @Test fun wrongCodeReturnsNull() {
        val sealed = CodeSeal.seal(plain, "4821", aad)
        assertNull(CodeSeal.open(sealed, "4822", aad))
        assertNull("not four digits", CodeSeal.open(sealed, "48x1", aad))
        assertNull("too short", CodeSeal.open(sealed, "482", aad))
    }

    @Test fun tamperedFails() {
        val sealed = CodeSeal.seal(plain, "4821", aad)
        for (i in listOf(0, 20, sealed.size - 1)) {
            val bad = sealed.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }
            assertNull("byte $i", CodeSeal.open(bad, "4821", aad))
        }
        assertNull(CodeSeal.open(sealed.copyOf(10), "4821", aad))
        assertNull(CodeSeal.open(ByteArray(0), "4821", aad))
    }

    @Test fun aadMismatchFails() {
        val sealed = CodeSeal.seal(plain, "4821", aad)
        assertNull(CodeSeal.open(sealed, "4821", "loophole-test|two".toByteArray()))
        assertNull(CodeSeal.open(sealed, "4821", ByteArray(0)))
    }

    @Test fun saltsDiffer() {
        val a = CodeSeal.seal(plain, "1234", aad)
        val b = CodeSeal.seal(plain, "1234", aad)
        assertFalse(a.contentEquals(b))
        assertFalse("the salt differs", a.copyOfRange(0, 16).contentEquals(b.copyOfRange(0, 16)))
    }

    @Test fun codesAreFourDigits() {
        val random = SecureRandom()
        assertEquals(4, CodeSeal.CODE_LENGTH)
        repeat(2000) { assertTrue(CodeSeal.newCode(random).matches(Regex("[0-9]{4}"))) }
    }

    @Test fun aMalformedCodeCannotSeal() {
        assertThrows(IllegalArgumentException::class.java) { CodeSeal.seal(plain, "123", aad) }
        assertThrows(IllegalArgumentException::class.java) { CodeSeal.seal(plain, "12a4", aad) }
    }
}
