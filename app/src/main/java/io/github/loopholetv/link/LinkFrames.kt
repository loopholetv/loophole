package io.github.loopholetv.link

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PushbackInputStream
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** A sealed body that does not authenticate: altered, cut short, reordered, padded or under another key. */
class LinkFrameException : IOException("sealed body rejected") // not UI text

/**
 * Bodies between linked TVs, sealed in frames so a body of any size can be streamed without being
 * held or hashed whole.
 *
 * The plain body is cut into frames of [FRAME_MAX] bytes; the last one carries what is left (1 to
 * [FRAME_MAX] bytes, or none for an empty body). Each frame is AES-256-GCM with a 12-byte nonce (a
 * direction byte, three zero bytes, the 8-byte frame counter) and additional data made of an "r"
 * and the HTTP status (responses only), the exchange id, the counter and a flag that is 1 on the last frame, so
 * a frame dropped, repeated, moved, cut off or added after the end fails to authenticate. Requests
 * and responses of one exchange share a challenge and a key, and have separate counters.
 *
 * [sealedLength] gives the exact size of a sealed body from its plain size, so a signature can cover
 * it before any byte is sent.
 */
object LinkFrames {
    const val FRAME_MAX = 64 * 1024
    private const val TAG_BYTES = 16
    private const val TAG_BITS = TAG_BYTES * 8
    private const val NONCE_BYTES = 12
    private const val KEY_BYTES = 32
    private const val HMAC = "HmacSHA256"
    private const val FRAMES_INFO = "loophole-link-frames"

    /** The key for one exchange: HKDF-SHA256 of the group key, salted with the exchange's [challenge]. */
    fun deriveKey(groupKey: ByteArray, challenge: String): ByteArray =
        hkdf(groupKey, challenge.toByteArray(Charsets.UTF_8), FRAMES_INFO)

    /** HKDF-SHA256 (RFC 5869) for one 32-byte output block. */
    internal fun hkdf(ikm: ByteArray, salt: ByteArray, info: String): ByteArray {
        require(salt.isNotEmpty())
        val extract = Mac.getInstance(HMAC).apply { init(SecretKeySpec(salt, HMAC)) }
        val prk = extract.doFinal(ikm)
        val expand = Mac.getInstance(HMAC).apply { init(SecretKeySpec(prk, HMAC)) }
        expand.update(info.toByteArray(Charsets.UTF_8))
        expand.update(1.toByte())
        return expand.doFinal()
    }

    /** The size of the sealed form of a plain body of [plainLength] bytes. */
    fun sealedLength(plainLength: Long): Long {
        require(plainLength >= 0)
        val frames = maxOf(1L, (plainLength + FRAME_MAX - 1) / FRAME_MAX)
        return plainLength + frames * TAG_BYTES
    }

    /**
     * Seals exactly [plainLength] bytes of [plain] into [out]. Throws [EOFException] when [plain]
     * ends early. [response] picks the response's counter space.
     */
    fun seal(key: ByteArray, challenge: String, plain: InputStream, plainLength: Long, out: OutputStream, response: Boolean = false, status: Int = 0) {
        val sealer = sealer(key, challenge, out, response, status)
        val chunk = ByteArray(FRAME_MAX)
        var left = plainLength
        while (left > 0) {
            val n = plain.read(chunk, 0, minOf(chunk.size.toLong(), left).toInt())
            if (n < 0) throw EOFException()
            sealer.write(chunk, 0, n)
            left -= n
        }
        sealer.close()
    }

    /**
     * Opens [sealedLength] bytes of [sealed] into [out], giving each frame to [out] only once it
     * has authenticated. False for anything that is not exactly one well-formed sealed body of
     * that length under [key] and [challenge]: a wrong key, an altered, missing, repeated or moved
     * frame, a cut-off body, bytes after the end, or a read that fails.
     */
    fun open(key: ByteArray, challenge: String, sealed: InputStream, sealedLength: Long, out: OutputStream, response: Boolean = false, status: Int = 0): Boolean {
        if (sealedLength < TAG_BYTES) return false
        val bounded = BoundedInput(sealed, sealedLength)
        val reader = opener(key, challenge, bounded, response, status)
        try {
            val chunk = ByteArray(FRAME_MAX)
            while (true) {
                val n = reader.read(chunk)
                if (n < 0) break
                out.write(chunk, 0, n)
            }
            return bounded.consumed == sealedLength && sealed.read() < 0
        } catch (_: IOException) {
            return false
        }
    }

    /** An output stream that seals what is written to it into [out]; [OutputStream.close] writes the last frame and leaves [out] open. */
    fun sealer(key: ByteArray, challenge: String, out: OutputStream, response: Boolean = false, status: Int = 0): OutputStream =
        FrameSealer(key, challenge, out, response, status)

