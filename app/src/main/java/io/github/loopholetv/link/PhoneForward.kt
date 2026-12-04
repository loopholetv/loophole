package io.github.loopholetv.link

import com.squareup.moshi.JsonReader
import com.squareup.moshi.JsonWriter
import io.github.loopholetv.cast.CastPeer
import io.github.loopholetv.cast.net.HttpRequest
import io.github.loopholetv.cast.net.HttpResponse
import io.github.loopholetv.phone.PhoneForwarder
import io.github.loopholetv.phone.PhoneServer
import io.github.loopholetv.phone.forwardedRestAllowed
import io.github.loopholetv.phone.sha256Hex
import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.SequenceInputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import okio.Buffer

/** What a forwarded request's reply came to once [PhoneForward] had read it. */
internal enum class Relayed { DONE, REJECTED, EXPIRED }

/** One signed, sealed request to a linked TV; [LinkClient.call] with the method fixed. */
internal fun interface ForwardCall {
    suspend fun call(
        peer: CastPeer,
        path: String,
        body: InputStream,
        bodyLength: Long,
        read: suspend (code: Int, body: InputStream) -> Relayed,
    ): Relayed?
}

/**
 * A phone paired with this TV using another linked TV. [forward] sends the phone's request to that
 * TV over the signed link, and [install] makes this TV answer such requests from the others.
 *
 * Which TV: only a member of this TV's group that is in [peers] announcing the same group. The phone
 * names it by id and never gives an address. Nothing about the request travels in the link's URL or
 * headers: its method, path, query, content type, length and the phone's session id (the hash of its
 * cookie token, never the token) are the first block of the sealed body, followed by the phone's
 * body, streamed in frames and never held whole. The reply is sealed the same way: a block with the
 * phone-facing status, content type and length, then the body. Link-level refusals are only
 * hints and are all answered as unreachable. The whole exchange has [deadlineMs]. Nothing here logs.
 */
