package io.github.loopholetv.sync

import io.github.loopholetv.data.db.PlaylistEntity
import io.github.loopholetv.data.db.PlaylistType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncTagTest {
    private fun playlist(
        type: PlaylistType,
        url: String? = null,
        server: String? = null,
        user: String? = null,
        mac: String? = null,
        name: String = "P",
    ) = PlaylistEntity(
        name = name, type = type, url = url, xtreamServer = server, xtreamUser = user, xtreamPass = "secret-pass",
        epgUrlsFromSource = "", manualEpgUrl = null, lastRefreshedAt = null, lastError = null, mac = mac,
    )

    private fun xtream(server: String, user: String = "alice") = playlist(PlaylistType.XTREAM, server = server, user = user)

    @Test fun xtreamTagIgnoresCaseAndScheme() {
        val a = syncTag(xtream("HTTP://Host.Example:8080"))
        assertNotNull(a)
        assertEquals(a, syncTag(xtream("host.example:8080")))
        assertEquals(a, syncTag(xtream("http://host.example:8080/")))
        assertEquals(a, syncTag(xtream("http://host.example:8080/player_api.php")))
    }

    @Test fun xtreamPortCountsAndDefaultsFollowTheScheme() {
        assertNotEquals(syncTag(xtream("http://host.example:8080")), syncTag(xtream("http://host.example:8081")))
        assertEquals(syncTag(xtream("http://host.example")), syncTag(xtream("host.example:80")))
        assertEquals(syncTag(xtream("https://host.example")), syncTag(xtream("host.example:443")))
    }

    @Test fun differentUsersDiffer() {
        assertNotEquals(syncTag(xtream("http://h.example:80", "alice")), syncTag(xtream("http://h.example:80", "bob")))
    }

    @Test fun passwordAndNameDoNotChangeTheTag() {
        val a = xtream("http://h.example:80")
        assertEquals(syncTag(a), syncTag(a.copy(xtreamPass = "other", name = "Renamed")))
    }

    @Test fun m3uFragmentIgnored() {
        val a = syncTag(playlist(PlaylistType.M3U, url = "http://h.example/list.m3u?token=1#one"))
        assertNotNull(a)
        assertEquals(a, syncTag(playlist(PlaylistType.M3U, url = "http://h.example/list.m3u?token=1#two")))
        assertEquals(a, syncTag(playlist(PlaylistType.M3U, url = "http://h.example/list.m3u?token=1")))
        assertNotEquals(a, syncTag(playlist(PlaylistType.M3U, url = "http://h.example/list.m3u?token=2")))
    }

    @Test fun macPortalUsesHostAndMac() {
        val a = syncTag(playlist(PlaylistType.STALKER, url = "http://Portal.Example/c/", mac = "00:1a:79:00:00:01"))
        assertNotNull(a)
        assertEquals(a, syncTag(playlist(PlaylistType.STALKER, url = "portal.example:80/stalker_portal/c", mac = "00:1A:79:00:00:01")))
        assertNotEquals(a, syncTag(playlist(PlaylistType.STALKER, url = "http://portal.example/c/", mac = "00:1A:79:00:00:02")))
        assertNotEquals(a, syncTag(playlist(PlaylistType.STALKER, url = "http://other.example/c/", mac = "00:1A:79:00:00:01")))
    }

    @Test fun localFileHasNoTag() {
        assertNull(syncTag(playlist(PlaylistType.M3U_FILE, url = "/data/playlist.m3u")))
    }

    @Test fun playlistsWithoutAStableIdentityHaveNoTag() {
        assertNull(syncTag(playlist(PlaylistType.XTREAM, server = "http://h.example:80", user = null)))
        assertNull(syncTag(playlist(PlaylistType.XTREAM, server = null, user = "alice")))
        assertNull(syncTag(playlist(PlaylistType.M3U, url = null)))
        assertNull(syncTag(playlist(PlaylistType.STALKER, url = "http://p.example/c/", mac = null)))
    }

    @Test fun differentKindsOfPlaylistNeverShareATag() {
        assertNotEquals(
            syncTag(playlist(PlaylistType.M3U, url = "http://h.example:80")),
            syncTag(xtream("http://h.example:80", user = "")).also { assertNull(it) },
        )
    }

    @Test fun tagNeverContainsTheLogin() {
        val p = playlist(PlaylistType.XTREAM, server = "http://tvhost.example:8080", user = "alicelogin", mac = "00:1A:79:AA:BB:CC")
        val tag = syncTag(p)!!
        assertEquals(16, tag.length)
        assertTrue(tag.all { it in '0'..'9' || it in 'a'..'f' })
        for (secret in listOf("alicelogin", "tvhost", "8080", "secret-pass", "00:1A", "001a79")) {
            assertFalse(secret, tag.contains(secret, ignoreCase = true))
        }
        val portal = syncTag(playlist(PlaylistType.STALKER, url = "http://portalhost.example/c/", mac = "00:1A:79:AA:BB:CC"))!!
        assertFalse(portal.contains("portalhost"))
        assertFalse(portal.contains("aabbcc", ignoreCase = true))
    }
}
