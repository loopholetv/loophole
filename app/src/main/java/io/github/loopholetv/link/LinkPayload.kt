package io.github.loopholetv.link

import com.squareup.moshi.JsonReader
import com.squareup.moshi.JsonWriter
import io.github.loopholetv.util.takeCodePoints
import okio.Buffer

/**
 * What a TV tells the other during a link, sealed under the code: who it is, the TVs it knows in
 * its group, and the group itself (id and key) when it is the one that sends it. [toString] leaves
 * the names, ids and key out.
 */
internal class LinkPayload(
    val id: String,
    val name: String,
    val members: List<LinkedTv>,
    val groupId: String?,
    val key: ByteArray?,
) {
    val hasGroup: Boolean get() = groupId != null && key != null

    fun encode(): ByteArray {
        val out = Buffer()
        JsonWriter.of(out).use { w ->
            w.beginObject()
            w.name("id").value(id)
            w.name("name").value(name)
            if (groupId != null && key != null) {
                w.name("gid").value(groupId)
                w.name("key").value(hex(key))
            }
            w.name("tvs").beginArray()
            for (tv in members) {
                w.beginObject()
                w.name("id").value(tv.id)
                w.name("name").value(tv.name)
                w.endObject()
            }
            w.endArray()
            w.endObject()
        }
        return out.readByteArray()
    }

    override fun toString() = "LinkPayload(tvs=${members.size}, group=$hasGroup)" // not UI text

    companion object {
        const val MAX_MEMBERS = 16
        const val MAX_NAME = 40
        private val TV_ID = Regex("""[A-Za-z0-9._-]{1,64}""")
        private val GROUP_ID = Regex("""[A-Za-z0-9_-]{16,64}""")
        private val KEY_HEX = Regex("""[0-9a-f]{64}""")

        /** Null unless [bytes] is a well-formed payload: everything in it comes from another TV. */
        fun decode(bytes: ByteArray): LinkPayload? = try {
            JsonReader.of(Buffer().write(bytes)).use { r ->
                var id: String? = null
                var name: String? = null
                var gid: String? = null
                var key: String? = null
                val members = ArrayList<LinkedTv>()
                r.beginObject()
                while (r.hasNext()) {
                    when (r.nextName()) {
                        "id" -> id = r.nextString()
                        "name" -> name = r.nextString()
                        "gid" -> gid = r.nextString()
                        "key" -> key = r.nextString()
                        "tvs" -> {
                            r.beginArray()
                            while (r.hasNext()) {
                                var mid: String? = null
                                var mname: String? = null
                                r.beginObject()
                                while (r.hasNext()) {
                                    when (r.nextName()) {
                                        "id" -> mid = r.nextString()
                                        "name" -> mname = r.nextString()
                                        else -> r.skipValue()
                                    }
                                }
                                r.endObject()
                                if (members.size >= MAX_MEMBERS) return null
                                if (mid == null || mname == null || !TV_ID.matches(mid)) return null
                                members += LinkedTv(mid, mname.takeCodePoints(MAX_NAME), 0L)
                            }
                            r.endArray()
                        }
                        else -> r.skipValue()
                    }
                }
                r.endObject()
                if (id == null || name == null || !TV_ID.matches(id)) return null
                if ((gid == null) != (key == null)) return null
                if (gid != null && !GROUP_ID.matches(gid)) return null
                if (key != null && !KEY_HEX.matches(key)) return null
                LinkPayload(id, name.takeCodePoints(MAX_NAME), members, gid, key?.let(::unhex))
            }
        } catch (_: Exception) {
            null
        }

        fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }

        private fun unhex(text: String) = ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }
}