    /** An input stream of the plain bytes of [sealed], each frame released once it authenticates; reading fails with [LinkFrameException]. */
    fun opener(key: ByteArray, challenge: String, sealed: InputStream, response: Boolean = false, status: Int = 0): InputStream =
        FrameOpener(key, challenge, sealed, response, status)

    private fun cipher(mode: Int, key: ByteArray, challenge: ByteArray, counter: Long, last: Boolean, response: Boolean, status: Int): Cipher {
        val nonce = ByteArray(NONCE_BYTES)
        nonce[0] = if (response) 1 else 0
        for (i in 0 until 8) nonce[NONCE_BYTES - 1 - i] = (counter ushr (8 * i)).toByte()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        if (response) {
            cipher.updateAAD(byteArrayOf('r'.code.toByte()))
            cipher.updateAAD(ByteArray(4) { (status ushr (8 * (3 - it))).toByte() })
        }
        cipher.updateAAD(challenge)
        val counterBytes = ByteArray(8) { (counter ushr (8 * (7 - it))).toByte() }
        cipher.updateAAD(counterBytes)
        cipher.updateAAD(byteArrayOf(if (last) 1 else 0))
        return cipher
    }

    private class FrameSealer(
        key: ByteArray,
        challenge: String,
        private val out: OutputStream,
        private val response: Boolean,
        private val status: Int,
    ) : OutputStream() {
        private val key = key.copyOf()
        private val challenge = challenge.toByteArray(Charsets.UTF_8)
        private val buffer = ByteArray(FRAME_MAX)
        private var filled = 0
        private var counter = 0L
        private var closed = false

        init {
            require(key.size == KEY_BYTES)
        }

        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            check(!closed) { "closed" }
            var at = off
            var left = len
            while (left > 0) {
                // A full frame waits until more data shows it is not the last.
                if (filled == FRAME_MAX) emit(last = false)
                val n = minOf(left, FRAME_MAX - filled)
                System.arraycopy(b, at, buffer, filled, n)
                filled += n
                at += n
                left -= n
            }
        }

        override fun flush() = out.flush()

        override fun close() {
            if (closed) return
            closed = true
            emit(last = true)
            out.flush()
        }

        private fun emit(last: Boolean) {
            val sealed = cipher(Cipher.ENCRYPT_MODE, key, challenge, counter, last, response, status).doFinal(buffer, 0, filled)
            out.write(sealed)
            counter++
            filled = 0
        }
    }

    private class FrameOpener(
        key: ByteArray,
        challenge: String,
        sealed: InputStream,
        private val response: Boolean,
        private val status: Int,
    ) : InputStream() {
        private val key = key.copyOf()
        private val challenge = challenge.toByteArray(Charsets.UTF_8)
        private val input = PushbackInputStream(sealed, 1)
        private val frame = ByteArray(FRAME_MAX + TAG_BYTES)
        private var plain = ByteArray(0)
        private var at = 0
        private var counter = 0L
        private var done = false

        init {
            require(key.size == KEY_BYTES)
        }

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (off < 0 || len < 0 || len > b.size - off) throw IndexOutOfBoundsException()
            if (len == 0) return 0
            while (at >= plain.size) {
                if (done) return -1
                nextFrame()
            }
            val n = minOf(len, plain.size - at)
            System.arraycopy(plain, at, b, off, n)
            at += n
            return n
        }

        private fun nextFrame() {
            var n = 0
            while (n < frame.size) {
                val r = input.read(frame, n, frame.size - n)
                if (r < 0) break
                n += r
            }
            if (n < TAG_BYTES) throw LinkFrameException()
            // A full-size frame is the last one only when nothing follows it.
            var last = true
            if (n == frame.size) {
                val next = input.read()
                if (next >= 0) {
                    input.unread(next)
                    last = false
                }
            }
            plain = try {
                cipher(Cipher.DECRYPT_MODE, key, challenge, counter, last, response, status).doFinal(frame, 0, n)
            } catch (_: AEADBadTagException) {
                throw LinkFrameException()
            } catch (_: javax.crypto.BadPaddingException) {
                throw LinkFrameException()
            } catch (_: javax.crypto.IllegalBlockSizeException) {
                throw LinkFrameException()
            }
            at = 0
            counter++
            if (last) done = true
        }
    }

    /** Reads at most [limit] bytes of [source] and counts them. */
    private class BoundedInput(private val source: InputStream, private val limit: Long) : InputStream() {
        var consumed = 0L
            private set

        override fun read(): Int {
            if (consumed >= limit) return -1
            val b = source.read()
            if (b >= 0) consumed++
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (consumed >= limit) return -1
            val n = source.read(b, off, minOf(len.toLong(), limit - consumed).toInt())
            if (n > 0) consumed += n
            return n
        }
    }
}

/** An output stream that drops what it is given. */
internal object DiscardOutput : OutputStream() {
    override fun write(b: Int) = Unit
    override fun write(b: ByteArray, off: Int, len: Int) = Unit
}
