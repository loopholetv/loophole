package io.github.loopholetv.backup

import io.github.loopholetv.data.parental.PinHasher
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import kotlin.random.Random

class BackupCipherTest {
    private val chunk = 1024
    private val sealed = chunk + 16
    private val header = 46

    private fun encrypt(plain: ByteArray, password: String = "correct horse", iterations: Int = 100_000): ByteArray {
        val sink = ByteArrayOutputStream()
        BackupCipher.encrypting(sink, password, SecureRandom(), iterations, chunk).use { it.write(plain) }
        return sink.toByteArray()
    }

    private fun decrypt(file: ByteArray, password: String = "correct horse"): ByteArray =
        BackupCipher.decrypting(file.inputStream(), password).use { it.readBytes() }

    private fun plain(size: Int) = Random(size).nextBytes(size)

    /** The file's chunks (header removed), each with its tag. */
    private fun chunks(file: ByteArray): List<ByteArray> =
        file.copyOfRange(header, file.size).toList().chunked(sealed).map { it.toByteArray() }

    private fun join(head: ByteArray, parts: List<ByteArray>) = parts.fold(head) { acc, p -> acc + p }

    @Test
    fun roundTripsAcrossChunkSizes() {
        for (size in listOf(0, 1, 1024, 1025, 5000)) {
            val p = plain(size)
            val file = encrypt(p)
            assertTrue(BackupCipher.isEncrypted(file))
            // Every chunk but the last is full; the last carries the rest (none for an empty input).
            val lastPlain = if (size == 0) 0 else (size - 1) % chunk + 1
            val chunkCount = if (size == 0) 1 else (size + chunk - 1) / chunk
            assertEquals("size $size", header + (chunkCount - 1) * sealed + lastPlain + 16, file.size)
            assertArrayEquals("size $size", p, decrypt(file))
        }
    }

    @Test
    fun wrongPasswordFailsOnFirstChunk() {
        val file = encrypt(plain(5000))
        assertThrows(BackupCipher.WrongPasswordException::class.java) {
            BackupCipher.decrypting(file.inputStream(), "wrong horse")
        }
    }

    @Test
    fun droppedLastChunkRefused() {
        val file = encrypt(plain(5000))
        val parts = chunks(file)
        val cut = join(file.copyOf(header), parts.dropLast(1))
        assertThrows(IOException::class.java) { decrypt(cut) }
        // A file that ends exactly on a chunk boundary has a full final chunk: dropping it is refused too.
        val exact = encrypt(plain(3 * chunk))
        val exactCut = join(exact.copyOf(header), chunks(exact).dropLast(1))
        assertThrows(IOException::class.java) { decrypt(exactCut) }
    }

    @Test
    fun reorderedChunksRefused() {
        val file = encrypt(plain(5000))
        val parts = chunks(file).toMutableList()
        val swapped = parts.toMutableList().also { it[1] = parts[2]; it[2] = parts[1] }
        assertThrows(IOException::class.java) { decrypt(join(file.copyOf(header), swapped)) }
    }

    @Test
    fun truncatedMidChunkRefused() {
        val file = encrypt(plain(5000))
        for (cut in listOf(header + sealed + 500, header + 2 * sealed + 10, file.size - 1, header + sealed + 3)) {
            assertThrows("cut $cut", IOException::class.java) { decrypt(file.copyOf(cut)) }
        }
    }

    @Test
    fun extraBytesAfterFinalRefused() {
        val file = encrypt(plain(5000))
        assertThrows(IOException::class.java) { decrypt(file + byteArrayOf(0)) }
        // A full final chunk followed by one more byte is no longer final, so it doesn't authenticate.
        val exact = encrypt(plain(2 * chunk))
        assertThrows(IOException::class.java) { decrypt(exact + byteArrayOf(0)) }
    }

    @Test
    fun newerContainerVersionIsNewer() {
        val file = encrypt(plain(10))
        val newer = file.copyOf().also { it[8] = 2 }
        assertThrows(BackupCipher.NewerBackupException::class.java) { BackupCipher.decrypting(newer.inputStream(), "correct horse") }
        val otherKdf = file.copyOf().also { it[9] = 2 }
        assertThrows(BackupCipher.NewerBackupException::class.java) { BackupCipher.decrypting(otherKdf.inputStream(), "correct horse") }
        // Version 0 was never written: a bad header, not a newer one.
        val zero = file.copyOf().also { it[8] = 0 }
        val e = assertThrows(IOException::class.java) { BackupCipher.decrypting(zero.inputStream(), "correct horse") }
        assertFalse(e is BackupCipher.NewerBackupException)
    }

