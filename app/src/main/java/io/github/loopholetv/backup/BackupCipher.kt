package io.github.loopholetv.backup

import io.github.loopholetv.data.parental.PinHasher
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.text.Normalizer
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The encrypted backup container: a fixed header, then the plain text in AES-256-GCM chunks, so
 * neither the plain text nor the ciphertext is ever held whole.
 *
 * Header (big-endian, [HEADER_BYTES] bytes): [MAGIC] (8), container version (1), KDF id (1),
 * iterations (4), salt (16), base nonce (12), chunk size (4). Then each chunk's ciphertext followed
 * by its 16-byte tag. Chunk `i` uses the base nonce with its last 8 bytes XOR `i` (a big-endian
 * u64), and its associated data is the whole header, `i` as a u64 and a final flag (one byte, 0 or
 * 1), so chunks can't be reordered, dropped, cut or added to. Every chunk but the last holds
 * exactly the chunk size of plain bytes; the last holds the rest, possibly none.
 *
 * The key is PBKDF2-HMAC-SHA256 of the NFC-normalised password ([PinHasher.pbkdf2], the same key on
 * every device).
 */
object BackupCipher {
    const val MAGIC = "LOOPHOLE"
    const val CONTAINER_VERSION = 1
    const val KDF_PBKDF2_SHA256 = 1
    const val CHUNK_BYTES = 1 shl 20
    const val ITERATIONS = 120_000

    /**
     * What a reader accepts; anything else is refused before a key is derived. The top keeps a crafted
     * header from stalling a slow TV for minutes before the password is even checked.
     */
    val ITERATION_RANGE = 100_000..1_000_000
    val CHUNK_RANGE = 1024..(8 shl 20)

    private const val SALT_BYTES = 16
    private const val NONCE_BYTES = 12
    private const val TAG_BYTES = 16
    private const val HEADER_BYTES = 46
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    private val magicBytes = MAGIC.toByteArray(Charsets.US_ASCII)

    /** Chunk 0 doesn't authenticate: the password is wrong (or the file's start is damaged). */
    class WrongPasswordException : GeneralSecurityException()

    /** A container version or key derivation this Loophole doesn't know: written by a newer one. */
    class NewerBackupException : IOException()

    /** Not a backup container, or one that is damaged, cut short or added to. */
    class DamagedBackupException : IOException()

    /** True when [head] starts with [MAGIC]. */
    fun isEncrypted(head: ByteArray): Boolean =
        head.size >= magicBytes.size && magicBytes.indices.all { head[it] == magicBytes[it] }

    /**
     * Encrypts everything written to the result onto [out], writing the header at once. A full
     * chunk is sealed and written as soon as the next byte arrives; closing seals the last chunk
     * (empty or full) as the final one and closes [out].
     */
    fun encrypting(
        out: OutputStream,
        password: String,
        random: SecureRandom = SecureRandom(),
        iterations: Int = ITERATIONS,
        chunkBytes: Int = CHUNK_BYTES,
    ): OutputStream {
        require(iterations in ITERATION_RANGE) { "Iterations out of range" }
        require(chunkBytes in CHUNK_RANGE) { "Chunk size out of range" }
        require(password.isNotEmpty()) { "No password" }
        val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
        val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        val header = ByteBuffer.allocate(HEADER_BYTES)
            .put(magicBytes)
            .put(CONTAINER_VERSION.toByte())
            .put(KDF_PBKDF2_SHA256.toByte())
            .putInt(iterations)
            .put(salt)
            .put(nonce)
            .putInt(chunkBytes)
            .array()
        val key = deriveKey(password, salt, iterations)
        out.write(header)
        return Encrypting(out, Chunks(key, header, nonce), chunkBytes)
    }

