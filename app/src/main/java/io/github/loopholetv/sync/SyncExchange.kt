package io.github.loopholetv.sync

import com.squareup.moshi.JsonReader
import com.squareup.moshi.JsonWriter
import io.github.loopholetv.cast.CastAnnounce
import io.github.loopholetv.cast.CastPeer
import io.github.loopholetv.data.db.SyncMarkDao
import io.github.loopholetv.data.db.SyncMarkEntity
import io.github.loopholetv.link.LinkClient
import io.github.loopholetv.link.LinkHost
import io.github.loopholetv.link.SignedRequest
import io.github.loopholetv.cast.net.HttpResponse
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import okio.Buffer

/** What another TV answered: its status and its (small, bounded) plain body. Bodies hold marks, so [toString] shows sizes only. */
class SyncReply(val code: Int, val body: ByteArray) {
    override fun toString() = "SyncReply(code=$code, bytes=${body.size})" // not UI text
}

/** Sends one sync message to a linked TV. Null when the TV cannot be reached or its reply is not a sealed one. */
fun interface SyncCaller {
    suspend fun call(peer: CastPeer, path: String, body: ByteArray): SyncReply?
}

/** [SyncCaller] over the signed, sealed link transport. */
class LinkSyncCaller(private val client: LinkClient) : SyncCaller {
    override suspend fun call(peer: CastPeer, path: String, body: ByteArray): SyncReply? =
        client.call(peer, "POST", path, ByteArrayInputStream(body), body.size.toLong()) { code, stream ->
            // A reply larger than any exchange is not one: it counts as no answer.
            readAtMost(stream, SyncWire.MAX_BYTES)?.let { SyncReply(code, it) }
        }
}

/** Reads all of [input] when it holds at most [max] bytes; null when there is more. */
internal fun readAtMost(input: InputStream, max: Int): ByteArray? {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(8 * 1024)
    while (true) {
        val n = input.read(buffer)
        if (n < 0) break
        if (out.size() + n > max) return null
        out.write(buffer, 0, n)
    }
    return out.toByteArray()
}

/**
 * The messages two linked TVs exchange: `{"v":1,"since":<n>,"marks":[...]}`, at most [MAX_MARKS] marks and [MAX_BYTES]
 * bytes each. A request's `since` is the point in the receiver's own arrival order it last saw; a reply's `since` is
 * the point it has now reached, and `more` says there is more to fetch from there. A mark is
 * `{"k":"F|MF|MS","t":tag,"i":key,"p":present,"s":stamp,"n":node,"h":{"name","group","guide","year"}}`.
 * Unknown fields are skipped and marks of an unknown kind or with an unusable field are left out, so a later
 * version can add to either without breaking this one.
 */
object SyncWire {
    const val MAX_MARKS = 500
    const val MAX_BYTES = 1_048_576

    /** Room kept free in a message for what is not a mark: the version, positions and brackets. */
    const val ENVELOPE_BYTES = 1_024
    private const val MAX_TAG = 64
    private const val MAX_KEY = 512
    private const val MAX_NODE = 64
    private const val MAX_HINT = 256
    private const val MAX_YEAR = 9_999

    class Message(val version: Int, val since: Long, val marks: List<SyncMarkEntity>, val more: Boolean)

    sealed interface Decoded {
        class Ok(val message: Message) : Decoded

        /** The sender speaks a newer protocol than this TV. */
        class Newer(val version: Int) : Decoded

        /** Not a message this TV can read. */
        data object Bad : Decoded
    }

    fun encode(version: Int, since: Long, marks: List<SyncMarkEntity>, more: Boolean = false): ByteArray {
        val out = Buffer()
        JsonWriter.of(out).use { w ->
            w.beginObject()
            w.name("v").value(version.toLong())
            w.name("since").value(since)
            if (more) w.name("more").value(true)
            w.name("marks")
            w.beginArray()
            for (m in marks) writeMark(w, m)
            w.endArray()
            w.endObject()
        }
        return out.readByteArray()
    }

