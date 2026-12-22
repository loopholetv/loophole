package io.github.loopholetv.phone

import io.github.loopholetv.cast.net.LocalHttpServer
import io.github.loopholetv.data.db.ChannelEntity
import io.github.loopholetv.data.db.ChannelRef
import io.github.loopholetv.data.db.PlaylistEntity
import io.github.loopholetv.data.db.PlaylistType
import io.github.loopholetv.data.parental.KidsKit
import io.github.loopholetv.data.repo.ChannelEdits
import io.github.loopholetv.data.repo.ChannelOverlay
import io.github.loopholetv.data.repo.FavouritesRepository
import io.github.loopholetv.data.profile.ProfileId
import io.github.loopholetv.data.settings.SettingsLock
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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** `POST /api/parental/forgot`: only a phone paired with this TV, never forwarded, even in Kids and behind the Settings lock. */
@RunWith(RobolectricTestRunner::class)
class PhoneForgotPinTest {
    @get:Rule val tmp = TemporaryFolder()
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
    private val stranger = OkHttpClient.Builder().readTimeout(10, TimeUnit.SECONDS).retryOnConnectionFailure(false).build()

    @Volatile private var now = 1_000_000L
    private lateinit var kit: KidsKit
    private lateinit var edits: ChannelEdits
    private lateinit var phone: PhoneServer
    private var port = 0
    private var playlist = 0L

    @Before fun setUp() {
        kit = KidsKit(tmp.root) { now }
        edits = ChannelEdits(kit.db, ChannelOverlay(kit.db))
        phone = PhoneServer(
            scope = scope,
            server = http,
            pairing = pairing,
            store = store,
            lanAddress = { loopback },
            watchNetwork = { AutoCloseable { } },
            asset = { null },
            tvName = { "Living room" },
            parental = PhoneParental(
                settings = { kit.store.current().parental },
                matches = { kit.lock.matches(it) },
                allowUnlock = { !kit.lock.kids },
                forgot = { kit.lock.removeAll() },
                clock = { now },
            ),
        )
        playlist = runBlocking {
            val id = kit.db.playlistDao().insert(
                PlaylistEntity(
                    name = "P", type = PlaylistType.M3U, url = null, xtreamServer = null, xtreamUser = null, xtreamPass = null,
                    epgUrlsFromSource = "", manualEpgUrl = null, lastRefreshedAt = null, lastError = null,
                ),
            )
            kit.db.channelDao().insertAll(listOf(channel(id, "a"), channel(id, "b")))
            id
        }
        ChannelsApi(kit.db, edits, FavouritesRepository(kit.db)) { ProfileId.MAIN }.register(phone)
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
        stranger.dispatcher.executorService.shutdown()
        kit.close()
    }

    private fun channel(playlist: Long, key: String) = ChannelEntity(
        playlistId = playlist, key = key, number = 1, name = "Name $key", streamUrl = "http://s.example.test/$key",
        logo = null, groupTitle = "News", groupOrder = 0, sortOrder = 1, tvgId = null, tvgName = null,
        userAgent = null, referrer = null, catchupType = null, catchupDays = null, catchupSource = null,
        epgChannelId = null,
    )

    private fun url(path: String) = "http://127.0.0.1:$port$path"

    private fun post(path: String, body: String = "{}", with: OkHttpClient = client, cookie: String? = null) = with.newCall(
        Request.Builder().url(url(path)).post(body.toRequestBody("application/json".toMediaType()))
            .header("X-Loophole", "1").apply { if (cookie != null) header("Cookie", cookie) }.build(),
    ).execute()

    private fun forgot(with: OkHttpClient = client, cookie: String? = null): Pair<Int, String> =
        post("/api/parental/forgot", with = with, cookie = cookie).use { it.code to it.body.string() }

    private fun hasPin() = runBlocking { kit.lock.hasPin() }

    private fun setUpPinAndLocks(settingsLock: SettingsLock = SettingsLock.OFF) = runBlocking {
        kit.lock.setPin(KidsKit.PIN)
        kit.store.update { it.copy(parental = it.parental.copy(settingsLock = settingsLock)) }
        edits.setLocked(ChannelRef(playlist, "a"), true)
        edits.setGroupLocked(playlist, "News", true)
        kit.lock.relock()
    }

