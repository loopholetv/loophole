package io.github.loopholetv.phone

import io.github.loopholetv.cast.CastPeer
import io.github.loopholetv.cast.CastStatus
import io.github.loopholetv.cast.net.HttpRequest
import io.github.loopholetv.cast.net.HttpResponse
import io.github.loopholetv.cast.net.LocalHttpServer
import io.github.loopholetv.data.settings.ParentalSettings
import io.github.loopholetv.data.settings.SettingsLock
import io.github.loopholetv.link.ForwardCall
import io.github.loopholetv.link.LinkAuth
import io.github.loopholetv.link.LinkClient
import io.github.loopholetv.link.LinkFrames
import io.github.loopholetv.link.LinkGroup
import io.github.loopholetv.link.LinkHost
import io.github.loopholetv.link.LinkedTv
import io.github.loopholetv.link.PhoneForward
import io.github.loopholetv.link.Relayed
import io.github.loopholetv.link.groupTag
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
class PhoneForwardTest {
    private val loopback = InetAddress.getByName("127.0.0.1") as Inet4Address
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val group = LinkGroup(
        "house-group",
        ByteArray(32) { (it + 5).toByte() },
        listOf(LinkedTv("tv-a", "A", 0), LinkedTv("tv-b", "B", 0), LinkedTv("tv-c", "C", 0), LinkedTv("tv-gone", "Gone", 0)),
    )
    private val tag = groupTag(group.id)
    private val http = OkHttpClient.Builder().readTimeout(30, TimeUnit.SECONDS).retryOnConnectionFailure(false).build()
    private val toDispose = CopyOnWriteArrayList<Tv>()

    /** One TV: its phone page server, its link host and, when it is the paired one, the forwarding. */
    private inner class Tv(val id: String, held: LinkGroup? = group) {
        val phoneHttp = LocalHttpServer(scope, maxPerRemote = 8)
        val linkHttp = LocalHttpServer(scope, allow = { true }, maxPerRemote = 32)
        val store = InMemoryPairingStore()
        val pairing = PhonePairing(store, System::currentTimeMillis)

        @Volatile var parental = ParentalSettings()
        @Volatile var now = 1_000_000L
        val pinTried = AtomicInteger()
        val phone = PhoneServer(
            scope = scope,
            server = phoneHttp,
            pairing = pairing,
            store = store,
            lanAddress = { loopback },
            watchNetwork = { AutoCloseable { } },
            asset = { null },
            tvName = { id },
            parental = PhoneParental(
                ready = { },
                settings = { parental },
                matches = { pin -> pinTried.incrementAndGet(); pin == PIN },
                clock = { now },
            ),
        )
        val host = LinkHost(LinkAuth({ held }, System::currentTimeMillis, { id }, { true }), isLocal = { true })
        val peers = MutableStateFlow<List<CastPeer>>(emptyList())
        val client = LinkClient(http, group = { held })
        val forward = PhoneForward(
            peers = { peers.value },
            group = { held },
            self = { id },
            call = ForwardCall { peer, path, body, length, read -> client.call(peer, "POST", path, body, length, read) },
        )
        val linkPort: Int
        var phonePort = 0
        val cookies = MemoryCookieJar()
        val phoneClient = OkHttpClient.Builder().cookieJar(cookies).readTimeout(30, TimeUnit.SECONDS).retryOnConnectionFailure(false).build()

        init {
            forward.install(phone, host)
            host.register(linkHttp)
            linkPort = linkHttp.start(listOf(loopback))
            toDispose += this
        }

        fun peer(port: Int = linkPort, grp: String? = tag) =
            CastPeer(id, id, "127.0.0.1", port, CastStatus.IDLE, true, null, null, null, 0, sync = 1, grp = grp)

        /** Starts the phone server and pairs a phone with it. */
        fun pairPhone() {
            phone.onForeground(true)
            phonePort = runBlocking { withTimeout(5_000) { phone.address.first { it != null }!!.port } }
            pairing.open()
            phoneClient.newCall(
                Request.Builder().url("http://127.0.0.1:$phonePort/api/pair")
                    .post("""{"code":"${pairing.code.value}"}""".toRequestBody("application/json".toMediaType()))
                    .header("X-Loophole", "1").build(),
            ).execute().use { assertEquals(200, it.code) }
        }

        val token: String get() = cookies.cookies.first { it.name == PHONE_COOKIE }.value

        fun get(path: String, build: Request.Builder.() -> Unit = {}): Pair<Int, String> =
            phoneClient.newCall(Request.Builder().url("http://127.0.0.1:$phonePort$path").apply(build).build())
                .execute().use { it.code to it.body.string() }

        fun post(path: String, body: RequestBody = "{}".toRequestBody("application/json".toMediaType())): Pair<Int, String> =
            phoneClient.newCall(
                Request.Builder().url("http://127.0.0.1:$phonePort$path").post(body).header("X-Loophole", "1").build(),
            ).execute().use { it.code to it.body.string() }

        fun close() {
            phone.onForeground(false)
            phoneHttp.stop()
            linkHttp.stop()
            phoneClient.dispatcher.executorService.shutdown()
            phoneClient.connectionPool.evictAll()
        }
    }