    /** Whether a receiver would keep [m]: its tag, key and node are present and within the limits [decode] applies. */
    fun usable(m: SyncMarkEntity): Boolean =
        m.tag.isNotEmpty() && m.tag.length <= MAX_TAG && m.itemKey.isNotEmpty() && m.itemKey.length <= MAX_KEY &&
            m.stampNode.isNotEmpty() && m.stampNode.length <= MAX_NODE && m.stamp >= 0

    /** [m] as a receiver would read it: a hint that is over the limits is left out, as the mark is still good without it. */
    fun trimmed(m: SyncMarkEntity): SyncMarkEntity = m.copy(
        name = m.name?.takeIf { it.length <= MAX_HINT },
        group = m.group?.takeIf { it.length <= MAX_HINT },
        guideId = m.guideId?.takeIf { it.length <= MAX_HINT },
        year = m.year?.takeIf { it in 0..MAX_YEAR },
    )

    /** How many bytes [m] takes in a message, with the comma that separates it. */
    fun encodedSize(m: SyncMarkEntity): Int {
        val out = Buffer()
        JsonWriter.of(out).use { w -> writeMark(w, m) }
        return out.size.toInt() + 1
    }

    private fun writeMark(w: JsonWriter, m: SyncMarkEntity) {
        w.beginObject()
        w.name("k").value(code(m.kind))
        w.name("t").value(m.tag)
        w.name("i").value(m.itemKey)
        w.name("p").value(m.present)
        w.name("s").value(m.stamp)
        w.name("n").value(m.stampNode)
        if (m.name != null || m.group != null || m.guideId != null || m.year != null) {
            w.name("h")
            w.beginObject()
            m.name?.let { w.name("name").value(it) }
            m.group?.let { w.name("group").value(it) }
            m.guideId?.let { w.name("guide").value(it) }
            m.year?.let { w.name("year").value(it.toLong()) }
            w.endObject()
        }
        w.endObject()
    }

    fun decode(bytes: ByteArray): Decoded {
        if (bytes.size > MAX_BYTES) return Decoded.Bad
        val version = try {
            peekVersion(bytes)
        } catch (_: Exception) {
            null
        } ?: return Decoded.Bad
        if (version < 1) return Decoded.Bad
        if (version > CastAnnounce.SYNC_VERSION) return Decoded.Newer(version)
        return try {
            readMessage(bytes, version)
        } catch (_: Exception) {
            Decoded.Bad
        }
    }

    /** The message's `v`, read with everything else skipped, so a newer version's other fields are never interpreted. */
    private fun peekVersion(bytes: ByteArray): Int? {
        val r = JsonReader.of(Buffer().write(bytes))
        r.beginObject()
        var v: Int? = null
        while (r.hasNext()) {
            if (r.nextName() == "v" && r.peek() == JsonReader.Token.NUMBER) v = r.nextInt() else r.skipValue()
        }
        r.endObject()
        return v
    }

    private fun readMessage(bytes: ByteArray, version: Int): Decoded {
        val r = JsonReader.of(Buffer().write(bytes))
        var since = 0L
        var more = false
        var marks: List<SyncMarkEntity> = emptyList()
        r.beginObject()
        while (r.hasNext()) {
            when (r.nextName()) {
                "since" -> since = r.nextLong()
                "more" -> more = r.nextBoolean()
                "marks" -> marks = readMarks(r) ?: return Decoded.Bad
                else -> r.skipValue()
            }
        }
        r.endObject()
        return Decoded.Ok(Message(version, since.coerceAtLeast(0), marks, more))
    }

    /** The usable marks of the array, or null when there are more than [MAX_MARKS] entries. */
    private fun readMarks(r: JsonReader): List<SyncMarkEntity>? {
        val list = ArrayList<SyncMarkEntity>()
        var seen = 0
        r.beginArray()
        while (r.hasNext()) {
            if (++seen > MAX_MARKS) return null
            readMark(r)?.let(list::add)
        }
        r.endArray()
        return list
    }

