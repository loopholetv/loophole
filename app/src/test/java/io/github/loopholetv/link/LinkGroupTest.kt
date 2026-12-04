package io.github.loopholetv.link

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LinkGroupTest {
    private val dir = File.createTempFile("link-group", "").also { it.delete(); it.mkdirs() }
    private val file = File(dir, "link_group.preferences_pb")
    private val key = ByteArray(32) { (it + 40).toByte() }
    private val group = LinkGroup("group-id-0001", key, listOf(LinkedTv("tv-a", "Living room", 1_000), LinkedTv("tv-b", "Bedroom", 2_000)))

    private val scopes = mutableListOf<CoroutineScope>()

    /** A store on [file]; [closeStores] must run before another one opens the same file. */
    private fun store(): DataStoreLinkGroupStore {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }
        return DataStoreLinkGroupStore(PreferenceDataStoreFactory.create(scope = scope) { file })
    }

    private fun closeStores() {
        scopes.forEach { it.cancel() }
        scopes.clear()
    }

    @After fun tearDown() {
        closeStores()
        dir.deleteRecursively()
    }

    @Test fun tagIsEightHexAndStable() {
        val tag = groupTag("group-id-0001")
        assertTrue(tag, Regex("[0-9a-f]{8}").matches(tag))
        assertEquals(tag, groupTag("group-id-0001"))
        assertNotEquals(tag, groupTag("group-id-0002"))
        val expected = MessageDigest.getInstance("SHA-256").digest("group-id-0001".toByteArray())
            .take(4).joinToString("") { "%02x".format(it) }
        assertEquals(expected, tag)
    }

    @Test fun toStringHidesTheKey() {
        val text = group.toString()
        assertTrue(text, groupTag(group.id) in text)
        assertFalse(text, group.id in text)
        assertFalse(text, key.joinToString("") { "%02x".format(it) } in text)
        assertFalse(text, android.util.Base64.encodeToString(key, android.util.Base64.NO_WRAP) in text)
        assertFalse(text, key.contentToString() in text)
    }

    @Test fun equalGroupsAreEqual() {
        assertEquals(group, LinkGroup(group.id, key.copyOf(), group.tvs.toList()))
        assertNotEquals(group, LinkGroup(group.id, ByteArray(32), group.tvs))
        assertEquals(group.hashCode(), LinkGroup(group.id, key.copyOf(), group.tvs.toList()).hashCode())
    }

    @Test fun storeRoundTrips() = runBlocking {
        val first = store()
        assertFalse(first.loaded.value)
        assertNull(first.load())
        assertTrue(first.loaded.value)
        assertNull(first.group.value)
        first.save(group)
        assertEquals(group, first.group.value)
        closeStores()

        val reopened = store()
        assertNull(reopened.group.value)
        val loaded = reopened.load()
        assertNotNull(loaded)
        assertEquals(group, loaded)
        assertEquals(group, reopened.group.value)
    }

    @Test fun theKeyIsNotWrittenAsPlainText() = runBlocking {
        val s = store()
        s.save(group)
        val raw = String(file.readBytes(), Charsets.ISO_8859_1)
        assertFalse(key.joinToString("") { "%02x".format(it) } in raw)
    }

    @Test fun saveNullClears() = runBlocking {
        val s = store()
        s.save(group)
        s.save(null)
        assertNull(s.group.value)
        assertNull(s.load())
        closeStores()
        assertNull(store().load())
    }

    @Test fun aBrokenKeyLoadsAsNoGroup() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }
        val prefs = PreferenceDataStoreFactory.create(scope = scope) { file }
        prefs.edit {
            it[stringPreferencesKey("group_id")] = "g"
            it[stringPreferencesKey("group_key")] = "AAAA" // 3 bytes, not 32
        }
        assertNull(DataStoreLinkGroupStore(prefs).load())
    }
}
