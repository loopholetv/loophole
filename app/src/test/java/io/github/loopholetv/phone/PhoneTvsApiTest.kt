package io.github.loopholetv.phone

import io.github.loopholetv.cast.CastAnnounce
import io.github.loopholetv.cast.CastPeer
import io.github.loopholetv.cast.CastStatus
import io.github.loopholetv.cast.PeerTable
import io.github.loopholetv.cast.net.HttpRequest
import io.github.loopholetv.cast.net.HttpResponse
import io.github.loopholetv.cast.net.LocalHttpServer
import io.github.loopholetv.data.settings.ParentalSettings
import io.github.loopholetv.link.LinkController
import io.github.loopholetv.link.LinkFailure
import io.github.loopholetv.link.LinkGroup
import io.github.loopholetv.link.LinkGroupStore
import io.github.loopholetv.link.LinkState
import io.github.loopholetv.link.LinkView
import io.github.loopholetv.link.LinkedTv
import io.github.loopholetv.link.groupTag
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private class MemoryGroupStore : LinkGroupStore {
    private val state = MutableStateFlow<LinkGroup?>(null)
    override val group: StateFlow<LinkGroup?> get() = state
    override val loaded: StateFlow<Boolean> = MutableStateFlow(true)
    override suspend fun load(): LinkGroup? = state.value
    override suspend fun save(group: LinkGroup?) {
        state.value = group
    }
}

/** A link whose state the test sets, for the mapping of each state. */
private class FakeLink : LinkView {
    val flow = MutableStateFlow<LinkState>(LinkState.Idle)
    override val state: StateFlow<LinkState> get() = flow
    override val groupTag: StateFlow<String?> = MutableStateFlow(null)
    val started = AtomicInteger()
    val cancelled = AtomicInteger()

    /** Which ceremony runs now; a new object for each start, or null. */
    @Volatile override var ceremony: Any? = null

    /** A code already sent: cancelling changes nothing. */
    @Volatile var ignoreCancel = false
    val codes = ArrayList<String>()
    override fun start(peer: CastPeer) {
        started.incrementAndGet()
        ceremony = Any()
        flow.value = LinkState.Working
    }
    override fun submitCode(code: String) {
        codes += code
    }
    override fun showCode() {}
    override fun decline() {}
    override fun cancel() {
        cancelled.incrementAndGet()
        if (ignoreCancel) return
        ceremony = null
        flow.value = LinkState.Idle
    }
}

@RunWith(RobolectricTestRunner::class)
class PhoneTvsApiTest {
    private val loopback = InetAddress.getByName("127.0.0.1") as Inet4Address
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val http = OkHttpClient.Builder().readTimeout(30, TimeUnit.SECONDS).retryOnConnectionFailure(false).build()
    private val closers = ArrayList<() -> Unit>()
    @Volatile private var now = 1_000_000L

    @After fun tearDown() {
        closers.forEach { runCatching(it) }
        scope.cancel()
        http.dispatcher.executorService.shutdown()
        http.connectionPool.evictAll()
    }

    private fun house(id: String, vararg members: Pair<String, String>) =
        LinkGroup(id, ByteArray(32) { (it * 7 + id.length).toByte() }, members.map { LinkedTv(it.first, it.second, 5L) })

    /** A phone paired with a TV's phone server. */
    private inner class Phone(val tv: PhoneSide, name: String = "phone") {
        val jar = MemoryCookieJar()
        val client = OkHttpClient.Builder().cookieJar(jar).readTimeout(30, TimeUnit.SECONDS).retryOnConnectionFailure(false).build()

        init {
            tv.pairing.open()
            call("POST", "/api/pair", """{"code":"${tv.pairing.code.value}"}""").also { assertEquals(name, 200, it.first) }
        }

        fun call(method: String, path: String, body: String? = null): Pair<Int, String> {
            val builder = Request.Builder().url("http://127.0.0.1:${tv.port}$path").header("X-Loophole", "1")
            if (method == "GET") builder.get() else builder.method(method, (body ?: "{}").toRequestBody("application/json".toMediaType()))
            return client.newCall(builder.build()).execute().use { it.code to it.body.string() }
        }

        fun json(method: String, path: String, body: String? = null): JSONObject = JSONObject(call(method, path, body).second)
    }