    private fun readMark(r: JsonReader): SyncMarkEntity? {
        if (r.peek() != JsonReader.Token.BEGIN_OBJECT) {
            r.skipValue()
            return null
        }
        var kind: SyncKind? = null
        var tag: String? = null
        var key: String? = null
        var present: Boolean? = null
        var stamp: Long? = null
        var node: String? = null
        var name: String? = null
        var group: String? = null
        var guide: String? = null
        var year: Int? = null
        r.beginObject()
        while (r.hasNext()) {
            when (r.nextName()) {
                "k" -> kind = string(r, 4)?.let(::kindOf)
                "t" -> tag = string(r, MAX_TAG)
                "i" -> key = string(r, MAX_KEY)
                "p" -> present = if (r.peek() == JsonReader.Token.BOOLEAN) r.nextBoolean() else r.skipValue().let { null }
                "s" -> stamp = if (r.peek() == JsonReader.Token.NUMBER) r.nextLong() else r.skipValue().let { null }
                "n" -> node = string(r, MAX_NODE)
                "h" -> if (r.peek() == JsonReader.Token.BEGIN_OBJECT) {
                    r.beginObject()
                    while (r.hasNext()) {
                        when (r.nextName()) {
                            "name" -> name = string(r, MAX_HINT)
                            "group" -> group = string(r, MAX_HINT)
                            "guide" -> guide = string(r, MAX_HINT)
                            "year" -> year = if (r.peek() == JsonReader.Token.NUMBER) r.nextLong().takeIf { it in 0..MAX_YEAR }?.toInt() else r.skipValue().let { null }
                            else -> r.skipValue()
                        }
                    }
                    r.endObject()
                } else {
                    r.skipValue()
                }
                else -> r.skipValue()
            }
        }
        r.endObject()
        if (kind == null || tag.isNullOrEmpty() || key.isNullOrEmpty() || present == null || stamp == null || stamp < 0 || node.isNullOrEmpty()) return null
        return SyncMarkEntity(kind, tag, key, present, stamp, node, name, group, guide, year)
    }

    /** The string at the reader, or null (the value is skipped) when it is not one or is longer than [max]. */
    private fun string(r: JsonReader, max: Int): String? {
        if (r.peek() != JsonReader.Token.STRING) {
            r.skipValue()
            return null
        }
        return r.nextString().takeIf { it.length <= max }
    }

    private fun code(kind: SyncKind) = when (kind) {
        SyncKind.FAVOURITE -> "F" // not UI text
        SyncKind.MY_FILM -> "MF" // not UI text
        SyncKind.MY_SHOW -> "MS" // not UI text
    }

    private fun kindOf(code: String): SyncKind? = when (code) {
        "F" -> SyncKind.FAVOURITE // not UI text
        "MF" -> SyncKind.MY_FILM // not UI text
        "MS" -> SyncKind.MY_SHOW // not UI text
        else -> null
    }
}

/**
 * This TV's answers to other linked TVs, and the one place that reads what to send. Every mark that leaves goes through
 * [SyncLockFilter], and the page of marks read is always paged by arrival order, so a mark relayed from a third TV is
 * sent on too. A TV with sync switched off ([enabled]) answers 403 `sync_off` and applies nothing.
 */
