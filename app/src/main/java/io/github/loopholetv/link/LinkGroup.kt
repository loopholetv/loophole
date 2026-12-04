package io.github.loopholetv.link

import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.squareup.moshi.JsonReader
import com.squareup.moshi.JsonWriter
import java.security.MessageDigest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import okio.Buffer

/** A TV that belongs to a [LinkGroup], as this TV last heard of it. */
data class LinkedTv(val id: String, val name: String, val lastSeenMs: Long)

/**
 * The house group of linked TVs: its [id], the secret [key] every member holds, and the members.
 * Only the tag ([groupTag]) is ever shown or announced; [toString] leaves out the id and key.
 */
class LinkGroup(val id: String, val key: ByteArray, val tvs: List<LinkedTv>) {
    override fun toString() = "LinkGroup(tag=${groupTag(id)}, tvs=${tvs.size})" // not UI text

    override fun equals(other: Any?) =
        other is LinkGroup && id == other.id && MessageDigest.isEqual(key, other.key) && tvs == other.tvs

    override fun hashCode() = 31 * (31 * id.hashCode() + key.contentHashCode()) + tvs.hashCode()
}

/** Eight lower-case hex digits of the SHA-256 of [groupId]: what announces say about the group. */
fun groupTag(groupId: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(groupId.toByteArray(Charsets.UTF_8))
    return buildString(8) { for (i in 0 until 4) append("%02x".format(digest[i].toInt() and 0xFF)) }
}

/** Where this TV keeps its group. Never part of settings, a setup copy or a backup. */
interface LinkGroupStore {
    /** The group now; null until [load] has run, and while this TV belongs to none. */
    val group: StateFlow<LinkGroup?>

    /** True once [load] (or a [save]) has settled [group], so a null [group] means "none" and not "not read yet". */
    val loaded: StateFlow<Boolean>

    suspend fun load(): LinkGroup?

    /** Stores [group], or forgets the group when it is null. */
    suspend fun save(group: LinkGroup?)
}

/**
 * [inner] with a step before this TV enters a group it was not in: [beforeEntering] runs, then the group is stored.
 * A step that fails is reported by [onFailure] (a code, never details) and the group is stored anyway, so linking
 * is never half done. Keeping the same group, or leaving, runs nothing.
 */
class EnteringGroupStore(
    private val inner: LinkGroupStore,
    private val beforeEntering: suspend () -> Unit,
    private val onFailure: (Exception) -> Unit = {},
) : LinkGroupStore by inner {
    override suspend fun save(group: LinkGroup?) {
        if (group != null && inner.group.value?.id != group.id) {
            try {
                beforeEntering()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                onFailure(e)
            }
        }
        inner.save(group)
    }
}

/** [LinkGroupStore] in a DataStore file of its own. */
class DataStoreLinkGroupStore(private val dataStore: DataStore<Preferences>) : LinkGroupStore {
    private val state = MutableStateFlow<LinkGroup?>(null)
    override val group: StateFlow<LinkGroup?> get() = state

    private val settled = MutableStateFlow(false)
    override val loaded: StateFlow<Boolean> get() = settled

    override suspend fun load(): LinkGroup? {
        try {
            val prefs = dataStore.data.first()
            val found = read(prefs[ID], prefs[KEY], prefs[TVS])
            state.value = found
            return found
        } finally {
            // A store that can't be read leaves this TV without a group rather than refusing forever.
            settled.value = true
        }
    }

    override suspend fun save(group: LinkGroup?) {
        dataStore.edit { prefs ->
            if (group == null) {
                prefs.remove(ID)
                prefs.remove(KEY)
                prefs.remove(TVS)
            } else {
                prefs[ID] = group.id
                prefs[KEY] = Base64.encodeToString(group.key, Base64.NO_WRAP)
                prefs[TVS] = writeTvs(group.tvs)
            }
        }
        state.value = group
        settled.value = true
    }

    private fun read(id: String?, key: String?, tvs: String?): LinkGroup? {
        if (id.isNullOrEmpty() || key == null) return null
        val bytes = try {
            Base64.decode(key, Base64.NO_WRAP)
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (bytes.size != KEY_BYTES) return null
        return LinkGroup(id, bytes, tvs?.let(::readTvs).orEmpty())
    }

    private fun writeTvs(tvs: List<LinkedTv>): String {
        val out = Buffer()
        JsonWriter.of(out).use { w ->
            w.beginArray()
            for (tv in tvs) {
                w.beginObject()
                w.name("id").value(tv.id)
                w.name("name").value(tv.name)
                w.name("seen").value(tv.lastSeenMs)
                w.endObject()
            }
            w.endArray()
        }
        return out.readUtf8()
    }

    private fun readTvs(json: String): List<LinkedTv> = try {
        JsonReader.of(Buffer().writeUtf8(json)).use { r ->
            val list = ArrayList<LinkedTv>()
            r.beginArray()
            while (r.hasNext()) {
                var id: String? = null
                var name: String? = null
                var seen = 0L
                r.beginObject()
                while (r.hasNext()) {
                    when (r.nextName()) {
                        "id" -> id = r.nextString()
                        "name" -> name = r.nextString()
                        "seen" -> seen = r.nextLong()
                        else -> r.skipValue()
                    }
                }
                r.endObject()
                if (id != null && name != null) list += LinkedTv(id, name, seen)
            }
            r.endArray()
            list
        }
    } catch (_: Exception) {
        emptyList()
    }

    private companion object {
        const val KEY_BYTES = 32
        val ID = stringPreferencesKey("group_id")
        val KEY = stringPreferencesKey("group_key")
        val TVS = stringPreferencesKey("group_tvs")
    }
}