    private val seen = CopyOnWriteArrayList<HttpRequest>()
    private val bodies = ConcurrentHashMap<String, ByteArray>()

    private lateinit var a: Tv
    private lateinit var b: Tv
    private lateinit var c: Tv

    @Before fun setUp() {
        a = Tv("tv-a")
        b = Tv("tv-b")
        c = Tv("tv-c")
        for (tv in listOf(a, b, c)) {
            tv.phone.api("GET", "/api/echo") { req, res ->
                seen += req
                val text = """{"id":"${tv.id}","q":"${req.query["x"].orEmpty()}"}""".toByteArray()
                res.start(200, "application/json", text.size.toLong())
                res.body.write(text)
            }
            tv.phone.api("POST", "/api/echo") { req, res ->
                seen += req
                val data = req.readBytes()
                bodies[tv.id] = data
                res.start(201, "text/plain", data.size.toLong(), mapOf("Set-Cookie" to "x=1"))
                res.body.write(data)
            }
            tv.phone.api("GET", "/api/nothing") { _, res -> res.sendEmpty(204) }
            tv.phone.api("GET", "/api/secret") { req, res ->
                seen += req
                if (tv.phone.pinNeeded(req)) {
                    res.sendJson(200) {
                        beginObject()
                        name("locked").value(true)
                        endObject()
                    }
                } else {
                    res.sendJson(200) {
                        beginObject()
                        name("payload").value("recordings")
                        endObject()
                    }
                }
            }
            tv.phone.api("POST", "/api/backup/restore") { req, res ->
                seen += req
                res.sendEmpty(200)
            }
            tv.phone.api("POST", "/api/small", 1024L, { req, res ->
                seen += req
                res.sendJson(200) { beginObject().endObject() }
            }, 10_000L)
            tv.phone.api("POST", "/api/upload", 20L * 1024 * 1024, { req, res ->
                seen += req
                val digest = MessageDigest.getInstance("SHA-256")
                val buf = ByteArray(8192)
                var total = 0L
                while (true) {
                    val n = req.body.read(buf)
                    if (n < 0) break
                    digest.update(buf, 0, n)
                    total += n
                }
                res.sendJson(200) {
                    beginObject()
                    name("n").value(total)
                    name("sha").value(digest.digest().joinToString("") { "%02x".format(it) })
                    endObject()
                }
            }, 60_000L)
        }
        // The targets are serving the page too (a stopped one answers no phone).
        for (tv in listOf(b, c)) {
            tv.phone.onForeground(true)
            runBlocking { withTimeout(5_000) { tv.phone.address.first { it != null } } }
        }
        a.pairPhone()
        a.peers.value = listOf(b.peer(), c.peer())
    }

    @After fun tearDown() {
        toDispose.forEach { it.close() }
        scope.cancel()
        http.dispatcher.executorService.shutdown()
        http.connectionPool.evictAll()
    }

    private fun setPin(tv: Tv, lock: SettingsLock = SettingsLock.OFF) {
        tv.parental = ParentalSettings("hash", "salt", 15, lock)
    }

    private fun jsonBody(text: String) = text.toRequestBody("application/json".toMediaType())

    // The hops.