    /** The paired TV's phone server with the TV list route. */
    private inner class PhoneSide(
        val link: LinkView,
        val peers: () -> List<CastPeer>,
        val store: LinkGroupStore,
        val parentalSettings: () -> ParentalSettings = { ParentalSettings() },
    ) {
        val phoneHttp = LocalHttpServer(scope, maxPerRemote = 8)
        val pairingStore = InMemoryPairingStore()
        val pairing = PhonePairing(pairingStore, System::currentTimeMillis)
        val phone = PhoneServer(
            scope = scope,
            server = phoneHttp,
            pairing = pairing,
            store = pairingStore,
            lanAddress = { loopback },
            watchNetwork = { AutoCloseable { } },
            asset = { null },
            tvName = { "Living room" },
            parental = PhoneParental(
                ready = { },
                settings = { parentalSettings() },
                matches = { it == PIN },
                clock = { now },
            ),
        )
        val port: Int

        init {
            TvsApi(
                selfId = { "tv-a" },
                selfName = { "Living room" },
                peers = peers,
                group = { store.group.value },
                link = link,
            ).register(phone)
            phone.onForeground(true)
            port = runBlocking { withTimeout(5_000) { phone.address.first { it != null }!!.port } }
            closers += { phone.onForeground(false) }
            closers += { phoneHttp.stop() }
        }
    }

    private fun peer(id: String, name: String, grp: String? = null, sync: Int = CastAnnounce.SYNC_VERSION) =
        CastPeer(id, name, "127.0.0.1", 1, CastStatus.IDLE, true, null, null, null, 0, sync = sync, grp = grp)

    private fun fakeSide(peers: List<CastPeer>, group: LinkGroup? = null, link: FakeLink = FakeLink(), parental: () -> ParentalSettings = { ParentalSettings() }): PhoneSide {
        val store = MemoryGroupStore()
        runBlocking { store.save(group) }
        return PhoneSide(link, { peers }, store, parental)
    }

    // The list.

    @Test fun listsSelfLinkedAndUnlinked() {
        val tag = groupTag("h1")
        val side = fakeSide(
            listOf(peer("tv-b", "Bedroom", tag), peer("tv-d", "Den"), peer("tv-e", "Garage", "deadbeef"), peer("tv-a", "Living room", tag)),
            house("h1", "tv-a" to "Living room", "tv-b" to "Old bedroom name", "tv-c" to "Kitchen"),
        )
        val body = Phone(side).json("GET", "/api/tvs")
        assertEquals("tv-a", body.getJSONObject("self").getString("id"))
        assertEquals("Living room", body.getJSONObject("self").getString("name"))
        val tvs = body.getJSONArray("tvs")
        assertEquals(2, tvs.length())
        // The announced name wins over the stored one.
        assertEquals("tv-b", tvs.getJSONObject(0).getString("id"))
        assertEquals("Bedroom", tvs.getJSONObject(0).getString("name"))
        assertTrue(tvs.getJSONObject(0).getBoolean("online"))
        assertEquals("tv-c", tvs.getJSONObject(1).getString("id"))
        assertEquals("Kitchen", tvs.getJSONObject(1).getString("name"))
        assertFalse(tvs.getJSONObject(1).getBoolean("online"))
        val unlinked = body.getJSONArray("unlinked")
        assertEquals(listOf("tv-d", "tv-e"), (0 until unlinked.length()).map { unlinked.getJSONObject(it).getString("id") }.sorted())
        assertEquals("Den", (0 until unlinked.length()).map { unlinked.getJSONObject(it) }.first { it.getString("id") == "tv-d" }.getString("name"))
    }

