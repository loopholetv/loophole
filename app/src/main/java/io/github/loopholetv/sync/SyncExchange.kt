package io.github.loopholetv.sync

import com.squareup.moshi.JsonDataException
import com.squareup.moshi.JsonReader
import com.squareup.moshi.JsonWriter
import io.github.loopholetv.cast.CastAnnounce
import io.github.loopholetv.cast.CastPeer
import io.github.loopholetv.cast.net.HttpResponse
import io.github.loopholetv.data.db.SyncMarkDao
import io.github.loopholetv.data.db.SyncMarkEntity
import io.github.loopholetv.data.profile.ApplyProfiles
import io.github.loopholetv.data.profile.ProfileId
import io.github.loopholetv.data.profile.ProfileName
import io.github.loopholetv.data.profile.ProfileRepository
import io.github.loopholetv.link.LinkClient
import io.github.loopholetv.link.LinkHost
import io.github.loopholetv.link.SignedRequest
import kotlinx.coroutines.CancellationException
import okio.Buffer
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream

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
 * The messages two linked TVs exchange: `{"v":2,"since":<n>,"profiles":[...],"marks":[...]}`, at most [MAX_MARKS] marks
 * and [MAX_BYTES] bytes each. A request's `since` is the point in the receiver's own arrival order it last saw; a
 * reply's `since` is the point it has now reached, and `more` says there is more to fetch from there. A mark is
 * `{"k":"F|MF|MS","t":tag,"i":key,"p":present,"s":stamp,"n":node,"pf":profile,"h":{"name","group","guide","year"}}`;
 * `pf` is left out for the original profile, and a version 1 message has none (every mark in it is the original
 * profile's). A profile record is
 * `{"id":id,"name":name,"c":colour,"kids":true,"del":true,"into":id,"s":stamp,"n":node}` (a null name and a null
 * `into` are left out, as are `kids` and `del` when false); version 1 has no profile records.
 * Unknown fields are skipped and marks or profile records of an unknown kind or with an unusable field are left out,
 * so a later version can add to either without breaking this one.
 */
object SyncWire {
    const val MAX_MARKS = 500
    const val MAX_BYTES = 1_048_576

    /** The newest message version this TV reads. */
    const val MAX_VERSION = 2

    /**
     * Room kept free in a message for what is not a mark: the version, positions and brackets (1 KiB), plus the
     * largest profile block a message can hold. [maxProfileBlockBytes] derives that block (16 live and 64 deleted
     * records, every field at its limit, every character of a name and a node written as a six-byte unicode escape)
     * as 71,213 bytes; a test keeps this constant from falling below it.
     */
    const val ENVELOPE_BYTES = 72_237
    private const val MAX_TAG = 64
    private const val MAX_KEY = 512
    private const val MAX_NODE = 64
    private const val MAX_HINT = 256
    private const val MAX_YEAR = 9_999
    private const val MAX_ID = 16

    /** A name is at most 20 user-perceived characters; this bounds its UTF-16 length so its encoded size is bounded too. */
    internal const val MAX_NAME_UNITS = ProfileName.MAX_UNITS
    private const val MAX_LIVE_PROFILES = 16
    private const val MAX_DELETED_PROFILES = 64
    private const val MAX_COLOUR = 7

    class Message(
        val version: Int,
        val since: Long,
        val marks: List<SyncMarkEntity>,
        val more: Boolean,
        val profiles: List<ProfileRecord> = emptyList(),
    ) {
        /** Marks and profiles are the user's data: only counts are shown. */
        override fun toString() = "Message(version=$version, marks=${marks.size}, profiles=${profiles.size}, more=$more)"
    }

    sealed interface Decoded {
        class Ok(val message: Message) : Decoded

        /** The sender speaks a newer protocol than this TV. */
        class Newer(val version: Int) : Decoded

        /** Not a message this TV can read. */
        data object Bad : Decoded
    }

    /**
     * One message. From version 2 it carries [profiles] (at most 16 live and 64 deleted, in the order given, and only
     * records a receiver would keep) and each mark's profile; version 1 carries the original profile's marks only
     * and no profile data, whatever it is given.
     */
    fun encode(
        version: Int,
        since: Long,
        marks: List<SyncMarkEntity>,
        profiles: List<ProfileRecord> = emptyList(),
        more: Boolean = false,
    ): ByteArray {
        val withProfiles = version >= 2
        val out = Buffer()
        JsonWriter.of(out).use { w ->
            w.beginObject()
            w.name("v").value(version.toLong())
            w.name("since").value(since)
            if (more) w.name("more").value(true)
            if (withProfiles) writeProfiles(w, profiles)
            w.name("marks")
            w.beginArray()
            for (m in marks) if (withProfiles || m.profileId == ProfileId.MAIN.value) writeMark(w, m, withProfiles)
            w.endArray()
            w.endObject()
        }
        return out.readByteArray()
    }

    /** Whether a receiver would keep [r]: its name, colour, node and stamp are within the limits [decode] applies. */
    fun usable(r: ProfileRecord): Boolean =
        r.colour in 0..MAX_COLOUR && r.stamp >= 0 && r.node.isNotEmpty() && r.node.length <= MAX_NODE &&
            (r.name == null || nameFits(r.name))

    private fun nameFits(name: String) = name.length <= MAX_NAME_UNITS && ProfileName.fitsLength(name)

    private fun writeProfiles(w: JsonWriter, profiles: List<ProfileRecord>) {
        val usable = profiles.filter(::usable)
        val chosen = usable.filter { !it.deleted }.take(MAX_LIVE_PROFILES) + usable.filter { it.deleted }.take(MAX_DELETED_PROFILES)
        if (chosen.isEmpty()) return
        w.name("profiles")
        w.beginArray()
        for (r in chosen) writeRecord(w, r)
        w.endArray()
    }

    private fun writeRecord(w: JsonWriter, r: ProfileRecord) {
        w.beginObject()
        w.name("id").value(r.id.value)
        r.name?.let { w.name("name").value(it) }
        w.name("c").value(r.colour.toLong())
        if (r.kids) w.name("kids").value(true)
        if (r.deleted) w.name("del").value(true)
        r.into?.let { w.name("into").value(it.value) }
        w.name("s").value(r.stamp)
        w.name("n").value(r.node)
        w.endObject()
    }

    /**
     * The most bytes the profile part of a message can take, with the comma before it: 16 live and 64 deleted
     * records with every field at its limit and every character of a name and a node written at its widest.
     */
    fun maxProfileBlockBytes(): Int {
        val widest = "\u0001"
        val id = ProfileId.parse("f".repeat(MAX_ID))!!
        val record = ProfileRecord(id, widest.repeat(MAX_NAME_UNITS), MAX_COLOUR, true, true, id, Long.MAX_VALUE, widest.repeat(MAX_NODE))
        val out = Buffer()
        JsonWriter.of(out).use { w ->
            w.beginObject()
            w.name("profiles")
            w.beginArray()
            repeat(MAX_LIVE_PROFILES + MAX_DELETED_PROFILES) { writeRecord(w, record) }
            w.endArray()
            w.endObject()
        }
        // The object's two braces are not part of the block; the comma that joins it to the fields before it is.
        return out.size.toInt() - 2 + 1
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
        JsonWriter.of(out).use { w -> writeMark(w, m, withProfile = true) }
        return out.size.toInt() + 1
    }

    private fun writeMark(w: JsonWriter, m: SyncMarkEntity, withProfile: Boolean) {
        w.beginObject()
        w.name("k").value(code(m.kind))
        w.name("t").value(m.tag)
        w.name("i").value(m.itemKey)
        w.name("p").value(m.present)
        w.name("s").value(m.stamp)
        w.name("n").value(m.stampNode)
        if (withProfile && m.profileId != ProfileId.MAIN.value) w.name("pf").value(m.profileId)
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
        if (version > MAX_VERSION) return Decoded.Newer(version)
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
        var profiles: List<ProfileRecord> = emptyList()
        // A version 1 message has no profile data: if one carries any, it is not read.
        val withProfiles = version >= 2
        r.beginObject()
        while (r.hasNext()) {
            when (r.nextName()) {
                "since" -> since = r.nextLong()
                "more" -> more = r.nextBoolean()
                "marks" -> marks = readMarks(r, withProfiles) ?: return Decoded.Bad
                "profiles" -> if (withProfiles) profiles = readProfiles(r) else r.skipValue()
                else -> r.skipValue()
            }
        }
        r.endObject()
        return Decoded.Ok(Message(version, since.coerceAtLeast(0), marks, more, profiles))
    }

    /** The usable marks of the array, or null when there are more than [MAX_MARKS] entries. */
    private fun readMarks(r: JsonReader, withProfiles: Boolean): List<SyncMarkEntity>? {
        val list = ArrayList<SyncMarkEntity>()
        var seen = 0
        r.beginArray()
        while (r.hasNext()) {
            if (++seen > MAX_MARKS) return null
            readMark(r, withProfiles)?.let(list::add)
        }
        r.endArray()
        return list
    }

    /** The usable records of the array, the first 16 live and the first 64 deleted; an unusable one never fails the message. */
    private fun readProfiles(r: JsonReader): List<ProfileRecord> {
        if (r.peek() != JsonReader.Token.BEGIN_ARRAY) {
            r.skipValue()
            return emptyList()
        }
        val list = ArrayList<ProfileRecord>()
        var live = 0
        var deleted = 0
        r.beginArray()
        while (r.hasNext()) {
            val record = readRecord(r) ?: continue
            if (record.deleted) {
                if (++deleted > MAX_DELETED_PROFILES) continue
            } else if (++live > MAX_LIVE_PROFILES) {
                continue
            }
            list += record
        }
        r.endArray()
        return list
    }

    /** The record at the reader, or null when any of its fields is missing or out of bounds. The value is always consumed. */
    private fun readRecord(r: JsonReader): ProfileRecord? {
        if (r.peek() != JsonReader.Token.BEGIN_OBJECT) {
            r.skipValue()
            return null
        }
        var id: ProfileId? = null
        var name: String? = null
        var colour: Long? = null
        var kids = false
        var deleted = false
        var into: ProfileId? = null
        var stamp: Long? = null
        var node: String? = null
        var bad = false
        r.beginObject()
        while (r.hasNext()) {
            when (r.nextName()) {
                "id" -> id = string(r, MAX_ID)?.let(ProfileId::parse)
                "name" -> when (r.peek()) {
                    JsonReader.Token.NULL -> r.nextNull<Unit>()
                    JsonReader.Token.STRING -> {
                        name = r.nextString().takeIf(::nameFits)
                        if (name == null) bad = true
                    }
                    else -> {
                        r.skipValue()
                        bad = true
                    }
                }
                "c" -> colour = number(r)
                "kids" -> if (r.peek() == JsonReader.Token.BOOLEAN) {
                    kids = r.nextBoolean()
                } else {
                    r.skipValue()
                    bad = true
                }
                "del" -> if (r.peek() == JsonReader.Token.BOOLEAN) {
                    deleted = r.nextBoolean()
                } else {
                    r.skipValue()
                    bad = true
                }
                "into" -> if (r.peek() == JsonReader.Token.NULL) {
                    r.nextNull<Unit>()
                } else {
                    into = string(r, MAX_ID)?.let(ProfileId::parse)
                    if (into == null) bad = true
                }
                "s" -> stamp = number(r)
                "n" -> node = string(r, MAX_NODE)
                else -> r.skipValue()
            }
        }
        r.endObject()
        if (bad || id == null || colour == null || colour !in 0L..MAX_COLOUR.toLong() || stamp == null || stamp < 0 || node.isNullOrEmpty()) return null
        return ProfileRecord(id, name, colour.toInt(), kids, deleted, into, stamp, node)
    }

    /** The integer at the reader, or null (the value is skipped) when it is not a number or does not fit a long. */
    private fun number(r: JsonReader): Long? {
        if (r.peek() != JsonReader.Token.NUMBER) {
            r.skipValue()
            return null
        }
        return try {
            r.nextLong()
        } catch (_: JsonDataException) {
            r.skipValue()
            null
        }
    }

    private fun readMark(r: JsonReader, withProfiles: Boolean): SyncMarkEntity? {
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
        var profile: ProfileId? = null
        var badProfile = false
        r.beginObject()
        while (r.hasNext()) {
            when (r.nextName()) {
                "pf" -> if (withProfiles) {
                    profile = string(r, MAX_ID)?.let(ProfileId::parse)
                    if (profile == null) badProfile = true
                } else {
                    r.skipValue()
                }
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
        if (badProfile || kind == null || tag.isNullOrEmpty() || key.isNullOrEmpty() || present == null || stamp == null || stamp < 0 || node.isNullOrEmpty()) return null
        // A mark that names no profile is the original profile's.
        return SyncMarkEntity(kind, (profile ?: ProfileId.MAIN).value, tag, key, present, stamp, node, name, group, guide, year)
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
    private val profiles: ProfileRepository,
    private val nowMs: () -> Long = System::currentTimeMillis,
    /** The profile in use on this TV right now: a record that would move it is stored but kept from taking effect. */
    private val activeProfile: () -> ProfileId = { ProfileId.MAIN },
    /** Runs after records that changed something were stored, with the profile in use. */
    private val afterProfiles: suspend (ProfileId) -> Unit = {},
) {
    /** The profile records to put in a message to a TV that speaks version 2. */
    suspend fun profileRecords(): List<ProfileRecord> = profiles.recordsForSync(nowMs())

    /** Stores the profile records of an incoming message; the marks of that message are applied only after this returns. */
    suspend fun applyProfiles(records: List<ProfileRecord>): ApplyProfiles {
        if (records.isEmpty()) return ApplyProfiles(changed = false, activeAffected = false)
        val active = activeProfile()
        val result = profiles.applyRemote(records, nowMs(), active)
        if (result.changed) {
            try {
                afterProfiles(active)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The records are stored; the merge runs again at the next change, switch or start.
                android.util.Log.w(TAG, "Merging profiles failed: ${e.javaClass.simpleName}") // not UI text
            }
        }
        return result
    }

    /** Forgets profile tombstones older than the tombstone window, never the profile in use; returns how many. */
    suspend fun purgeProfiles(): Int = profiles.purgeTombstones(nowMs(), activeProfile())

    /**
     * One page of what this TV can send: the marks after [cursor] that may leave, the arrival position the page ends at
     * (marks withheld count, so they never hold the paging back) and whether the page was full, so more may follow.
     * With [mainOnly] (a peer that speaks version 1) only the original profile's marks are offered; the others still
     * move the position on.
     */
    class Outgoing(val marks: List<SyncMarkEntity>, val cursor: Long, val full: Boolean)

    suspend fun outgoing(after: Long, mainOnly: Boolean = true): Outgoing {
        val page = marks.above(after, SyncWire.MAX_MARKS)
        if (page.isEmpty()) return Outgoing(emptyList(), after, false)
        // A removal older than the tombstone window is not sent: the receiver would refuse it, and it may be about to be purged.
        // A mark the receiver would drop for its size is not sent either: it could only ever be skipped there.
        val cutoff = tombstoneCutoff(nowMs())
        val live = page.filter { (!mainOnly || it.profileId == ProfileId.MAIN.value) && (it.present || it.stamp >= cutoff) && SyncWire.usable(it) }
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
        // Records first, in their own transaction: if that fails no mark of the message is applied, and the sender
        // does not advance, so a mark is never dropped for a profile that was not stored.
        try {
            applyProfiles(message.profiles)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w(TAG, "Applying profiles failed: ${e.javaClass.simpleName}") // not UI text
            return res.start(500, null, 0)
        }
        applier.apply(message.marks)
        val version = minOf(CastAnnounce.SYNC_VERSION, message.version)
        if (!reply) return json(res, SyncWire.encode(version, 0, emptyList()))
        // A cursor from before this TV's table was rebuilt is past its end: start again from the top.
        val since = if (message.since > (marks.maxSeq() ?: 0L)) 0L else message.since
        val out = outgoing(since, mainOnly = version < 2)
        // What the sender just sent is not sent back to it.
        val heard = message.marks.mapTo(HashSet()) { identity(it) }
        val answer = out.marks.filterNot { identity(it) in heard }
        val records = if (version >= 2) profileRecords() else emptyList()
        json(res, SyncWire.encode(version, out.cursor, answer, records, more = out.full))
    }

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
        /** What a mark says, for which profile and item, and who stamped it: the echo guard's comparison. */
        internal fun identity(m: SyncMarkEntity) = "${m.kind}|${m.profileId}|${m.tag}|${m.itemKey}|${m.stamp}|${m.stampNode}|${m.present}"

        /** For which profile a mark was stamped, by whom and when: the same fact stored under another TV's tag or key still has it. */
        fun provenance(m: SyncMarkEntity) = "${m.profileId}|${m.stamp}|${m.stampNode}"

        private const val TAG = "SyncExchange"
        const val EXCHANGE_PATH = "/l/sync/exchange"
        const val PUSH_PATH = "/l/sync/push"
        const val SYNC_OFF = "sync_off"
        const val UPDATE_NEEDED = "update_needed"
        private const val BODY_TIMEOUT_MS = 15_000L
    }
}