    @Test fun forwardsToALinkedOnlineTv() {
        val (code, body) = a.get("/api/tv/tv-b/echo?x=a%20b")
        assertEquals(200, code)
        assertEquals("""{"id":"tv-b","q":"a b"}""", body)
        // Run by B, not by the paired TV.
        assertEquals(1, seen.size)
        assertEquals("/api/echo", seen[0].path)
        assertEquals(mapOf("x" to "a b"), seen[0].query)

        val (postCode, postBody) = a.post("/api/tv/tv-c/echo", jsonBody("""{"k":"v"}"""))
        assertEquals(201, postCode)
        assertEquals("""{"k":"v"}""", postBody)
        assertEquals("""{"k":"v"}""", String(bodies.getValue("tv-c")))
        assertEquals(null, bodies["tv-a"])
        assertEquals("application/json; charset=utf-8", seen.last().headers["content-type"])
        // The other TV's cookie never reaches the phone.
        a.phoneClient.newCall(
            Request.Builder().url("http://127.0.0.1:${a.phonePort}/api/tv/tv-c/echo").post(jsonBody("{}")).header("X-Loophole", "1").build(),
        ).execute().use { assertEquals(null, it.header("Set-Cookie")) }
        // A status that has no body travels too.
        assertEquals(204, a.get("/api/tv/tv-b/nothing").first)
    }

    @Test fun unpairedPhoneGets401AndNothingIsForwarded() {
        val stranger = OkHttpClient.Builder().retryOnConnectionFailure(false).build()
        for (cookie in listOf(null, "$PHONE_COOKIE=made-up", "$PHONE_COOKIE=fwd:${"0".repeat(64)}")) {
            val request = Request.Builder().url("http://127.0.0.1:${a.phonePort}/api/tv/tv-b/echo").apply {
                if (cookie != null) header("Cookie", cookie)
            }.build()
            stranger.newCall(request).execute().use {
                assertEquals(401, it.code)
                assertEquals("""{"error":"not_paired"}""", it.body.string())
            }
        }
        assertTrue(seen.isEmpty())
        stranger.dispatcher.executorService.shutdown()
    }

    /** What the target of a hand-made forwarded request answered: its phone-facing status and body. */
    private fun fwd(
        rest: String,
        method: String = "GET",
        group: LinkGroup? = this.group,
        session: String = "ab".repeat(32),
        body: ByteArray = ByteArray(0),
    ): Pair<Int, String>? = runBlocking {
        val head = """{"m":"$method","p":"$rest","q":{},"n":${body.size},"x-phone-session":"$session"}""".toByteArray()
        val plain = ByteArrayOutputStream().apply {
            for (i in 0 until 4) write(head.size ushr (8 * (3 - i)))
            write(head)
            write(body)
        }.toByteArray()
        LinkClient(http, group = { group }).call(b.peer(), "POST", "/l/fwd", ByteArrayInputStream(plain), plain.size.toLong()) { code, reply ->
            if (code != 200) return@call code to ""
            val all = reply.readBytes()
            val size = all.take(4).fold(0) { acc, x -> (acc shl 8) or (x.toInt() and 0xFF) }
            val json = String(all, 4, size)
            Regex(""""s":(\d+)""").find(json)!!.groupValues[1].toInt() to String(all, 4 + size, all.size - 4 - size)
        }
    }

    @Test fun signedHandMadeRequestReachesTheTarget() {
        assertEquals(200 to """{"id":"tv-b","q":""}""", fwd("echo"))
    }

    @Test fun unsignedRequestToFwdIsRefused() {
        http.newCall(
            Request.Builder().url("http://127.0.0.1:${b.linkPort}/l/fwd").post("x".repeat(100).toRequestBody()).build(),
        ).execute().use { assertEquals(401, it.code) }
        assertTrue(seen.isEmpty())
    }

    @Test fun foreignGroupToFwdIsRefused() {
        val foreign = LinkGroup("another-group", ByteArray(32) { 9 }, emptyList())
        assertEquals(403 to "", fwd("echo", group = foreign))
        assertTrue(seen.isEmpty())
    }