    @Test fun offTvsShowOffline() {
        val tag = groupTag("h1")
        // tv-b announces no group (it left), tv-c announces another one, tv-d is not on the network.
        val side = fakeSide(
            listOf(peer("tv-b", "Bedroom"), peer("tv-c", "Kitchen", "deadbeef")),
            house("h1", "tv-b" to "Bedroom", "tv-c" to "Kitchen", "tv-d" to "Den"),
        )
        val tvs = Phone(side).json("GET", "/api/tvs").getJSONArray("tvs")
        assertEquals(3, tvs.length())
        for (i in 0 until 3) assertFalse(tvs.getJSONObject(i).getString("id"), tvs.getJSONObject(i).getBoolean("online"))
        assertEquals(groupTag("h1"), tag)
    }

    @Test fun aTvWithoutAGroupListsNobodyAsLinked() {
        val side = fakeSide(listOf(peer("tv-d", "Den"), peer("tv-e", "Garage", "deadbeef")))
        val body = Phone(side).json("GET", "/api/tvs")
        assertEquals(0, body.getJSONArray("tvs").length())
        assertEquals(2, body.getJSONArray("unlinked").length())
    }

    @Test fun oldTvIsNotListedAsLinkable() {
        val link = FakeLink()
        val side = fakeSide(listOf(peer("tv-old", "Old TV", sync = 0)), link = link)
        val phone = Phone(side)
        assertEquals(0, phone.json("GET", "/api/tvs").getJSONArray("unlinked").length())
        val (code, body) = phone.call("POST", "/api/tvs/link", """{"id":"tv-old"}""")
        assertEquals(404, code)
        assertEquals("unknown_tv", JSONObject(body).getString("error"))
        assertEquals(0, link.started.get())
    }

    @Test fun aTvAlreadyInTheGroupCannotBeLinkedAgain() {
        val tag = groupTag("h1")
        val link = FakeLink()
        val side = fakeSide(listOf(peer("tv-b", "Bedroom", tag)), house("h1", "tv-b" to "Bedroom"), link)
        assertEquals(404, Phone(side).call("POST", "/api/tvs/link", """{"id":"tv-b"}""").first)
        assertEquals(0, link.started.get())
    }

    // Starting.

    @Test fun unpairedPhoneGets401() {
        val side = fakeSide(listOf(peer("tv-d", "Den")))
        val stranger = OkHttpClient()
        for ((method, path) in listOf("GET" to "/api/tvs", "GET" to "/api/tvs/link", "POST" to "/api/tvs/link", "POST" to "/api/tvs/link/code", "POST" to "/api/tvs/link/cancel")) {
            val b = Request.Builder().url("http://127.0.0.1:${side.port}$path").header("X-Loophole", "1")
            if (method == "GET") b.get() else b.post("""{"id":"tv-d","code":"1234"}""".toRequestBody("application/json".toMediaType()))
            stranger.newCall(b.build()).execute().use { assertEquals("$method $path", 401, it.code) }
        }
        assertEquals(0, (side.link as FakeLink).started.get())
        stranger.dispatcher.executorService.shutdown()
    }

    @Test fun startingAsksTheParentalPinWhenThereIsOne() {
        val link = FakeLink()
        val side = fakeSide(listOf(peer("tv-d", "Den")), link = link, parental = { ParentalSettings("hash", "salt", 15) })
        val phone = Phone(side)
        val (code, body) = phone.call("POST", "/api/tvs/link", """{"id":"tv-d"}""")
        assertEquals(401, code)
        assertEquals("""{"pin":true}""", body)
        assertEquals(0, link.started.get())
        assertEquals(200, phone.call("POST", "/api/pin", """{"pin":"$PIN"}""").first)
        assertEquals(202, phone.call("POST", "/api/tvs/link", """{"id":"tv-d"}""").first)
        assertEquals(1, link.started.get())
    }

