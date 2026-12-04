package io.github.loopholetv.link

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkFramesTest {
    private val frame = LinkFrames.FRAME_MAX
    private val sealedFrame = frame + 16
    private val groupKey = ByteArray(32) { (it * 3 + 1).toByte() }
    private val challenge = "0123456789abcdef0123456789abcdef"
    private val key = LinkFrames.deriveKey(groupKey, challenge)

    private fun bytes(n: Int) = ByteArray(n) { (it * 31 + 7).toByte() }

    private fun seal(plain: ByteArray, k: ByteArray = key, response: Boolean = false): ByteArray {
        val out = ByteArrayOutputStream()
        LinkFrames.seal(k, challenge, ByteArrayInputStream(plain), plain.size.toLong(), out, response)
        return out.toByteArray()
    }

    private class Opened(val ok: Boolean, val data: ByteArray)

    private fun open(
        sealed: ByteArray,
        k: ByteArray = key,
        response: Boolean = false,
        length: Long = sealed.size.toLong(),
        ch: String = challenge,
    ): Opened {
        val out = ByteArrayOutputStream()
        val ok = LinkFrames.open(k, ch, ByteArrayInputStream(sealed), length, out, response)
        return Opened(ok, out.toByteArray())
    }

    @Test fun roundTripsEmptyOneFrameAndManyFrames() {
        for (n in listOf(0, 1, 65_535, 65_536, 65_537, 1_048_576 + 3)) {
            val plain = bytes(n)
            val result = open(seal(plain))
            assertTrue("size $n", result.ok)
            assertArrayEquals("size $n", plain, result.data)
        }
    }

    @Test fun sealedLengthIsExact() {
        for (n in listOf(0, 1, 65_535, 65_536, 65_537, 131_072, 131_073, 1_048_579)) {
            assertEquals("size $n", LinkFrames.sealedLength(n.toLong()), seal(bytes(n)).size.toLong())
        }
        assertEquals(16L, LinkFrames.sealedLength(0))
        assertEquals(frame + 16L, LinkFrames.sealedLength(frame.toLong()))
        assertEquals(frame + 1L + 32, LinkFrames.sealedLength(frame + 1L))
    }

    @Test fun theSealedBodyIsNotThePlainBody() {
        val plain = "hello hello hello hello".toByteArray()
        val sealed = seal(plain)
        assertFalse(String(sealed, Charsets.ISO_8859_1).contains("hello"))
    }

    @Test fun wrongKeyFails() {
        val other = LinkFrames.deriveKey(ByteArray(32) { 9 }, challenge)
        val result = open(seal(bytes(100)), k = other)
        assertFalse(result.ok)
        assertEquals(0, result.data.size)
    }

    @Test fun wrongChallengeFails() {
        assertFalse(open(seal(bytes(100)), ch = "ffffffffffffffffffffffffffffffff").ok)
    }

    @Test fun derivedKeysDifferPerChallengeAndAreStable() {
        assertArrayEquals(key, LinkFrames.deriveKey(groupKey, challenge))
        assertFalse(key.contentEquals(LinkFrames.deriveKey(groupKey, "ffffffffffffffffffffffffffffffff")))
        assertEquals(32, key.size)
    }

    @Test fun flippedByteFails() {
        val sealed = seal(bytes(frame * 2 + 10))
        for (at in listOf(0, 100, sealedFrame, sealedFrame * 2 + 5, sealed.size - 1)) {
            val copy = sealed.copyOf()
            copy[at] = (copy[at].toInt() xor 1).toByte()
            assertFalse("byte $at", open(copy).ok)
        }
    }

    @Test fun droppedFrameFails() {
        val sealed = seal(bytes(frame * 3))
        val dropped = sealed.copyOfRange(sealedFrame, sealed.size)
        assertFalse(open(dropped).ok)
        val middle = sealed.copyOfRange(0, sealedFrame) + sealed.copyOfRange(sealedFrame * 2, sealed.size)
        assertFalse(open(middle).ok)
    }

    @Test fun reorderedFramesFail() {
        val sealed = seal(bytes(frame * 3))
        val swapped = sealed.copyOfRange(sealedFrame, sealedFrame * 2) +
            sealed.copyOfRange(0, sealedFrame) +
            sealed.copyOfRange(sealedFrame * 2, sealed.size)
        assertFalse(open(swapped).ok)
    }

    @Test fun truncatedAtFrameBoundaryFails() {
        val sealed = seal(bytes(frame * 3))
        val cut = sealed.copyOfRange(0, sealedFrame * 2)
        val result = open(cut)
        assertFalse(result.ok)
        // Nothing is released for a frame that could not be authenticated as the last one.
        assertTrue(result.data.size <= frame)
    }

    @Test fun truncatedMidFrameFails() {
        val sealed = seal(bytes(frame + 500))
        assertFalse(open(sealed.copyOf(sealed.size - 3)).ok)
        assertFalse(open(ByteArray(0)).ok)
        assertFalse(open(ByteArray(10)).ok)
    }

    @Test fun extraBytesAfterFinalFail() {
        for (n in listOf(5, frame, frame + 5)) {
            val sealed = seal(bytes(n))
            val extra = sealed + ByteArray(7)
            assertFalse("declared as read, size $n", open(extra).ok)
            assertFalse("declared as sent, size $n", open(extra, length = sealed.size.toLong()).ok)
        }
    }

    @Test fun aWrongDeclaredLengthFails() {
        val sealed = seal(bytes(50))
        assertFalse(open(sealed, length = sealed.size + 1L).ok)
        assertFalse(open(sealed, length = sealed.size - 1L).ok)
    }

    @Test fun openWritesNothingBeforeAuthenticating() {
        val plain = bytes(frame * 2 + 5)
        val sealed = seal(plain)
        val lastFrame = sealed.copyOf()
        lastFrame[lastFrame.size - 1] = (lastFrame[lastFrame.size - 1].toInt() xor 1).toByte()
        val late = open(lastFrame)
        assertFalse(late.ok)
        assertArrayEquals(plain.copyOf(frame * 2), late.data)

        val firstFrame = sealed.copyOf()
        firstFrame[10] = (firstFrame[10].toInt() xor 1).toByte()
        val early = open(firstFrame)
        assertFalse(early.ok)
        assertEquals(0, early.data.size)
    }

    @Test fun aResponseDoesNotOpenAsARequest() {
        val plain = bytes(40)
        assertFalse(open(seal(plain, response = true)).ok)
        assertFalse(open(seal(plain), response = true).ok)
        assertArrayEquals(plain, open(seal(plain, response = true), response = true).data)
    }

    @Test fun theStreamingSealerMatchesTheLengthFormula() {
        for (n in listOf(0, 1, frame, frame + 1, frame * 2 + 9)) {
            val plain = bytes(n)
            val out = ByteArrayOutputStream()
            LinkFrames.sealer(key, challenge, out, response = true).use { s ->
                // Written in odd pieces, as a handler would.
                var at = 0
                while (at < plain.size) {
                    val take = minOf(7_001, plain.size - at)
                    s.write(plain, at, take)
                    at += take
                }
            }
            val sealed = out.toByteArray()
            assertEquals(LinkFrames.sealedLength(n.toLong()), sealed.size.toLong())
            val read = LinkFrames.opener(key, challenge, ByteArrayInputStream(sealed), response = true).readBytes()
            assertArrayEquals(plain, read)
        }
    }

    @Test fun theOpeningStreamThrowsOnAFailedFrame() {
        val sealed = seal(bytes(frame + 3))
        sealed[sealed.size - 1] = (sealed[sealed.size - 1].toInt() xor 1).toByte()
        val stream = LinkFrames.opener(key, challenge, ByteArrayInputStream(sealed), response = false)
        val failure = runCatching { stream.readBytes() }.exceptionOrNull()
        assertTrue(failure is java.io.IOException)
        assertNotEquals(true, failure?.message?.contains(challenge))
    }

    @Test fun aResponseStatusIsSealedWithTheBody() {
        val plain = bytes(40)
        val out = ByteArrayOutputStream()
        LinkFrames.seal(key, challenge, ByteArrayInputStream(plain), plain.size.toLong(), out, response = true, status = 200)
        val sealed = out.toByteArray()
        fun opens(status: Int) = ByteArrayOutputStream().let {
            LinkFrames.open(key, challenge, ByteArrayInputStream(sealed), sealed.size.toLong(), it, response = true, status = status)
        }
        assertTrue(opens(200))
        assertFalse(opens(404))
        assertFalse(opens(0))
    }
}