    @Test fun replayedChallengeIsRefused() {
        val challenge = http.newCall(Request.Builder().url("http://127.0.0.1:${b.linkPort}/l/challenge").build())
            .execute().use { r -> Regex("\"c\":\"([0-9a-f]{32})\"").find(r.body.string())!!.groupValues[1] }
        val nonce = "0123456789abcdef0123456789abcdef"
        val exchange = challenge + nonce
        val head = """{"m":"GET","p":"echo","q":{},"n":0,"x-phone-session":"${"cd".repeat(32)}"}""".toByteArray()
        val plain = ByteArray(4) { (head.size ushr (8 * (3 - it))).toByte() } + head
        val sealed = ByteArrayOutputStream().also {
            LinkFrames.seal(LinkFrames.deriveKey(group.key, exchange), exchange, ByteArrayInputStream(plain), plain.size.toLong(), it)
        }.toByteArray()
        val signature = LinkAuth.sign(group, "POST", "/l/fwd", challenge, nonce, "tv-b", sealed.size.toLong())
        fun send(): Int = http.newCall(
            Request.Builder().url("http://127.0.0.1:${b.linkPort}/l/fwd")
                .header("X-Link-Group", group.id).header("X-Link-Challenge", challenge).header("X-Link-Nonce", nonce)
                .header("X-Link-Auth", signature)
                .post(sealed.toRequestBody("application/octet-stream".toMediaType())).build(),
        ).execute().use { it.code }
        assertEquals(200, send())
        assertEquals(1, seen.size)
        assertEquals(401, send())
        assertEquals(1, seen.size)
    }

    @Test fun unknownTvIdIs404() {
        assertEquals(404 to """{"error":"unknown_tv"}""", a.get("/api/tv/nobody/echo"))
        assertEquals(404 to """{"error":"unknown_tv"}""", a.get("/api/tv/tv-a/echo"))
        assertEquals(404, a.get("/api/tv/tv-b").first)
        assertEquals(404, a.get("/api/tv/").first)
        assertTrue(seen.isEmpty())
    }

    @Test fun anotherGroupsTvIsNotForwardable() {
        a.peers.value = listOf(b.peer(grp = "00000000"), c.peer(grp = null))
        assertEquals(502, a.get("/api/tv/tv-b/echo").first)
        assertEquals(502, a.get("/api/tv/tv-c/echo").first)
        assertTrue(seen.isEmpty())
    }

    @Test fun phoneCannotSupplyAnAddress() {
        for (id in listOf("10.0.0.5:80", "127.0.0.1:${b.linkPort}", "127.0.0.1", "10.0.0.5%3A80", "tv-b:1")) {
            assertEquals("for $id", 404 to """{"error":"unknown_tv"}""", a.get("/api/tv/$id/echo"))
        }
        assertTrue(seen.isEmpty())
    }

    @Test fun offlineTvGives502() {
        // Known to the group, not on the network.
        assertEquals(502 to """{"error":"unreachable"}""", a.get("/api/tv/tv-gone/echo"))
        // Announced, but not answering.
        a.peers.value = listOf(b.peer(port = 9))
        assertEquals(502 to """{"error":"unreachable"}""", a.get("/api/tv/tv-b/echo"))
        assertTrue(seen.isEmpty())
    }

    @Test fun backupForgetPairLinkAreRefusedBeforeAndAfter() {
        val refused = listOf(
            "backup/restore", "backup", "BACKUP/restore", "forget", "pair", "link", "link/start", "linkage", "tv/tv-c/echo", "tv",
            "%62ackup/restore", "%2562ackup/restore", "echo/../backup/restore", "/backup/restore", "backup%2Frestore", "echo//x",
            "parental/forgot", "parental", "PARENTAL/forgot", "%70arental/forgot",
        )
        for (rest in refused) {
            val (code, body) = a.post("/api/tv/tv-b/$rest")
            assertEquals("paired hop $rest", 403, code)
            assertEquals("""{"error":"not_forwarded"}""", body)
        }
        assertTrue(seen.isEmpty())
        // The other TV refuses them by itself, on the hand-made path that skips the first hop.
        for (rest in listOf("backup/restore", "forget", "pair", "link", "tv/tv-c/echo", "%62ackup/restore", "parental/forgot")) {
            val (status, body) = fwd(rest, method = "POST")!!
            assertEquals("target hop $rest", 403, status)
            assertEquals("""{"error":"not_forwarded"}""", body)
        }
        assertTrue(seen.isEmpty())
        // Not even the target's own session is forgotten.
        assertTrue(b.store.phones.value.isEmpty())
        // A route that exists and is not on the list still goes.
        assertEquals(200, fwd("echo")!!.first)
    }