    @Test fun badBodiesAreRefused() {
        val link = FakeLink()
        val side = fakeSide(listOf(peer("tv-d", "Den")), link = link)
        val phone = Phone(side)
        assertEquals(400, phone.call("POST", "/api/tvs/link", """{"id":4}""").first)
        assertEquals(400, phone.call("POST", "/api/tvs/link", "not json").first)
        assertEquals(404, phone.call("POST", "/api/tvs/link", """{"id":"nobody"}""").first)
        assertEquals(0, link.started.get())
    }

    @Test fun oneLinkAtATimeAndOnlyItsPhoneSteersIt() {
        val link = FakeLink()
        val side = fakeSide(listOf(peer("tv-d", "Den"), peer("tv-e", "Garage")), link = link)
        val first = Phone(side)
        val second = Phone(side)
        assertEquals(202, first.call("POST", "/api/tvs/link", """{"id":"tv-d"}""").first)
        link.flow.value = LinkState.EnteringCode("Den", 0)
        // Another phone can't start one, see it, type its code or cancel it.
        val refused = second.call("POST", "/api/tvs/link", """{"id":"tv-e"}""")
        assertEquals(409, refused.first)
        assertEquals("busy", JSONObject(refused.second).getString("error"))
        assertEquals("busy", second.json("GET", "/api/tvs/link").getString("state"))
        assertEquals(409, second.call("POST", "/api/tvs/link/code", """{"code":"1234"}""").first)
        assertEquals(409, second.call("POST", "/api/tvs/link/cancel").first)
        assertTrue(link.codes.isEmpty())
        assertEquals(1, link.started.get())
        assertEquals(0, link.cancelled.get())
        // The phone that started it can.
        assertEquals(202, first.call("POST", "/api/tvs/link/code", """{"code":"1234"}""").first)
        assertEquals(listOf("1234"), link.codes)
        assertEquals(200, first.call("POST", "/api/tvs/link/cancel").first)
        assertEquals(1, link.cancelled.get())
    }

    @Test fun aLinkStartedAtTheTvBlocksThePhone() {
        for (state in listOf(LinkState.Working, LinkState.Waiting, LinkState.EnteringCode("Den", 0), LinkState.Requested("Den", false), LinkState.ShowingCode("Den", "1234", false))) {
            val link = FakeLink()
            link.flow.value = state
            val side = fakeSide(listOf(peer("tv-d", "Den")), link = link)
            val phone = Phone(side)
            assertEquals(state.toString(), 409, phone.call("POST", "/api/tvs/link", """{"id":"tv-d"}""").first)
            assertEquals(state.toString(), "busy", phone.json("GET", "/api/tvs/link").getString("state"))
            assertEquals(0, link.started.get())
        }
    }

    @Test fun aStartThatChangedNothingIsBusy() {
        val link = object : LinkView by FakeLink() {
            override fun start(peer: CastPeer) {}
        }
        val side = PhoneSide(link, { listOf(peer("tv-d", "Den")) }, MemoryGroupStore())
        assertEquals(409, Phone(side).call("POST", "/api/tvs/link", """{"id":"tv-d"}""").first)
    }

    @Test fun codeNeedsFourDigitsAndAWaitingTv() {
        val link = FakeLink()
        val side = fakeSide(listOf(peer("tv-d", "Den")), link = link)
        val phone = Phone(side)
        phone.call("POST", "/api/tvs/link", """{"id":"tv-d"}""")
        // Still connecting.
        assertEquals(409, phone.call("POST", "/api/tvs/link/code", """{"code":"1234"}""").first)
        link.flow.value = LinkState.EnteringCode("Den", 0)
        for (bad in listOf("123", "12345", "12a4", "")) {
            assertEquals(bad, 400, phone.call("POST", "/api/tvs/link/code", """{"code":"$bad"}""").first)
        }
        assertEquals(400, phone.call("POST", "/api/tvs/link/code", """{"code":1234}""").first)
        assertTrue(link.codes.isEmpty())
    }

    // What the poll says.