internal class PhoneForward(
    private val peers: () -> List<CastPeer>,
    private val group: () -> LinkGroup?,
    private val self: () -> String?,
    private val call: ForwardCall,
    private val clock: () -> Long = System::currentTimeMillis,
    private val deadlineMs: Long = DEADLINE_MS,
) : PhoneForwarder {
    /** Makes [phone] forward `/api/tv/` requests, and [host] serve the ones other TVs forward here. */
    fun install(phone: PhoneServer, host: LinkHost) {
        phone.forwarder = this
        host.signed("POST", PATH, MAX_PLAIN_REQUEST, deadlineMs) { req, res -> serve(phone, req, res) }
    }

    override suspend fun forward(tvId: String, rest: String, req: HttpRequest, res: HttpResponse, tokenHash: String) {
        val peer = when (val found = resolve(tvId)) {
            Resolved.Unknown -> return fail(req, res, 404, "unknown_tv")
            Resolved.Offline -> return fail(req, res, 502, "unreachable")
            is Resolved.Found -> found.peer
        }
        val head = RequestHead(req.method, rest, req.query, req.headers["content-type"], req.bodyLength, targetSession(tokenHash, peer.id)).encode()
            ?: return fail(req, res, 400, "bad_request")
        val deadline = clock() + deadlineMs
        val timedOut = AtomicBoolean(false)
        val body = SequenceInputStream(
            ByteArrayInputStream(head),
            DeadlineInput(req.body, timedOut) { clock() > deadline },
        )
        val started = AtomicBoolean(false)
        val outcome = try {
            withTimeout(deadlineMs) {
                call.call(peer, PATH, body, head.size + req.bodyLength) { code, reply ->
                    relay(code, reply, res, started, timedOut) { clock() > deadline }
                }
            }
        } catch (_: TimeoutCancellationException) {
            timedOut.set(true)
            null
        }
        if (started.get()) {
            // The phone has part of an answer: all that is left is to cut the connection if it was not complete.
            if (outcome != Relayed.DONE) throw IOException()
            return
        }
        when {
            outcome == Relayed.EXPIRED || timedOut.get() -> res.sendCode(408, "timeout")
            else -> res.sendCode(502, "unreachable")
        }
    }

    /** The phone's session id as [tvId] keeps it: different on every TV, so one TV's id is no use on another. */
    private fun targetSession(tokenHash: String, tvId: String): String = sha256Hex("$tokenHash:$tvId")

    private sealed interface Resolved {
        data object Unknown : Resolved
        data object Offline : Resolved
        class Found(val peer: CastPeer) : Resolved
    }

    /** A TV of this group that is on the network now and announces the group; the phone's text is only compared, never used as an address. */
    private fun resolve(tvId: String): Resolved {
        val held = group() ?: return Resolved.Unknown
        if (tvId == self()) return Resolved.Unknown
        val tag = groupTag(held.id)
        val member = held.tvs.isEmpty() || held.tvs.any { it.id == tvId }
        peers().firstOrNull { it.id == tvId && it.grp == tag && member }?.let { return Resolved.Found(it) }
        return if (held.tvs.any { it.id == tvId }) Resolved.Offline else Resolved.Unknown
    }

    private fun fail(req: HttpRequest, res: HttpResponse, code: Int, error: String) {
        // A browser only reads the answer once its upload is sent.
        discard(req)
        res.sendCode(code, error)
    }

    private fun discard(req: HttpRequest) {
        if (req.bodyLength == 0L) return
        val buf = ByteArray(16 * 1024)
        try {
            while (req.body.read(buf) >= 0) Unit
        } catch (_: IOException) {
            // Gone or too slow.
        }
    }

    /** Copies the target's answer to the phone as it arrives. */
    private fun relay(
        code: Int,
        reply: InputStream,
        res: HttpResponse,
        started: AtomicBoolean,
        timedOut: AtomicBoolean,
        expired: () -> Boolean,
    ): Relayed {
        if (code != 200) return Relayed.REJECTED
        val head = readBlock(reply, MAX_REPLY_HEAD)?.let(ReplyHead::decode) ?: return Relayed.REJECTED
        if (expired()) {
            timedOut.set(true)
            return Relayed.EXPIRED
        }
        try {
            res.start(head.status, head.contentType?.let(::allowedType), head.length, head.disposition?.let { mapOf("Content-Disposition" to it) } ?: emptyMap())
        } catch (_: IllegalArgumentException) {
            return Relayed.REJECTED
        }
        started.set(true)
        val buf = ByteArray(COPY_CHUNK)
        var sent = 0L
        while (true) {
            val n = reply.read(buf)
            if (n < 0) break
            if (expired()) {
                timedOut.set(true)
                throw IOException()
            }
            if (head.length != null && sent + n > head.length) throw IOException()
            res.body.write(buf, 0, n)
            sent += n
        }
        if (head.length != null && sent != head.length) throw IOException()
        return Relayed.DONE
    }

    /** The phone's body as the link reads it: a read after the deadline fails. */
    private class DeadlineInput(
        private val source: InputStream,
        private val timedOut: AtomicBoolean,
        private val expired: () -> Boolean,
    ) : InputStream() {
        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (expired()) {
                timedOut.set(true)
                throw IOException()
            }
            try {
                return source.read(b, off, len)
            } catch (e: IOException) {
                // The phone stopped sending or was too slow to finish its upload.
                timedOut.set(true)
                throw e
            }
        }
    }

    // The target.

    private suspend fun serve(phone: PhoneServer, req: SignedRequest, res: HttpResponse) {
        val head = readBlock(req.body, MAX_REQUEST_HEAD)?.let(RequestHead::decode)
        if (head == null) {
            res.start(400, null, 0)
            return
        }
        val body: InputStream = if (head.length == 0L) ByteArrayInputStream(ByteArray(0)) else ExactInput(req.body, head.length)
        val headers = head.contentType?.let { mapOf("content-type" to it) } ?: emptyMap()
        val request = HttpRequest(head.method, "/api/${head.rest}", head.query, headers, req.remote, body, head.length)
        val out = ForwardedResponse(res)
        phone.serveForwarded(request, out, head.session)
        if (!out.started) out.start(500, null, 0)
    }

    /** The answer of this TV's route handler, as the reply block followed by the body. */
    private class ForwardedResponse(private val real: HttpResponse) : HttpResponse {
        var started = false
            private set

        override fun start(code: Int, contentType: String?, length: Long?, headers: Map<String, String>) {
            check(!started) { "already started" }
            val disposition = headers.entries.firstOrNull { it.key.equals("Content-Disposition", ignoreCase = true) }?.value
            val block = ReplyHead(code, contentType?.let(::allowedType), length, disposition).encode()
            // The link-level status is always 200: the phone's status travels inside, and may be one a sealed reply can't carry.
            real.start(200, null, length?.let { it + block.size })
            real.body.write(block)
            started = true
        }

        override val body get() = real.body
    }

    /** Exactly the next [left] bytes of [source]; a body that ends early fails. */
    private class ExactInput(private val source: InputStream, private var left: Long) : InputStream() {
        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (left <= 0) return -1
            val n = source.read(b, off, minOf(len.toLong(), left).toInt())
            if (n < 0) throw EOFException()
            left -= n
            return n
        }
    }

    private class RequestHead(
        val method: String,
        val rest: String,
        val query: Map<String, String>,
        val contentType: String?,
        val length: Long,
        val session: String,
    ) {
        /** The length-prefixed block, or null when it is too big to send. */
        fun encode(): ByteArray? {
            val json = Buffer()
            JsonWriter.of(json).use { w ->
                w.beginObject()
                w.name("m").value(method)
                w.name("p").value(rest)
                w.name("q").beginObject()
                query.forEach { (k, v) -> w.name(k).value(v) }
                w.endObject()
                contentType?.let { w.name("t").value(it) }
                w.name("n").value(length)
                // The phone's session as the other TV keeps it: a hash, never the token.
                w.name("x-phone-session").value(session)
                w.endObject()
            }
            return block(json.readByteArray(), MAX_REQUEST_HEAD)
        }

        companion object {
            fun decode(bytes: ByteArray): RequestHead? = try {
                var method: String? = null
                var rest: String? = null
                var query = emptyMap<String, String>()
                var type: String? = null
                var length: Long? = null
                var session: String? = null
                JsonReader.of(Buffer().write(bytes)).use { r ->
                    r.beginObject()
                    while (r.hasNext()) {
                        when (r.nextName()) {
                            "m" -> method = r.nextString()
                            "p" -> rest = r.nextString()
                            "q" -> {
                                val map = LinkedHashMap<String, String>()
                                r.beginObject()
                                while (r.hasNext()) map[r.nextName()] = r.nextString()
                                r.endObject()
                                query = map
                            }
                            "t" -> type = r.nextString()
                            "n" -> length = r.nextLong()
                            "x-phone-session" -> session = r.nextString()
                            else -> r.skipValue()
                        }
                    }
                    r.endObject()
                }
                val m = method
                val p = rest
                val n = length
                val s = session
                if (m == null || p == null || n == null || s == null) null
                else if (m != "GET" && m != "POST") null
                else if (n < 0 || (m == "GET" && n > 0)) null
                else if (!SESSION.matches(s)) null
                else RequestHead(m, p, query, type?.takeIf { it.length <= MAX_TYPE && it.none { c -> c < ' ' } }, n, s)
            } catch (_: IOException) {
                null
            } catch (_: com.squareup.moshi.JsonDataException) {
                null
            }
        }
    }

    private class ReplyHead(val status: Int, val contentType: String?, val length: Long?, val disposition: String?) {
        fun encode(): ByteArray {
            val json = Buffer()
            JsonWriter.of(json).use { w ->
                w.beginObject()
                w.name("s").value(status.toLong())
                contentType?.let { w.name("t").value(it) }
                length?.let { w.name("l").value(it) }
                disposition?.let { w.name("d").value(it) }
                w.endObject()
            }
            return block(json.readByteArray(), MAX_REPLY_HEAD) ?: block("{\"s\":500}".toByteArray(), MAX_REPLY_HEAD)!!
        }

        companion object {
            fun decode(bytes: ByteArray): ReplyHead? = try {
                var status: Int? = null
                var type: String? = null
                var length: Long? = null
                var disposition: String? = null
                JsonReader.of(Buffer().write(bytes)).use { r ->
                    r.beginObject()
                    while (r.hasNext()) {
                        when (r.nextName()) {
                            "s" -> status = r.nextInt()
                            "t" -> type = r.nextString()
                            "l" -> length = r.nextLong()
                            "d" -> disposition = r.nextString()
                            else -> r.skipValue()
                        }
                    }
                    r.endObject()
                }
                val s = status
                val l = length
                if (s == null || s !in 200..599 || (l != null && l < 0)) null else ReplyHead(s, type, l, disposition)
            } catch (_: IOException) {
                null
            } catch (_: com.squareup.moshi.JsonDataException) {
                null
            }
        }
    }

    internal companion object {
        /** The signed route other TVs call; it has no query and nothing of the phone's request in it. */
        const val PATH = "/l/fwd"
        const val DEADLINE_MS = 5 * 60_000L

        /** The largest phone upload: the same as the `/api/tv/` route takes. */
        private const val MAX_UPLOAD = 20L * 1024 * 1024
        private const val MAX_REQUEST_HEAD = 32 * 1024
        private const val MAX_REPLY_HEAD = 4 * 1024
        private const val MAX_TYPE = 200
        private const val COPY_CHUNK = 16 * 1024
        private const val MAX_PLAIN_REQUEST = 4L + MAX_REQUEST_HEAD + MAX_UPLOAD
        private val ALLOWED_TYPES = setOf("application/json", "text/plain", "application/octet-stream")

        /** [type] when it is one the phone page's routes send, otherwise a download type: never HTML or anything a browser would run. */
        fun allowedType(type: String): String =
            if (type.substringBefore(';').trim().lowercase() in ALLOWED_TYPES) type else "application/octet-stream"

        private val SESSION = Regex("[0-9a-f]{64}")

        /** [json] behind its 4-byte length, or null when it is longer than [max]. */
        private fun block(json: ByteArray, max: Int): ByteArray? {
            if (json.size > max) return null
            val out = ByteArray(4 + json.size)
            for (i in 0 until 4) out[i] = (json.size ushr (8 * (3 - i))).toByte()
            System.arraycopy(json, 0, out, 4, json.size)
            return out
        }

        /** The block at the start of [input], or null when it is missing, empty or longer than [max]. */
        private fun readBlock(input: InputStream, max: Int): ByteArray? = try {
            val prefix = readExactly(input, 4)
            val size = prefix.fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 0xFF) }
            if (size < 2 || size > max) null else readExactly(input, size.toInt())
        } catch (_: EOFException) {
            null
        }

        private fun readExactly(input: InputStream, n: Int): ByteArray {
            val out = ByteArray(n)
            var at = 0
            while (at < n) {
                val r = input.read(out, at, n - at)
                if (r < 0) throw EOFException()
                at += r
            }
            return out
        }

        private fun HttpResponse.sendCode(code: Int, error: String) {
            val json = "{\"error\":\"$error\"}".toByteArray(Charsets.UTF_8)
            start(code, "application/json; charset=utf-8", json.size.toLong())
            body.write(json)
        }
    }
}