    /**
     * Reads the header from [input] and opens chunk 0 before returning, then decrypts lazily,
     * holding one chunk at a time. Closing the result closes [input].
     *
     * @throws WrongPasswordException when chunk 0 doesn't authenticate.
     * @throws NewerBackupException for a newer container version or an unknown key derivation.
     * @throws DamagedBackupException for anything else wrong with the header.
     * @throws IOException passed on from [input] when it fails.
     */
    fun decrypting(input: InputStream, password: String): InputStream {
        val header = ByteArray(HEADER_BYTES)
        if (readFully(input, header, 0, HEADER_BYTES) < HEADER_BYTES) throw DamagedBackupException()
        if (!isEncrypted(header)) throw DamagedBackupException()
        val h = ByteBuffer.wrap(header)
        val version = h.get(8).toInt() and 0xFF
        if (version > CONTAINER_VERSION) throw NewerBackupException()
        if (version < CONTAINER_VERSION) throw DamagedBackupException()
        if ((h.get(9).toInt() and 0xFF) != KDF_PBKDF2_SHA256) throw NewerBackupException()
        val iterations = h.getInt(10)
        val chunkBytes = h.getInt(42)
        // Checked before any key is derived, so a crafted header can't make the TV spin or allocate.
        if (iterations !in ITERATION_RANGE || chunkBytes !in CHUNK_RANGE) throw DamagedBackupException()
        // No backup is written under an empty password (and HMAC takes no empty key).
        if (password.isEmpty()) throw WrongPasswordException()
        val salt = header.copyOfRange(14, 14 + SALT_BYTES)
        val nonce = header.copyOfRange(30, 30 + NONCE_BYTES)
        val key = deriveKey(password, salt, iterations)
        val decrypting = Decrypting(input, Chunks(key, header, nonce), chunkBytes)
        try {
            decrypting.openFirst()
        } catch (e: Exception) {
            runCatching { input.close() }
            throw e
        }
        return decrypting
    }

    private fun deriveKey(password: String, salt: ByteArray, iterations: Int): SecretKeySpec {
        val bytes = Normalizer.normalize(password, Normalizer.Form.NFC).toByteArray(Charsets.UTF_8)
        val raw = PinHasher.pbkdf2(bytes, salt, iterations)
        bytes.fill(0)
        return SecretKeySpec(raw, "AES").also { raw.fill(0) }
    }

    /** Reads until [len] bytes or the end; returns how many were read. */
    private fun readFully(input: InputStream, b: ByteArray, off: Int, len: Int): Int {
        var n = 0
        while (n < len) {
            val r = input.read(b, off + n, len - n)
            if (r < 0) break
            n += r
        }
        return n
    }

    /** Seals and opens chunks under one key, header and base nonce. */
    private class Chunks(private val key: SecretKeySpec, private val header: ByteArray, private val baseNonce: ByteArray) {
        private val cipher = Cipher.getInstance(TRANSFORMATION)

        private fun init(mode: Int, index: Long, final: Boolean) {
            val nonce = baseNonce.copyOf()
            for (i in 0 until 8) {
                nonce[NONCE_BYTES - 1 - i] = (nonce[NONCE_BYTES - 1 - i].toInt() xor (index ushr (8 * i)).toInt()).toByte()
            }
            cipher.init(mode, key, GCMParameterSpec(TAG_BYTES * 8, nonce))
            cipher.updateAAD(header)
            cipher.updateAAD(ByteBuffer.allocate(9).putLong(index).put(if (final) 1 else 0).array())
        }

        /** Seals [len] plain bytes into [out] (which has room for the tag); returns the sealed length. */
        fun seal(index: Long, final: Boolean, plain: ByteArray, len: Int, out: ByteArray): Int {
            init(Cipher.ENCRYPT_MODE, index, final)
            return cipher.doFinal(plain, 0, len, out, 0)
        }

        /** Opens [len] sealed bytes into [out]; returns the plain length, or throws when they don't authenticate. */
        fun open(index: Long, final: Boolean, sealed: ByteArray, len: Int, out: ByteArray): Int {
            init(Cipher.DECRYPT_MODE, index, final)
            return cipher.doFinal(sealed, 0, len, out, 0)
        }
    }