class SyncExchange(
    private val marks: SyncMarkDao,
    private val applier: MarkApplier,
    private val filter: SyncLockFilter,
    private val index: suspend () -> ResolutionIndex,
    private val enabled: () -> Boolean,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    /**
     * One page of what this TV can send: the marks after [cursor] that may leave, the arrival position the page ends at
     * (marks withheld count, so they never hold the paging back) and whether the page was full, so more may follow.
     */
    class Outgoing(val marks: List<SyncMarkEntity>, val cursor: Long, val full: Boolean)

    suspend fun outgoing(after: Long): Outgoing {
        val page = marks.above(after, SyncWire.MAX_MARKS)
        if (page.isEmpty()) return Outgoing(emptyList(), after, false)
        // A removal older than the tombstone window is not sent: the receiver would refuse it, and it may be about to be purged.
        // A mark the receiver would drop for its size is not sent either: it could only ever be skipped there.
        val cutoff = tombstoneCutoff(nowMs())
        val live = page.filter { (it.present || it.stamp >= cutoff) && SyncWire.usable(it) }
        val allowed = (if (live.isEmpty()) live else filter.sendable(live, index())).mapTo(HashSet()) { it.seq }
        // The page ends where the receiver's size limit does: what does not fit is the next page's.
        var room = SyncWire.MAX_BYTES - SyncWire.ENVELOPE_BYTES
        val out = ArrayList<SyncMarkEntity>()
        var cursor = after
        var cut = false
        for (m in page) {
            if (m.seq in allowed) {
                val mark = SyncWire.trimmed(m)
                val size = SyncWire.encodedSize(mark)
                if (size > room) {
                    cut = true
                    break
                }
                room -= size
                out += mark
            }
            cursor = m.seq
        }
        return Outgoing(out, cursor, cut || page.size >= SyncWire.MAX_MARKS)
    }

    /**
     * Moves [cursor] over the marks right above it that were all heard from the other TV ([heard], by [provenance]),
     * so marks just taken from a TV are not sent straight back to it. Stops at the first mark that was not.
     */
    suspend fun skipHeard(cursor: Long, heard: Set<String>): Long {
        var at = cursor
        while (true) {
            val page = marks.above(at, SyncWire.MAX_MARKS)
            for (m in page) {
                if (provenance(m) !in heard) return at
                at = m.seq
            }
            if (page.size < SyncWire.MAX_MARKS) return at
        }
    }

    /** Adds `POST /l/sync/exchange` and `POST /l/sync/push` to [host]. */
    fun install(host: LinkHost) {
        host.signed("POST", EXCHANGE_PATH, SyncWire.MAX_BYTES.toLong(), BODY_TIMEOUT_MS) { req, res -> serve(req, res, reply = true) }
        host.signed("POST", PUSH_PATH, SyncWire.MAX_BYTES.toLong(), BODY_TIMEOUT_MS) { req, res -> serve(req, res, reply = false) }
    }

    private suspend fun serve(req: SignedRequest, res: HttpResponse, reply: Boolean) {
        if (!enabled()) return text(res, 403, SYNC_OFF)
        val bytes = readAtMost(req.body, SyncWire.MAX_BYTES) ?: return res.start(400, null, 0)
        val message = when (val decoded = SyncWire.decode(bytes)) {
            is SyncWire.Decoded.Bad -> return res.start(400, null, 0)
            is SyncWire.Decoded.Newer -> return text(res, 409, UPDATE_NEEDED)
            is SyncWire.Decoded.Ok -> decoded.message
        }
        applier.apply(message.marks)
        if (!reply) return json(res, SyncWire.encode(minOf(CastAnnounce.SYNC_VERSION, message.version), 0, emptyList()))
        // A cursor from before this TV's table was rebuilt is past its end: start again from the top.
        val since = if (message.since > (marks.maxSeq() ?: 0L)) 0L else message.since
        val out = outgoing(since)
        // What the sender just sent is not sent back to it.
        val heard = message.marks.mapTo(HashSet(), ::identity)
        val answer = out.marks.filterNot { identity(it) in heard }
        json(res, SyncWire.encode(minOf(CastAnnounce.SYNC_VERSION, message.version), out.cursor, answer, more = out.full))
    }

    private fun identity(m: SyncMarkEntity) = "${m.kind}|${m.tag}|${m.itemKey}|${m.stamp}|${m.stampNode}|${m.present}"

    private fun json(res: HttpResponse, body: ByteArray) {
        res.start(200, "application/json", body.size.toLong())
        res.body.write(body)
    }

    private fun text(res: HttpResponse, code: Int, text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        res.start(code, "text/plain", bytes.size.toLong())
        res.body.write(bytes)
    }

    companion object {
        /** Who stamped a mark and when: the same fact stored under another TV's tag or key still has it. */
        fun provenance(m: SyncMarkEntity) = "${m.stamp}|${m.stampNode}"

        const val EXCHANGE_PATH = "/l/sync/exchange"
        const val PUSH_PATH = "/l/sync/push"
        const val SYNC_OFF = "sync_off"
        const val UPDATE_NEEDED = "update_needed"
        private const val BODY_TIMEOUT_MS = 15_000L
    }
}