    @Test fun unknownRoutesAre404AndOtherMethodsAre400() {
        assertEquals(404, a.get("/api/tv/tv-b/missing").first)
        // A method the page never forwards is not a request at all.
        assertEquals(400 to "", fwd("echo", method = "PUT"))
        assertEquals(404, fwd("status")!!.first)
    }

    // The phone's token.

    @Test fun forwardedRequestsNeverCarryThePhoneToken() {
        val token = a.token
        val hash = sha256Hex(token)
        assertEquals(200, a.get("/api/tv/tv-b/echo").first)
        val at = seen.single()
        assertEquals("$PHONE_COOKIE=fwd:${sha256Hex("$hash:tv-b")}", at.headers["cookie"])
        assertFalse(at.toString().contains(token))
        assertTrue(at.headers.values.none { it.contains(token) })
        assertTrue(at.query.values.none { it.contains(token) } && at.query.keys.none { it.contains(token) })
        // The paired TV's own cookie is still the one the phone holds.
        assertEquals(token, a.token)
    }

    @Test fun whatTheLinkCarriesHasTheHashButNeverTheToken() {
        val token = a.token
        val plain = ByteArrayOutputStream()
        val tap = PhoneForward(
            peers = { a.peers.value },
            group = { group },
            self = { "tv-a" },
            call = ForwardCall { _, _, body, length, _ ->
                body.copyTo(plain)
                assertEquals(length, plain.size().toLong())
                null
            },
        )
        tap.install(a.phone, LinkHost(LinkAuth({ group }, System::currentTimeMillis, { "x" }, { true })))
        val (code, _) = a.post("/api/tv/tv-b/echo", jsonBody("""{"k":"v"}"""))
        assertEquals(502, code)
        val text = plain.toString(Charsets.UTF_8.name())
        assertFalse(text.contains(sha256Hex(token)))
        assertTrue(text.contains(sha256Hex(sha256Hex(token) + ":tv-b")))
        assertFalse(text.contains(token))
        assertFalse(text.contains(PHONE_COOKIE))
        assertTrue(text.endsWith("""{"k":"v"}"""))
    }

    @Test fun everyTargetSeesADifferentSessionIdForTheSamePhone() {
        assertEquals(200, a.get("/api/tv/tv-b/echo").first)
        assertEquals(200, a.get("/api/tv/tv-c/echo").first)
        val ids = seen.map { it.headers.getValue("cookie").substringAfter("fwd:") }
        assertEquals(2, ids.toSet().size)
        val stored = a.store.phones.value.single().hash
        assertEquals(sha256Hex(a.token), stored)
        assertTrue(ids.none { it == stored || it == sha256Hex(a.token) })
    }

    @Test fun aTargetNotServingThePageRefusesForwardedRequests() {
        b.phone.onForeground(false)
        runBlocking { withTimeout(5_000) { b.phone.address.first { it == null } } }
        assertEquals(403 to """{"error":"phone_off"}""", a.get("/api/tv/tv-b/echo"))
        assertEquals(403, a.post("/api/tv/tv-b/small").first)
        assertTrue(seen.isEmpty())
        assertEquals(200, a.get("/api/tv/tv-c/echo").first)
    }

    @Test fun onlyPageContentTypesAreRelayed() {
        for ((sent, relayed) in listOf(
            "application/json; charset=utf-8" to "application/json; charset=utf-8",
            "text/plain" to "text/plain",
            "application/octet-stream" to "application/octet-stream",
            "text/html; charset=utf-8" to "application/octet-stream",
            "TEXT/HTML" to "application/octet-stream",
            "image/svg+xml" to "application/octet-stream",
            "application/xhtml+xml" to "application/octet-stream",
        )) {
            b.phone.api("GET", "/api/type") { _, res -> res.start(200, sent, 1); res.body.write(120) }
            a.phoneClient.newCall(Request.Builder().url("http://127.0.0.1:${a.phonePort}/api/tv/tv-b/type").build()).execute().use {
                assertEquals(sent, relayed, it.header("Content-Type"))
            }
        }
    }

    @Test fun aMemberListWithoutTheTvDoesNotForward() {
        val narrow = LinkGroup(group.id, group.key, listOf(LinkedTv("tv-c", "C", 0)))
        val forward = PhoneForward(
            peers = { listOf(b.peer()) }, group = { narrow }, self = { "tv-a" },
            call = ForwardCall { _, _, _, _, _ -> fail("called"); null },
        )
        val res = Captured()
        runBlocking { forward.forward("tv-b", "echo", postRequest(0), res, "ab".repeat(32)) }
        assertEquals(404, res.code)
    }