    @Test fun pollsSayWhereTheLinkStands() {
        val link = FakeLink()
        val side = fakeSide(listOf(peer("tv-d", "Den")), link = link)
        val phone = Phone(side)
        assertEquals("idle", phone.json("GET", "/api/tvs/link").getString("state"))
        phone.call("POST", "/api/tvs/link", """{"id":"tv-d"}""")
        assertEquals("working", phone.json("GET", "/api/tvs/link").getString("state"))

        link.flow.value = LinkState.EnteringCode("Den", 0)
        phone.json("GET", "/api/tvs/link").let {
            assertEquals("showing_code", it.getString("state"))
            assertEquals(3, it.getInt("left"))
            assertFalse(it.has("leaves"))
        }
        link.flow.value = LinkState.EnteringCode("Den", 1)
        phone.json("GET", "/api/tvs/link").let {
            assertEquals("wrong", it.getString("state"))
            assertEquals(2, it.getInt("left"))
        }
        link.flow.value = LinkState.EnteringCode("Den", 0, otherLeaves = true)
        phone.json("GET", "/api/tvs/link").let {
            assertEquals("showing_code", it.getString("state"))
            assertTrue(it.getBoolean("leaves"))
        }
        link.flow.value = LinkState.Waiting
        assertEquals("waiting", phone.json("GET", "/api/tvs/link").getString("state"))

        // A result is told once, then the TV is cleared.
        link.flow.value = LinkState.Done("Den")
        assertEquals("done", phone.json("GET", "/api/tvs/link").getString("state"))
        assertEquals(1, link.cancelled.get())
        assertEquals("idle", phone.json("GET", "/api/tvs/link").getString("state"))
    }

    @Test fun aFailureCarriesItsReason() {
        for ((failure, wire) in LinkFailure.entries.map { it to it.name.lowercase() }) {
            val link = FakeLink()
            val side = fakeSide(listOf(peer("tv-d", "Den")), link = link)
            val phone = Phone(side)
            phone.call("POST", "/api/tvs/link", """{"id":"tv-d"}""")
            link.flow.value = LinkState.Failed(failure)
            val body = phone.json("GET", "/api/tvs/link")
            assertEquals("failed", body.getString("state"))
            assertEquals(wire, body.getString("reason"))
        }
    }

    @Test fun aLinkEndedFromTheTvReadsAsIdle() {
        val link = FakeLink()
        val phone = Phone(fakeSide(listOf(peer("tv-d", "Den")), link = link))
        phone.call("POST", "/api/tvs/link", """{"id":"tv-d"}""")
        link.flow.value = LinkState.Idle
        assertEquals("idle", phone.json("GET", "/api/tvs/link").getString("state"))
        // Nobody owns a link now: the phone can't type a code into whatever starts next.
        link.flow.value = LinkState.EnteringCode("Den", 0)
        assertEquals("busy", phone.json("GET", "/api/tvs/link").getString("state"))
        assertEquals(409, phone.call("POST", "/api/tvs/link/code", """{"code":"1234"}""").first)
    }

    @Test fun aTvRefusalOnADirectRouteIsMarkedOwnAndAForwardedOneIsNot() {
        val side = fakeSide(emptyList())
        side.phone.api("GET", "/api/needpin") { _, res -> res.sendPinRequired() }
        val phone = Phone(side)
        val direct = phone.client.newCall(Request.Builder().url("http://127.0.0.1:${side.port}/api/needpin").build()).execute()
        direct.use {
            assertEquals(401, it.code)
            assertEquals("1", it.header("X-Loophole-Own"))
        }
        val out = Captured()
        runBlocking { side.phone.serveForwarded(HttpRequest("GET", "/api/needpin", emptyMap(), emptyMap(), loopback), out, "hash") }
        assertEquals(401, out.code)
        assertFalse(out.headers.keys.any { it.equals("X-Loophole-Own", ignoreCase = true) })
    }