    private class Encrypting(private val out: OutputStream, private val chunks: Chunks, chunkBytes: Int) : OutputStream() {
        private val plain = ByteArray(chunkBytes)
        private val sealed = ByteArray(chunkBytes + TAG_BYTES)
        private var filled = 0
        private var index = 0L
        private var closed = false

        /** A failed write leaves the stream unusable: closing then writes no final chunk. */
        private var failed = false

        override fun write(b: Int) {
            write(byteArrayOf(b.toByte()), 0, 1)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (closed || failed) throw IOException("Stream closed") // not UI text
            if (off < 0 || len < 0 || len > b.size - off) throw IndexOutOfBoundsException()
            var from = off
            var left = len
            while (left > 0) {
                // A full chunk is sealed only once more bytes arrive, so the last one can be marked final.
                if (filled == plain.size) seal(final = false)
                val n = minOf(left, plain.size - filled)
                System.arraycopy(b, from, plain, filled, n)
                filled += n
                from += n
                left -= n
            }
        }

        private fun seal(final: Boolean) {
            try {
                val n = chunks.seal(index, final, plain, filled, sealed)
                out.write(sealed, 0, n)
            } catch (e: Exception) {
                failed = true
                if (e is GeneralSecurityException) throw IOException("Backup encryption failed") else throw e // not UI text
            }
            index++
            filled = 0
        }

        override fun flush() = out.flush()

        override fun close() {
            if (closed) return
            closed = true
            try {
                if (!failed) seal(final = true)
            } finally {
                plain.fill(0)
                out.close()
            }
        }
    }

    private class Decrypting(private val input: InputStream, private val chunks: Chunks, chunkBytes: Int) : InputStream() {
        private val sealed = ByteArray(chunkBytes + TAG_BYTES)

        // Some providers (Conscrypt) size a decrypt's output without subtracting the tag.
        private val plain = ByteArray(chunkBytes + TAG_BYTES)
        private var position = 0
        private var limit = 0
        private var index = 0L
        private var finalSeen = false

        /** Why a chunk failed (damage, or the source failing): every later read fails the same way. */
        private var failure: IOException? = null

        /** A byte read past a full chunk to tell whether it was the last; -1 when none is held. */
        private var lookahead = -1

        fun openFirst() = nextChunk()

        private fun nextChunk() {
            failure?.let { throw it }
            try {
                readChunk()
            } catch (e: IOException) {
                failure = e
                throw e
            }
        }

        /** Reads and opens the next chunk; the first failing to authenticate means a wrong password. */
        private fun readChunk() {
            var n = 0
            if (lookahead >= 0) {
                sealed[0] = lookahead.toByte()
                lookahead = -1
                n = 1
            }
            n += readFully(input, sealed, n, sealed.size - n)
            val final = if (n < sealed.size) {
                true
            } else {
                lookahead = input.read()
                lookahead < 0
            }
            if (n < TAG_BYTES) throw DamagedBackupException()
            limit = try {
                chunks.open(index, final, sealed, n, plain)
            } catch (_: GeneralSecurityException) {
                if (index == 0L) throw WrongPasswordException()
                throw DamagedBackupException()
            }
            position = 0
            index++
            finalSeen = final
        }

        /** Makes plain bytes available; false at the end of the final chunk. */
        private fun fill(): Boolean {
            while (position == limit) {
                if (finalSeen) return false
                nextChunk()
            }
            return true
        }

        override fun read(): Int = if (fill()) plain[position++].toInt() and 0xFF else -1

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (off < 0 || len < 0 || len > b.size - off) throw IndexOutOfBoundsException()
            if (len == 0) return 0
            if (!fill()) return -1
            val n = minOf(len, limit - position)
            System.arraycopy(plain, position, b, off, n)
            position += n
            return n
        }

        override fun available(): Int = limit - position

        override fun close() {
            plain.fill(0)
            limit = 0
            position = 0
            finalSeen = true
            input.close()
        }
    }
}