    // PIN and Settings lock, per TV.

    @Test fun pinIsPerTv() {
        for (tv in listOf(a, b, c)) setPin(tv)
        for (tv in listOf("tv-b", "tv-c")) assertEquals("""{"locked":true}""", a.get("/api/tv/$tv/secret").second)
        assertEquals("""{"locked":true}""", a.get("/api/secret").second)

        assertEquals(200, a.post("/api/tv/tv-b/pin", jsonBody("""{"pin":"$PIN"}""")).first)
        assertEquals("""{"payload":"recordings"}""", a.get("/api/tv/tv-b/secret").second)
        // Neither the other TV nor the paired one is cleared by it.
        assertEquals("""{"locked":true}""", a.get("/api/tv/tv-c/secret").second)
        assertEquals("""{"locked":true}""", a.get("/api/secret").second)
        assertEquals(0, c.pinTried.get())
        assertEquals(0, a.pinTried.get())

        // And the paired TV's own PIN opens nothing elsewhere.
        assertEquals(200, a.post("/api/pin", jsonBody("""{"pin":"$PIN"}""")).first)
        assertEquals("""{"payload":"recordings"}""", a.get("/api/secret").second)
        assertEquals("""{"locked":true}""", a.get("/api/tv/tv-c/secret").second)
    }

    @Test fun wrongPinLimitsArePerTv() {
        for (tv in listOf(a, b, c)) setPin(tv)
        repeat(4) { assertEquals(403, a.post("/api/tv/tv-b/pin", jsonBody("""{"pin":"0000"}""")).first) }
        val limited = a.post("/api/tv/tv-b/pin", jsonBody("""{"pin":"0000"}"""))
        assertEquals(429, limited.first)
        assertTrue(limited.second.contains("wait"))
        // B refuses even the right PIN now; C and the paired TV have counted nothing.
        assertEquals(429, a.post("/api/tv/tv-b/pin", jsonBody("""{"pin":"$PIN"}""")).first)
        assertEquals(200, a.post("/api/tv/tv-c/pin", jsonBody("""{"pin":"$PIN"}""")).first)
        assertEquals(200, a.post("/api/pin", jsonBody("""{"pin":"$PIN"}""")).first)
    }

    @Test fun settingsLockOfTheTargetApplies() {
        setPin(b, SettingsLock.ALL)
        val (code, body) = a.get("/api/tv/tv-b/echo")
        assertEquals(401, code)
        assertEquals("""{"pin":true}""", body)
        assertTrue(seen.isEmpty())
        // The paired TV is not locked, and the PIN is entered through the hop.
        assertEquals(200, a.get("/api/echo").first)
        seen.clear()
        assertEquals(200, a.post("/api/tv/tv-b/pin", jsonBody("""{"pin":"$PIN"}""")).first)
        assertEquals(200, a.get("/api/tv/tv-b/echo").first)
        // A locked upload is read off and answered all the same.
        setPin(c, SettingsLock.ALL)
        assertEquals(401, a.post("/api/tv/tv-c/small", jsonBody("{}")).first)
    }

    /** The `X-Loophole-Own` header of a refusal: set by the paired TV's own gate only. */
    private fun ownMarker(tv: Tv, path: String): Pair<Int, String?> =
        tv.phoneClient.newCall(Request.Builder().url("http://127.0.0.1:${tv.phonePort}$path").build())
            .execute().use { it.code to it.header("X-Loophole-Own") }

    @Test fun pinRequiredSaysWhichTvAsked() {
        // The paired TV's own gate answers first, whichever TV the request was for.
        setPin(a, SettingsLock.ALL)
        assertEquals(401 to "1", ownMarker(a, "/api/echo"))
        assertEquals(401 to "1", ownMarker(a, "/api/tv/tv-b/echo"))
        assertEquals(200, a.post("/api/pin", jsonBody("""{"pin":"$PIN"}""")).first)
        // Past it, the other TV's own refusal comes through unmarked.
        setPin(b, SettingsLock.ALL)
        assertEquals(401 to null, ownMarker(a, "/api/tv/tv-b/echo"))
        assertEquals(200 to null, ownMarker(a, "/api/tv/tv-c/echo"))
    }