    @Test fun startRefusedForAPinCarriesTheOwnMark() {
        val side = fakeSide(listOf(peer("tv-d", "Den")), parental = { ParentalSettings("hash", "salt", 15) })
        val phone = Phone(side)
        phone.client.newCall(
            Request.Builder().url("http://127.0.0.1:${side.port}/api/tvs/link").header("X-Loophole", "1")
                .post("""{"id":"tv-d"}""".toRequestBody("application/json".toMediaType())).build(),
        ).execute().use {
            assertEquals(401, it.code)
            assertEquals("1", it.header("X-Loophole-Own"))
        }
    }

    @Test fun aLinkTheTvEndedAndThenStartedItselfIsNotThePhones() {
        val link = FakeLink()
        val side = fakeSide(listOf(peer("tv-d", "Den")), link = link)
        val phone = Phone(side)
        phone.call("POST", "/api/tvs/link", """{"id":"tv-d"}""")
        // The TV ends it and starts its own, and the phone never polled in between.
        link.ceremony = null
        link.flow.value = LinkState.Failed(LinkFailure.CANCELLED)
        link.ceremony = Any()
        link.flow.value = LinkState.EnteringCode("Den", 0)
        assertEquals("busy", phone.json("GET", "/api/tvs/link").getString("state"))
        assertEquals(409, phone.call("POST", "/api/tvs/link/code", """{"code":"1234"}""").first)
        assertEquals(409, phone.call("POST", "/api/tvs/link/cancel").first)
        assertTrue(link.codes.isEmpty())
        assertEquals(0, link.cancelled.get())
    }

    @Test fun cancellingWhileACodeIsInFlightKeepsTheLink() {
        val link = FakeLink()
        val phone = Phone(fakeSide(listOf(peer("tv-d", "Den")), link = link))
        phone.call("POST", "/api/tvs/link", """{"id":"tv-d"}""")
        link.ignoreCancel = true
        val (code, body) = phone.call("POST", "/api/tvs/link/cancel")
        assertEquals(200, code)
        assertEquals("working", JSONObject(body).getString("state"))
        // Still the phone's.
        assertEquals("working", phone.json("GET", "/api/tvs/link").getString("state"))
        link.ignoreCancel = false
        assertEquals("idle", JSONObject(phone.call("POST", "/api/tvs/link/cancel").second).getString("state"))
    }

    // Not through another TV.

    @Test fun linkRoutesAreRefusedWhenForwarded() {
        assertFalse(forwardedRestAllowed("tvs"))
        assertFalse(forwardedRestAllowed("tvs/link"))
        assertFalse(forwardedRestAllowed("TVS/link/code"))
        assertFalse(forwardedRestAllowed("%74vs/link"))
        assertFalse(forwardedRestAllowed("%2574vs"))

        val link = FakeLink()
        val side = fakeSide(listOf(peer("tv-d", "Den")), link = link)
        val phone = Phone(side)
        for ((method, path) in listOf(
            "GET" to "/api/tv/tv-b/tvs", "GET" to "/api/tv/tv-b/tvs/link", "POST" to "/api/tv/tv-b/tvs/link",
            "POST" to "/api/tv/tv-b/tvs/link/code", "POST" to "/api/tv/tv-b/tvs/link/cancel",
        )) {
            val (code, body) = phone.call(method, path, """{"id":"tv-d","code":"1234"}""")
            assertEquals("$method $path", 403, code)
            assertEquals("not_forwarded", JSONObject(body).getString("error"))
        }
        assertEquals(0, link.started.get())

        // And a TV that was sent such a request refuses it too.
        for ((method, path) in listOf("GET" to "/api/tvs", "POST" to "/api/tvs/link", "POST" to "/api/tvs/link/code", "GET" to "/api/tvs/link")) {
            val out = Captured()
            runBlocking { side.phone.serveForwarded(HttpRequest(method, path, emptyMap(), emptyMap(), loopback), out, "hash") }
            assertEquals("$method $path", 403, out.code)
            assertEquals("not_forwarded", JSONObject(out.text()).getString("error"))
        }
        assertEquals(0, link.started.get())
    }

