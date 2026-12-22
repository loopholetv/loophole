package io.github.loopholetv.phone

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.squareup.moshi.Moshi
import io.github.loopholetv.cast.net.LocalHttpServer
import io.github.loopholetv.data.db.AppDatabase
import io.github.loopholetv.data.db.ChannelEntity
import io.github.loopholetv.data.db.ProfileEntity
import io.github.loopholetv.data.profile.Profile
import io.github.loopholetv.data.profile.ProfileId
import io.github.loopholetv.data.repo.ChannelEdits
import io.github.loopholetv.data.repo.ChannelOverlay
import io.github.loopholetv.data.repo.FavouritesRepository
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ChannelsApiTest {
    private val loopback = InetAddress.getByName("127.0.0.1") as Inet4Address
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val store = InMemoryPairingStore()
    private val pairing = PhonePairing(store, System::currentTimeMillis)
    private val http = LocalHttpServer(scope, maxPerRemote = 4)
    private val client = OkHttpClient.Builder()
        .cookieJar(MemoryCookieJar())
        .readTimeout(10, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()
    private val phone = PhoneServer(
        scope = scope,
        server = http,
        pairing = pairing,
        store = store,
        lanAddress = { loopback },
        watchNetwork = { AutoCloseable { } },
        asset = { null },
        tvName = { "Living room" },
    )

    private lateinit var db: AppDatabase
    private lateinit var favourites: FavouritesRepository
    private var p = 0L
    private var port = 0
    @Volatile private var active = ProfileId.MAIN
    @Volatile private var switchAfterRead = false
    @Volatile private var live: List<Profile> = listOf(Profile(ProfileId.MAIN, null, 0, false, 0L))

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        favourites = FavouritesRepository(db)
        p = runBlocking {
            val id = db.playlistDao().insert(
                io.github.loopholetv.data.db.PlaylistEntity(
                    name = "P", type = io.github.loopholetv.data.db.PlaylistType.M3U, url = null, xtreamServer = null,
                    xtreamUser = null, xtreamPass = null, epgUrlsFromSource = "", manualEpgUrl = null,
                    lastRefreshedAt = null, lastError = null,
                ),
            )
            db.channelDao().insertAll(
                listOf(
                    ch(id, "a", 1, "News", 0), ch(id, "b", 2, "News", 0), ch(id, "c", 3, "News", 0),
                    ch(id, "d", 1, "Sport", 1), ch(id, "e", 2, "Sport", 1),
                ),
            )
            id
        }
        ChannelsApi(db, ChannelEdits(db, ChannelOverlay(db)), favourites, profiles = { live }) {
            val now = active
            if (switchAfterRead) active = anna
            now
        }.register(phone)
        phone.onForeground(true)
        port = runBlocking { withTimeout(5_000) { phone.address.first { it != null }!!.port } }
        pairing.open()
        post("/api/pair", """{"code":"${pairing.code.value}"}""").use { assertEquals(200, it.code) }
    }

    @After fun tearDown() {
        phone.onForeground(false)
        http.stop()
        scope.cancel()
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
        db.close()
    }

    private fun ch(playlist: Long, key: String, number: Int, group: String, order: Int) = ChannelEntity(
        playlistId = playlist, key = key, number = number, name = "Name $key", streamUrl = "http://s.example.test/$key",
        logo = null, groupTitle = group, groupOrder = order, sortOrder = number, tvgId = null, tvgName = null,
        userAgent = null, referrer = null, catchupType = null, catchupDays = null, catchupSource = null,
        epgChannelId = null,
    )

    private fun url(path: String) = "http://127.0.0.1:$port$path"

    private fun get(path: String): Pair<Int, String> =
        client.newCall(Request.Builder().url(url(path)).build()).execute().use { it.code to it.body.string() }

    private fun post(path: String, body: String) = client.newCall(
        Request.Builder().url(url(path)).post(body.toRequestBody("application/json".toMediaType()))
            .header("X-Loophole", "1").build(),
    ).execute()

    private fun postFor(path: String, body: String): Pair<Int, String> = post(path, body).use { it.code to it.body.string() }

    @Suppress("UNCHECKED_CAST")
    private fun rows(path: String): List<Map<String, Any?>> =
        (anyJson.fromJson(get(path).second) as Map<String, Any?>)["rows"] as List<Map<String, Any?>>

    private fun keys(path: String) = rows(path).map { it["key"] }

    private fun channel(key: String) = runBlocking { db.overlayDao().channelByKey(p, key)!! }

    @Test fun listsChannelsAndGroups() {
        assertEquals(listOf("a", "b", "c", "d", "e"), keys("/api/channels?playlist=$p"))
        assertEquals(listOf("d", "e"), keys("/api/channels?playlist=$p&group=Sport"))
        assertEquals(listOf("a", "b"), keys("/api/channels?playlist=$p&limit=2"))
        @Suppress("UNCHECKED_CAST")
        val groups = anyJson.fromJson(get("/api/groups?playlist=$p").second) as List<Map<String, Any?>>
        assertEquals(listOf("News", "Sport"), groups.map { it["title"] })
        assertEquals(3L, (groups[0]["count"] as Number).toLong())
        assertEquals(false, groups[0]["hidden"])
    }

    @Test fun morePagesAreFlagged() {
        val (_, body) = get("/api/channels?playlist=$p&limit=2")
        assertTrue(body.contains("\"more\":true"))
        assertTrue(get("/api/channels?playlist=$p&limit=2&offset=4").second.contains("\"more\":false"))
    }

    @Test fun limitIsClamped() {
        assertEquals(1, rows("/api/channels?playlist=$p&limit=0").size)
        assertEquals(1, rows("/api/channels?playlist=$p&limit=-5").size)
        assertEquals(5, rows("/api/channels?playlist=$p&limit=100000").size)
        assertEquals(5, rows("/api/channels?playlist=$p").size)
    }

    @Test fun renameShowsOnTv() {
        assertEquals(200, postFor("/api/channels/rename", """{"playlist":$p,"key":"a","name":"Morning News"}""").first)
        assertEquals("Morning News", channel("a").customName)
        assertEquals("Morning News", rows("/api/channels?playlist=$p&q=morning").single()["name"])
        assertEquals("Name a", rows("/api/channels?playlist=$p&q=morning").single()["sourceName"])
        assertFalse(rows("/api/channels?playlist=$p&q=morning").single().containsKey("logo"))
        assertEquals(200, postFor("/api/channels/rename", """{"playlist":$p,"key":"a","name":"  "}""").first)
        assertEquals(null, channel("a").customName)
    }

    @Test fun longNamesAreCutAsOnTheTv() {
        // Code points, not chars: an emoji is never cut in half.
        val long = "\uD83D\uDCFA".repeat(150) + "x".repeat(150)
        val cut = "\uD83D\uDCFA".repeat(150) + "x".repeat(50)
        assertEquals(200, postFor("/api/channels/rename", """{"playlist":$p,"key":"a","name":"$long"}""").first)
        assertEquals(cut, channel("a").customName)
        assertEquals(200, postFor("/api/groups/rename", """{"playlist":$p,"title":"News","name":"$long"}""").first)
        @Suppress("UNCHECKED_CAST")
        val groups = anyJson.fromJson(get("/api/groups?playlist=$p").second) as List<Map<String, Any?>>
        assertEquals(cut, groups.first { it["title"] == "News" }["label"])
    }

    private val anna = ProfileId.parse("0123456789abcdef")!!

    private fun addAnna(name: String? = "Anna") {
        runBlocking {
            db.profileDao().upsert(ProfileEntity(anna.value, name, 1, false, false, 1L, "n", 1L, null))
        }
        live = live + Profile(anna, name, 1, false, 1L)
    }

    @Test fun theFavouriteFlagIsPerActiveProfile() {
        addAnna()
        runBlocking { favourites.toggle(ProfileId.MAIN, channel("a")) }
        runBlocking { favourites.toggle(anna, channel("b")) }
        assertEquals(listOf("a"), rows("/api/channels?playlist=$p").filter { it["favourite"] == true }.map { it["key"] })
        active = anna
        assertEquals(listOf("b"), rows("/api/channels?playlist=$p").filter { it["favourite"] == true }.map { it["key"] })
    }

    @Test fun theListNamesTheProfileOnlyWithTwoOrMoreProfiles() {
        fun fields(): Map<String, Any?> = anyJson.fromJson(get("/api/channels?playlist=$p").second) as Map<String, Any?>
        // One profile, never renamed: no name, a count of one.
        assertEquals(null, fields()["profile"])
        assertEquals("main", fields()["profileId"])
        assertEquals(1L, (fields()["profiles"] as Number).toLong())
        addAnna()
        active = anna
        assertEquals("Anna", fields()["profile"])
        assertEquals(anna.value, fields()["profileId"])
        assertEquals(2L, (fields()["profiles"] as Number).toLong())
        active = ProfileId.MAIN
        assertEquals(null, fields()["profile"])
        assertEquals(2L, (fields()["profiles"] as Number).toLong())
    }

    @Test fun aStarForAnotherProfileIs409() {
        addAnna()
        val stale = """{"playlist":$p,"key":"b","favourite":true,"profileId":"main"}"""
        active = anna
        assertEquals(409 to """{"error":"profile_changed"}""", postFor("/api/channels/favourite", stale))
        assertFalse(runBlocking { favourites.isFavourite(ProfileId.MAIN, channel("b")) })
        assertFalse(runBlocking { favourites.isFavourite(anna, channel("b")) })
    }

    @Test fun aStaleCachedPageIsRefusedWith409() {
        // A page cached from before profiles existed sends no profileId at all.
        assertEquals(409 to """{"error":"profile_changed"}""", postFor("/api/channels/favourite", """{"playlist":$p,"key":"b","favourite":true}"""))
        assertEquals(409, postFor("/api/channels/favourite", """{"playlist":$p,"key":"b","favourite":true,"profileId":5}""").first)
        assertEquals(409, postFor("/api/channels/favourite", """{"playlist":$p,"key":"b","favourite":true,"profileId":"nonsense"}""").first)
        assertFalse(runBlocking { favourites.isFavourite(ProfileId.MAIN, channel("b")) })
    }

    @Test fun aStarLandsOnTheProfileItWasShownEvenIfTheTvSwitchesMeanwhile() {
        addAnna()
        // The profile in use changes right after the request's check reads it.
        switchAfterRead = true
        val body = """{"playlist":$p,"key":"c","favourite":true,"profileId":"main"}"""
        assertEquals(200, postFor("/api/channels/favourite", body).first)
        switchAfterRead = false
        assertTrue(runBlocking { favourites.isFavourite(ProfileId.MAIN, channel("c")) })
        assertFalse(runBlocking { favourites.isFavourite(anna, channel("c")) })
    }

    @Test fun theStarTogglesTheNamedProfilesFavourite() {
        addAnna()
        active = anna
        val body = """{"playlist":$p,"key":"c","favourite":true,"profileId":"${anna.value}"}"""
        assertEquals(200, postFor("/api/channels/favourite", body).first)
        assertTrue(runBlocking { favourites.isFavourite(anna, channel("c")) })
        assertFalse(runBlocking { favourites.isFavourite(ProfileId.MAIN, channel("c")) })
    }

    @Test fun favouriteIsIdempotent() {
        val body = """{"playlist":$p,"key":"b","favourite":true,"profileId":"main"}"""
        assertEquals(200, postFor("/api/channels/favourite", body).first)
        assertEquals(200, postFor("/api/channels/favourite", body).first)
        assertTrue(runBlocking { favourites.isFavourite(ProfileId.MAIN, channel("b")) })
        assertEquals(true, rows("/api/channels?playlist=$p&q=Name b").single()["favourite"])
        val off = """{"playlist":$p,"key":"b","favourite":false,"profileId":"main"}"""
        postFor("/api/channels/favourite", off)
        postFor("/api/channels/favourite", off)
        assertFalse(runBlocking { favourites.isFavourite(ProfileId.MAIN, channel("b")) })
    }

    @Test fun hideChannelKeepsItListed() {
        assertEquals(200, postFor("/api/channels/hidden", """{"playlist":$p,"key":"c","hidden":true}""").first)
        assertFalse(channel("c").visible)
        assertEquals(true, rows("/api/channels?playlist=$p").first { it["key"] == "c" }["hidden"])
    }

    @Test fun hideGroupHidesItsChannels() {
        assertEquals(200, postFor("/api/groups/hidden", """{"playlist":$p,"title":"Sport","hidden":true}""").first)
        assertFalse(channel("d").visible)
        assertFalse(channel("e").visible)
        assertTrue(channel("a").visible)
        @Suppress("UNCHECKED_CAST")
        val groups = anyJson.fromJson(get("/api/groups?playlist=$p").second) as List<Map<String, Any?>>
        assertEquals(true, groups.first { it["title"] == "Sport" }["hidden"])
    }

    @Test fun renameGroup() {
        assertEquals(200, postFor("/api/groups/rename", """{"playlist":$p,"title":"News","name":"Headlines"}""").first)
        @Suppress("UNCHECKED_CAST")
        val groups = anyJson.fromJson(get("/api/groups?playlist=$p").second) as List<Map<String, Any?>>
        assertEquals("Headlines", groups.first { it["title"] == "News" }["label"])
        assertEquals(true, groups.first { it["title"] == "News" }["renamed"])
    }

    @Test fun moveUsesMoveTo() {
        assertEquals(200, postFor("/api/channels/move", """{"playlist":$p,"key":"a","to":2}""").first)
        assertEquals(listOf("b", "c", "a"), keys("/api/channels?playlist=$p&group=News"))
        assertEquals(200, postFor("/api/groups/move", """{"playlist":$p,"title":"Sport","to":0}""").first)
        @Suppress("UNCHECKED_CAST")
        val groups = anyJson.fromJson(get("/api/groups?playlist=$p").second) as List<Map<String, Any?>>
        assertEquals(listOf("Sport", "News"), groups.map { it["title"] })
    }

    @Test fun unknownChannelIs404() {
        val missing = 404 to """{"error":"not_found"}"""
        assertEquals(missing, postFor("/api/channels/rename", """{"playlist":$p,"key":"zzz","name":"x"}"""))
        assertEquals(missing, postFor("/api/channels/hidden", """{"playlist":$p,"key":"zzz","hidden":true}"""))
        assertEquals(missing, postFor("/api/channels/favourite", """{"playlist":$p,"key":"zzz","favourite":true,"profileId":"main"}"""))
        assertEquals(missing, postFor("/api/channels/move", """{"playlist":$p,"key":"zzz","to":0}"""))
        assertEquals(missing, postFor("/api/groups/rename", """{"playlist":$p,"title":"zzz","name":"x"}"""))
        assertEquals(missing, postFor("/api/groups/hidden", """{"playlist":$p,"title":"zzz","hidden":true}"""))
        assertEquals(missing, postFor("/api/groups/move", """{"playlist":$p,"title":"zzz","to":0}"""))
        assertEquals(missing, postFor("/api/channels/rename", """{"playlist":999,"key":"a","name":"x"}"""))
        assertEquals(missing, get("/api/channels?playlist=999"))
        assertEquals(missing, get("/api/groups?playlist=999"))
    }

    @Test fun unknownSuffixesAre404AndBadBodiesAre400() {
        assertEquals(404, get("/api/channelsX?playlist=$p").first)
        assertEquals(404 to """{"error":"not_found"}""", get("/api/channels/rename"))
        assertEquals(404 to """{"error":"not_found"}""", postFor("/api/channels/other", "{}"))
        assertEquals(404 to """{"error":"not_found"}""", postFor("/api/groups/rename/x", "{}"))
        assertEquals(400 to """{"error":"bad_request"}""", postFor("/api/channels/hidden", """{"playlist":$p,"key":"a","hidden":"yes"}"""))
        assertEquals(400 to """{"error":"bad_request"}""", postFor("/api/channels/move", "not json"))
        assertEquals(400 to """{"error":"bad_request"}""", get("/api/channels?playlist=abc"))
        assertEquals(400 to """{"error":"bad_request"}""", get("/api/channels"))
    }

    private companion object {
        val anyJson = Moshi.Builder().build().adapter(Any::class.java)
    }
}