    @Test fun lockedPayloadsNeverCrossBeforePin() {
        setPin(b)
        val before = a.get("/api/tv/tv-b/secret").second
        assertEquals("""{"locked":true}""", before)
        assertFalse(before.contains("recordings"))
        assertEquals(200, a.post("/api/tv/tv-b/pin", jsonBody("""{"pin":"$PIN"}""")).first)
        assertEquals("""{"payload":"recordings"}""", a.get("/api/tv/tv-b/secret").second)
        // A PIN removed on the target locks nothing and shows the payload to anyone it passes.
        b.parental = ParentalSettings()
        assertEquals("""{"payload":"recordings"}""", a.get("/api/tv/tv-b/secret").second)
    }

    // Bodies and time.

    private class CountingInput(private val total: Long) : InputStream() {
        val count = AtomicLong()
        override fun read(): Int = if (count.get() >= total) -1 else { count.incrementAndGet(); 7 }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val left = total - count.get()
            if (left <= 0) return -1
            val n = minOf(left, len.toLong()).toInt()
            java.util.Arrays.fill(b, off, off + n, 7)
            count.addAndGet(n.toLong())
            return n
        }
    }

    private class Captured : HttpResponse {
        var code = 0
        val out = ByteArrayOutputStream()
        override fun start(code: Int, contentType: String?, length: Long?, headers: Map<String, String>) {
            // As the server does: a header value with a line break is never sent.
            require(contentType == null || contentType.none { it == '\r' || it == '\n' })
            this.code = code
        }
        override val body: OutputStream get() = out
    }

    private fun replyBlock(json: String, body: String = ""): InputStream {
        val head = json.toByteArray()
        return ByteArrayInputStream(ByteArray(4) { (head.size ushr (8 * (3 - it))).toByte() } + head + body.toByteArray())
    }

    @Test fun twentyMegabyteUploadStreams() {
        val total = 20L * 1024 * 1024
        val digest = MessageDigest.getInstance("SHA-256")
        val piece = ByteArray(64 * 1024) { (it * 31).toByte() }
        var left = total
        while (left > 0) {
            val n = minOf(left, piece.size.toLong()).toInt()
            digest.update(piece, 0, n)
            left -= n
        }
        val expected = digest.digest().joinToString("") { "%02x".format(it) }
        val body = object : RequestBody() {
            override fun contentType() = "application/octet-stream".toMediaType()
            override fun contentLength() = total
            override fun writeTo(sink: BufferedSink) {
                var rest = total
                while (rest > 0) {
                    val n = minOf(rest, piece.size.toLong()).toInt()
                    sink.write(piece, 0, n)
                    rest -= n
                }
            }
        }
        val (code, reply) = a.post("/api/tv/tv-b/upload", body)
        assertEquals(200, code)
        assertEquals("""{"n":$total,"sha":"$expected"}""", reply)
    }

    @Test fun uploadIsNotBufferedAtThePairedTv() {
        val total = 20L * 1024 * 1024
        val source = CountingInput(total)
        var consumed = 0L
        var worst = 0L
        val forward = PhoneForward(
            peers = { listOf(b.peer()) },
            group = { group },
            self = { "tv-a" },
            call = ForwardCall { _, _, body, length, read ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = body.read(buf)
                    if (n < 0) break
                    consumed += n
                    worst = maxOf(worst, source.count.get() - consumed)
                }
                assertEquals(length, consumed)
                read(200, replyBlock("""{"s":200,"l":2}""", "ok"))
            },
        )
        val req = HttpRequest(
            "POST", "/api/tv/tv-b/upload", emptyMap(), emptyMap(), loopback, body = source, bodyLength = total,
        )
        val res = Captured()
        runBlocking { forward.forward("tv-b", "upload", req, res, "ab".repeat(32)) }
        assertEquals(200, res.code)
        assertEquals("ok", res.out.toString())
        assertTrue(consumed > total)
        // One frame being sealed and one being read ahead is all that is ever held.
        assertTrue("held $worst bytes", worst <= 2 * 64 * 1024)
    }

    @Test fun bodyOverLimitIs413() {
        val (code, body) = a.post("/api/tv/tv-b/small", "x".repeat(2048).toRequestBody("application/json".toMediaType()))
        assertEquals(413, code)
        assertEquals("""{"error":"too_large"}""", body)
        assertTrue(seen.isEmpty())
        assertEquals(200, a.post("/api/tv/tv-b/small", "x".repeat(1024).toRequestBody("application/json".toMediaType())).first)
    }

    @Test fun deadlineAfterFiveMinutesIs408() {
        val now = AtomicLong(1_000_000L)
        // The upload is still going when the five minutes pass.
        val slow = PhoneForward(
            peers = { listOf(b.peer()) },
            group = { group },
            self = { "tv-a" },
            call = ForwardCall { _, _, body, _, _ ->
                val buf = ByteArray(1024)
                body.read(buf)
                now.addAndGet(5 * 60_000L + 1)
                // What the link does when the body it is sending fails.
                try {
                    body.read(buf)
                    fail("a read after the deadline went through")
                } catch (_: java.io.IOException) {
                }
                null
            },
            clock = { now.get() },
        )
        val res = Captured()
        runBlocking { slow.forward("tv-b", "upload", postRequest(100_000), res, "ab".repeat(32)) }
        assertEquals(408, res.code)
        assertEquals("""{"error":"timeout"}""", res.out.toString())

        // The answer comes after it.
        now.set(1_000_000L)
        val late = PhoneForward(
            peers = { listOf(b.peer()) },
            group = { group },
            self = { "tv-a" },
            call = ForwardCall { _, _, _, _, read ->
                now.addAndGet(5 * 60_000L + 1)
                read(200, replyBlock("""{"s":200,"l":2}""", "ok"))
            },
            clock = { now.get() },
        )
        val res2 = Captured()
        runBlocking { late.forward("tv-b", "echo", postRequest(0), res2, "ab".repeat(32)) }
        assertEquals(408, res2.code)

        // And within it is fine.
        now.set(1_000_000L)
        val fine = PhoneForward(
            peers = { listOf(b.peer()) },
            group = { group },
            self = { "tv-a" },
            call = ForwardCall { _, _, _, _, read ->
                now.addAndGet(4 * 60_000L)
                read(200, replyBlock("""{"s":200,"l":2}""", "ok"))
            },
            clock = { now.get() },
        )
        val res3 = Captured()
        runBlocking { fine.forward("tv-b", "echo", postRequest(0), res3, "ab".repeat(32)) }
        assertEquals(200, res3.code)
    }

    private fun postRequest(length: Long) =
        HttpRequest("POST", "/api/tv/tv-b/x", emptyMap(), emptyMap(), loopback, CountingInput(length), length)

    @Test fun anUnintactOrOddReplyIs502() {
        fun answer(code: Int, reply: InputStream): Int {
            val forward = PhoneForward(
                peers = { listOf(b.peer()) },
                group = { group },
                self = { "tv-a" },
                call = ForwardCall { _, _, _, _, read -> read(code, reply) },
            )
            val res = Captured()
            runBlocking { forward.forward("tv-b", "echo", postRequest(0), res, "ab".repeat(32)) }
            return res.code
        }
        assertEquals(502, answer(403, ByteArrayInputStream(ByteArray(0))))
        assertEquals(502, answer(500, ByteArrayInputStream(ByteArray(0))))
        assertEquals(502, answer(200, ByteArrayInputStream(ByteArray(0))))
        assertEquals(502, answer(200, replyBlock("""{"s":99}""")))
        assertEquals(502, answer(200, replyBlock("not json")))
    }

    // Logs.

    @Test fun forwardingLogsNothingSecret() {
        ShadowLog.clear()
        val token = a.token
        a.get("/api/tv/tv-b/echo?x=needle")
        a.post("/api/tv/tv-b/echo", jsonBody("""{"k":"needle"}"""))
        a.get("/api/tv/nobody/echo")
        a.get("/api/tv/tv-gone/echo")
        a.post("/api/tv/tv-b/backup/restore")
        setPin(b)
        a.post("/api/tv/tv-b/pin", jsonBody("""{"pin":"$PIN"}"""))
        val logged = ShadowLog.getLogs().joinToString("\n") { "${it.tag} ${it.msg} ${it.throwable}" }
        for (secret in listOf("tv-b", "tv-gone", "nobody", "echo", "needle", token, sha256Hex(token), PIN, "backup")) {
            assertFalse("log mentions a secret", logged.contains(secret))
        }
    }

    private companion object {
        const val PIN = "1234"
    }
}