    private fun intoKids(): Unit = runBlocking {
        val kid = kit.make("Kid", kids = true)
        kit.session.load()
        kit.binding.start()
        kit.session.switchTo(kid)
        assertTrue(kit.lock.kids)
    }

    @Test fun forgotWithoutAPairingTokenIs401() {
        setUpPinAndLocks()
        assertEquals(401 to """{"error":"not_paired"}""", forgot(stranger))
        assertTrue("nothing changed", hasPin())
        assertFalse(runBlocking { kit.db.lockDao().lockedChannels().first() }.isEmpty())
    }

    @Test fun forgotWithAWrongOrExpiredTokenIs401() {
        setUpPinAndLocks()
        assertEquals(401, forgot(stranger, "$PHONE_COOKIE=notatoken").first)
        // The phone is forgotten: its old cookie is a token the TV no longer knows.
        post("/api/forget").close()
        assertEquals(401, forgot().first)
        assertTrue(hasPin())
    }

    @Test fun aForwardedForgotIs403NotForwarded() {
        setUpPinAndLocks()
        // A phone paired with another TV reaches this one only through that TV, which refuses the name.
        for (rest in listOf("parental/forgot", "parental", "PARENTAL/forgot", "%70arental/forgot", "%2570arental/forgot")) {
            post("/api/tv/tv-b/$rest").use {
                assertEquals(rest, 403, it.code)
                assertEquals("""{"error":"not_forwarded"}""", it.body.string())
            }
            assertFalse(rest, forwardedRestAllowed(rest))
        }
        assertTrue(hasPin())
    }

    @Test fun forgotWorksWhileTheTvIsInKids() {
        setUpPinAndLocks()
        intoKids()
        assertEquals(200 to "", forgot())
        assertFalse(hasPin())
    }

    @Test fun forgotWorksWithTheSettingsLockOn() {
        setUpPinAndLocks(SettingsLock.ALL)
        // The Settings lock closes the other routes to this phone...
        client.newCall(Request.Builder().url(url("/api/channels?playlist=$playlist")).build()).execute().use {
            assertEquals(401, it.code)
            assertTrue(it.body.string().contains("pin"))
        }
        // ...but not this one, and the phone never entered the PIN.
        assertEquals(200 to "", forgot())
        assertFalse(hasPin())
    }

    @Test fun forgotRemovesThePinAndEveryLockAndLeavesKidsFlags() {
        setUpPinAndLocks(SettingsLock.ALL)
        val kid = kit.make("Kid", kids = true)
        assertEquals(200 to "", forgot())
        assertFalse(hasPin())
        assertEquals(SettingsLock.OFF, runBlocking { kit.store.current().parental.settingsLock })
        assertTrue(runBlocking { kit.db.lockDao().lockedChannels().first() }.isEmpty())
        assertTrue(runBlocking { kit.db.lockDao().lockedGroups().first() }.isEmpty())
        assertTrue("the stored Kids flag stays", runBlocking { kit.repo.rowsNow() }.single { it.id == kid.value }.kids)
    }

    @Test fun forgotClearsKidsAtExit() {
        setUpPinAndLocks()
        intoKids()
        assertTrue(kit.lock.kidsAtExit)
        assertEquals(200, forgot().first)
        assertFalse(kit.lock.kidsAtExit)
        assertFalse(kit.lock.kids)
        assertFalse(runBlocking { kit.store.current().kidsAtExit })
    }

    @Test fun forgotIsRateLimitedLikeThePinPad() {
        setUpPinAndLocks()
        repeat(5) { assertEquals(200, forgot().first) }
        assertEquals(429 to """{"wait":30}""", forgot())
        now += 31_000L
        assertEquals(200, forgot().first)
    }

    @Test fun forgotReplyBodiesNameNoPinOrItem() {
        setUpPinAndLocks()
        val answers = listOf(forgot(stranger), forgot(), post("/api/tv/tv-b/parental/forgot").use { it.code to it.body.string() })
        for ((_, body) in answers) {
            for (secret in listOf(KidsKit.PIN, "Name a", "Name b", "News", "Kid")) {
                assertFalse("$secret in $body", body.contains(secret))
            }
        }
        assertEquals("", answers[1].second)
    }
}