    private class Captured : HttpResponse {
        var code = 0
        var headers: Map<String, String> = emptyMap()
        val out = ByteArrayOutputStream()
        override fun start(code: Int, contentType: String?, length: Long?, headers: Map<String, String>) {
            this.code = code
            this.headers = headers
        }
        override val body: OutputStream get() = out
        fun text() = out.toString("UTF-8")
    }

    // The real ceremony, against another TV.

    private inner class Ceremony(code: String = "4321") {
        val storeA = MemoryGroupStore()
        val tableA = PeerTable("tv-a", { now }, expiryMs = Long.MAX_VALUE / 4)
        val serverA = LocalHttpServer(scope)
        val a = LinkController(
            scope = scope, server = serverA, table = tableA, http = http, store = storeA,
            selfId = { "tv-a" }, selfName = { "Living room" }, clock = { now }, isLocal = { true }, waitRetryMs = 100,
        ).also { it.register() }
        val storeB = MemoryGroupStore()
        val tableB = PeerTable("tv-b", { now }, expiryMs = Long.MAX_VALUE / 4)
        val serverB = LocalHttpServer(scope)
        val b = LinkController(
            scope = scope, server = serverB, table = tableB, http = http, store = storeB,
            selfId = { "tv-b" }, selfName = { "Bedroom" }, clock = { now }, isLocal = { true }, newCode = { code },
        ).also { it.register() }
        val portB: Int
        val side: PhoneSide
        val phone: Phone

        init {
            portB = serverB.start(listOf(loopback))
            val portA = serverA.start(listOf(loopback))
            closers += { serverB.stop() }
            closers += { serverA.stop() }
            tableA.seen(CastAnnounce("tv-b", "Bedroom", portB, CastStatus.IDLE, true, null, null, null, seq = 1, setup = 2, sync = CastAnnounce.SYNC_VERSION), "127.0.0.1")
            tableB.seen(CastAnnounce("tv-a", "Living room", portA, CastStatus.IDLE, true, null, null, null, seq = 1, setup = 2, sync = CastAnnounce.SYNC_VERSION), "127.0.0.1")
            side = PhoneSide(a, { tableA.peers.value }, storeA)
            phone = Phone(side)
        }

        fun poll(timeoutMs: Long = 30_000, until: (JSONObject) -> Boolean): JSONObject {
            val end = System.currentTimeMillis() + timeoutMs
            while (true) {
                val body = phone.json("GET", "/api/tvs/link")
                if (until(body)) return body
                check(body.getString("state") != "failed") { "failed: ${body.optString("reason")}" }
                check(System.currentTimeMillis() < end) { "timed out in ${body.getString("state")}" }
                Thread.sleep(25)
            }
        }

        /** The request is on the other TV's prompt: its person agrees, and the code shows. */
        fun agree() {
            runBlocking { withTimeout(30_000) { b.state.first { it is LinkState.Requested || it is LinkState.ShowingCode } } }
            b.showCode()
        }

        fun type(code: String) = assertEquals(202, phone.call("POST", "/api/tvs/link/code", """{"code":"$code"}""").first)
    }

    @Test fun linkFromPhoneRunsTheCeremony() {
        val c = Ceremony()
        assertNull(c.storeA.group.value)
        assertEquals(1, c.phone.json("GET", "/api/tvs").getJSONArray("unlinked").length())
        assertEquals(202, c.phone.call("POST", "/api/tvs/link", """{"id":"tv-b"}""").first)
        // Nothing is linked until the other TV's person agrees on its own screen.
        c.poll { it.getString("state") == "showing_code" }
        assertNull(c.storeB.group.value)
        c.agree()
        c.type("4321")
        assertEquals("done", c.poll { it.getString("state") == "done" }.getString("state"))
        val mine = c.storeA.group.value
        val theirs = c.storeB.group.value
        assertNotNull(mine)
        assertNotNull(theirs)
        assertEquals(mine!!.id, theirs!!.id)
        // The phone now lists it as linked (once it announces the group), and nothing is left running.
        c.tableA.seen(
            CastAnnounce("tv-b", "Bedroom", c.portB, CastStatus.IDLE, true, null, null, null, seq = 2, setup = 2, sync = CastAnnounce.SYNC_VERSION, grp = groupTag(mine.id)),
            "127.0.0.1",
        )
        val listed = c.phone.json("GET", "/api/tvs")
        assertEquals("tv-b", listed.getJSONArray("tvs").getJSONObject(0).getString("id"))
        assertEquals(0, listed.getJSONArray("unlinked").length())
        assertEquals("idle", c.phone.json("GET", "/api/tvs/link").getString("state"))
        assertEquals(LinkState.Idle, c.a.state.value)
    }