    @Test
    fun outOfRangeIterationsRefused() {
        val file = encrypt(plain(10))
        for (iterations in listOf(99_999, 1_000_001, 10_000_000, Int.MAX_VALUE, -1, 0)) {
            val crafted = file.copyOf().also { ByteBuffer.wrap(it).putInt(10, iterations) }
            val started = System.nanoTime()
            val e = assertThrows("iterations $iterations", IOException::class.java) {
                BackupCipher.decrypting(crafted.inputStream(), "correct horse")
            }
            assertTrue(e is BackupCipher.DamagedBackupException)
            // Turned away before any key is derived.
            assertTrue((System.nanoTime() - started) < 2_000_000_000L)
        }
        for (size in listOf(1023, (8 shl 20) + 1, 0, -1)) {
            val crafted = file.copyOf().also { ByteBuffer.wrap(it).putInt(42, size) }
            assertThrows("chunk $size", IOException::class.java) { BackupCipher.decrypting(crafted.inputStream(), "correct horse") }
        }
        // Bad magic, and a header cut short.
        assertThrows(IOException::class.java) { BackupCipher.decrypting(file.copyOf().also { it[0] = 'X'.code.toByte() }.inputStream(), "correct horse") }
        assertThrows(IOException::class.java) { BackupCipher.decrypting(file.copyOf(45).inputStream(), "correct horse") }
        // The writer refuses them too.
        assertThrows(IllegalArgumentException::class.java) {
            BackupCipher.encrypting(ByteArrayOutputStream(), "correct horse", SecureRandom(), 99_999, chunk)
        }
        assertThrows(IllegalArgumentException::class.java) {
            BackupCipher.encrypting(ByteArrayOutputStream(), "correct horse", SecureRandom(), 100_000, 1023)
        }
    }

    @Test
    fun damageIsToldApartFromAFailingSource() {
        val file = encrypt(plain(5000))
        // Damage of every kind is a DamagedBackupException.
        val damaged = listOf(
            file.copyOf(45),
            file.copyOf(header + sealed + 500),
            file + byteArrayOf(0),
            file.copyOf().also { it[header + sealed + 3] = (it[header + sealed + 3].toInt() xor 1).toByte() },
        )
        for (bytes in damaged) {
            assertThrows(BackupCipher.DamagedBackupException::class.java) { decrypt(bytes) }
        }
        // The source itself failing is passed on as it is.
        val failing = object : InputStream() {
            private val inner = file.inputStream()
            private var given = 0

            override fun read(): Int = if (given++ >= header + sealed + 100) throw IOException("gone") else inner.read()
        }
        val e = assertThrows(IOException::class.java) { BackupCipher.decrypting(failing, "correct horse").use { it.readBytes() } }
        assertFalse(e is BackupCipher.DamagedBackupException)
        assertEquals("gone", e.message)
    }

    @Test
    fun headerLayoutIsAsDocumented() {
        val fixed = object : SecureRandom() {
            override fun nextBytes(bytes: ByteArray) = bytes.fill(7)
        }
        val sink = ByteArrayOutputStream()
        BackupCipher.encrypting(sink, "correct horse", fixed, 100_000, chunk).close()
        val h = ByteBuffer.wrap(sink.toByteArray())
        assertEquals("LOOPHOLE", String(sink.toByteArray(), 0, 8, Charsets.US_ASCII))
        assertEquals(1, h.get(8).toInt())
        assertEquals(1, h.get(9).toInt())
        assertEquals(100_000, h.getInt(10))
        assertArrayEquals(ByteArray(16) { 7 }, sink.toByteArray().copyOfRange(14, 30))
        assertArrayEquals(ByteArray(12) { 7 }, sink.toByteArray().copyOfRange(30, 42))
        assertEquals(chunk, h.getInt(42))
        assertEquals(header + 16, sink.size())
    }

    @Test
    fun chunksReachTheSinkBeforeClose() {
        val sink = ByteArrayOutputStream()
        val out = BackupCipher.encrypting(sink, "correct horse", SecureRandom(), 100_000, chunk)
        assertEquals(header, sink.size())
        out.write(plain(3 * chunk + 1))
        assertTrue("sink holds ${sink.size()}", sink.size() >= header + 3 * sealed)
        out.close()
    }

    @Test
    fun decryptReadsAtMostTwoChunksAhead() {
        val file = encrypt(plain(10 * chunk))
        val source = CountingInput(file.inputStream())
        val input = BackupCipher.decrypting(source, "correct horse")
        input.read()
        assertTrue("source gave ${source.count}", source.count <= header + 2 * sealed + 1)
        input.close()
    }

    @Test
    fun passwordIsNormalised() {
        val p = plain(2000)
        val file = encrypt(p, password = "café")
        assertArrayEquals(p, decrypt(file, password = "café"))
    }

    @Test
    fun pbkdf2MatchesKnownVector() {
        val key = PinHasher.pbkdf2("password".toByteArray(), "salt".toByteArray(), 4096)
        assertEquals("c5e478d59288c841aa530db6845c4c8d962893a001ce4e11a4963873aa98134a", key.toByteString().hex())
    }

    private class CountingInput(input: InputStream) : FilterInputStream(input) {
        var count = 0L

        override fun read(): Int = super.read().also { if (it >= 0) count++ }

        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) count += it }
    }
}