    @Test fun aCodeTypedBeforeThePersonAgreesWaits() {
        val c = Ceremony()
        assertEquals(202, c.phone.call("POST", "/api/tvs/link", """{"id":"tv-b"}""").first)
        c.poll { it.getString("state") == "showing_code" }
        c.type("4321")
        c.poll { it.getString("state") == "waiting" }
        assertNull(c.storeB.group.value)
        c.agree()
        assertEquals("done", c.poll { it.getString("state") == "done" }.getString("state"))
        assertNotNull(c.storeB.group.value)
    }

    @Test fun threeWrongCodesFail() {
        val c = Ceremony()
        c.phone.call("POST", "/api/tvs/link", """{"id":"tv-b"}""")
        c.poll { it.getString("state") == "showing_code" }
        c.agree()
        c.type("0000")
        assertEquals(2, c.poll { it.getString("state") == "wrong" }.getInt("left"))
        c.type("0001")
        assertEquals(1, c.poll { it.getString("state") == "wrong" && it.getInt("left") == 1 }.getInt("left"))
        c.type("0002")
        val failed = c.poll { it.getString("state") == "failed" }
        assertEquals("wrong_codes", failed.getString("reason"))
        assertNull(c.storeA.group.value)
        assertNull(c.storeB.group.value)
        // The other TV burnt the request too: the right code no longer links.
        assertEquals("idle", c.phone.json("GET", "/api/tvs/link").getString("state"))
        assertEquals(409, c.phone.call("POST", "/api/tvs/link/code", """{"code":"4321"}""").first)
        assertNull(c.storeB.group.value)
    }

    @Test fun cancellingFromThePhoneEndsTheLinkOnBothTvs() {
        val c = Ceremony()
        c.phone.call("POST", "/api/tvs/link", """{"id":"tv-b"}""")
        c.poll { it.getString("state") == "showing_code" }
        assertEquals(200, c.phone.call("POST", "/api/tvs/link/cancel").first)
        assertEquals("idle", c.phone.json("GET", "/api/tvs/link").getString("state"))
        runBlocking { withTimeout(30_000) { c.b.state.first { it !is LinkState.Requested } } }
        assertNull(c.storeA.group.value)
        assertNull(c.storeB.group.value)
        // A new link can start.
        assertEquals(202, c.phone.call("POST", "/api/tvs/link", """{"id":"tv-b"}""").first)
    }

    private companion object {
        const val PIN = "1234"
    }

    @Test fun linkingATvWithSync1IsAllowedAtAllFourSites() {
        val link = FakeLink()
        val side = fakeSide(listOf(peer("tv-one", "Den", sync = CastAnnounce.MIN_LINK_SYNC)), link = link)
        val phone = Phone(side)
        assertEquals(1, phone.json("GET", "/api/tvs").getJSONArray("unlinked").length())
        assertEquals(202, phone.call("POST", "/api/tvs/link", """{"id":"tv-one"}""").first)
        assertEquals(1, link.started.get())
    }

    @Test fun aTvBelowSync1IsStillTurnedAway() {
        val link = FakeLink()
        val side = fakeSide(listOf(peer("tv-old", "Old TV", sync = CastAnnounce.MIN_LINK_SYNC - 1)), link = link)
        assertEquals(404, Phone(side).call("POST", "/api/tvs/link", """{"id":"tv-old"}""").first)
        assertEquals(0, link.started.get())
    }
}
