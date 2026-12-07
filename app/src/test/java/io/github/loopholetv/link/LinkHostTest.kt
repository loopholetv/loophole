package io.github.loopholetv.link

import io.github.loopholetv.cast.CastPeer
import io.github.loopholetv.cast.CastStatus
import io.github.loopholetv.cast.net.LocalHttpServer
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Collections
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private const val NONCE = "0123456789abcdef0123456789abcdef"

@RunWith(RobolectricTestRunner::class)
class LinkHostTest {
    private val loopback = InetAddress.getByName("127.0.0.1")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val server = LocalHttpServer(scope, allow = { true }, maxPerRemote = 16)
    private val group = LinkGroup("group-1", ByteArray(32) { (it + 11).toByte() }, emptyList())
    private var held: LinkGroup? = group
    private var clientGroup: LinkGroup? = group
    private var local = true
    private var ready = true
    private val auth = LinkAuth({ held }, System::currentTimeMillis, { "tv-self" }, { ready })
    private val host = LinkHost(auth, isLocal = { local })
    private val http = OkHttpClient.Builder().readTimeout(10, TimeUnit.SECONDS).retryOnConnectionFailure(false).build()
    private val client = LinkClient(http, group = { clientGroup })
    private val seen: MutableList<Pair<String, Map<String, String>>> = Collections.synchronizedList(mutableListOf())
    private val ignored = java.util.concurrent.atomic.AtomicInteger()
    private var port = 0

    private fun peer(at: Int = port) =
        CastPeer("tv-self", "Peer", "127.0.0.1", at, CastStatus.IDLE, true, null, null, null, 0, sync = 1, grp = "0a0b0c0d")

    @Before fun setUp() {
        host.register(server)
        host.signed("POST", "/l/echo", 1_048_576, 5_000) { req, res ->
            seen += req.path to req.query
            val data = req.body.readBytes()
            res.start(200, "application/octet-stream", data.size.toLong())
            res.body.write(data)
        }
        host.signed("GET", "/l/hello", 0, 5_000) { req, res ->
            seen += req.path to req.query
            val text = "plain response text".toByteArray()
            res.start(200, "text/plain", null)
            res.body.write(text)
        }
        host.signed("POST", "/l/ignore", 1_048_576, 5_000) { _, _ -> ignored.incrementAndGet() }
        host.signed("POST", "/l/small", 10, 5_000) { _, res -> res.start(200, null, 0) }
        host.signed("POST", "/l/boom", 100, 5_000) { _, _ -> throw IllegalStateException("leaky-message") }
        host.signed("POST", "/l/disk", 100, 5_000) { _, _ -> throw java.io.IOException("leaky-disk-message") }
        host.signed("POST", "/l/status", 100, 5_000) { req, res ->
            res.start(req.query.getValue("code").toInt(), null, 0)
        }
        port = server.start(listOf(loopback))
    }

    @After fun tearDown() {
        server.stop()
        scope.cancel()
    }

    private fun rawChallenge(): String = http.newCall(Request.Builder().url("http://127.0.0.1:$port/l/challenge").build())
        .execute().use { r -> Regex("\"c\":\"([0-9a-f]{32})\"").find(r.body.string())!!.groupValues[1] }

    private class Raw(val response: Response, val key: ByteArray, val exchange: String)

    /** A hand-made signed request, so the raw response can be looked at. */
    private fun rawSigned(
        method: String,
        path: String,
        body: ByteArray?,
        challenge: String = rawChallenge(),
        mutateBody: (ByteArray) -> ByteArray = { it },
        mutate: (Request.Builder) -> Unit = {},
    ): Raw {
        val nonce = "0123456789abcdef0123456789abcdef"
        val exchange = challenge + nonce
        val key = LinkFrames.deriveKey(group.key, exchange)
        val sealed = body?.let {
            ByteArrayOutputStream().also { out -> LinkFrames.seal(key, exchange, ByteArrayInputStream(it), it.size.toLong(), out) }.toByteArray()
        } ?: ByteArray(0)
        val signature = LinkAuth.sign(group, method, path, challenge, nonce, "tv-self", sealed.size.toLong())
        val sent = mutateBody(sealed)
        val builder = Request.Builder().url("http://127.0.0.1:$port$path")
            .header("X-Link-Group", group.id).header("X-Link-Challenge", challenge).header("X-Link-Nonce", nonce)
            .header("X-Link-Auth", signature)
            .method(method, if (method == "GET") null else sent.toRequestBody("application/octet-stream".toMediaType()))
        mutate(builder)
        return Raw(http.newCall(builder.build()).execute(), key, exchange)
    }

    private fun opens(raw: ByteArray, key: ByteArray, exchange: String, status: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        return if (LinkFrames.open(key, exchange, ByteArrayInputStream(raw), raw.size.toLong(), out, response = true, status = status)) out.toByteArray() else null
    }

    @Test fun theChallengeRouteAnswersJson() {
        http.newCall(Request.Builder().url("http://127.0.0.1:$port/l/challenge").build()).execute().use { r ->
            assertEquals(200, r.code)
            assertTrue(Regex("""\{"c":"[0-9a-f]{32}"\}""").matches(r.body.string()))
        }
    }

    @Test fun unsignedRequestIsRefused() {
        val response = http.newCall(
            Request.Builder().url("http://127.0.0.1:$port/l/echo").post("x".toRequestBody()).build(),
        ).execute()
        response.use { assertEquals(401, it.code) }
        assertTrue(seen.isEmpty())
    }

    @Test fun signedRequestReachesTheHandlerWithItsBody() = runBlocking {
        val body = "hello link".toByteArray()
        val got = client.call(peer(), "POST", "/l/echo?x=1&y=a%20b", ByteArrayInputStream(body), body.size.toLong()) { code, b ->
            code to b.readBytes()
        }
        assertNotNull(got)
        assertEquals(200, got!!.first)
        assertArrayEquals(body, got.second)
        assertEquals(listOf("/l/echo" to mapOf("x" to "1", "y" to "a b")), seen.toList())
    }

    @Test fun anEmptyBodyAndNoBodyBothWork() = runBlocking {
        val empty = client.call(peer(), "POST", "/l/echo", ByteArrayInputStream(ByteArray(0)), 0) { code, b -> code to b.readBytes().size }
        assertEquals(200 to 0, empty)
        val none = client.call(peer(), "GET", "/l/hello", null, 0) { code, b -> code to String(b.readBytes()) }
        assertEquals(200 to "plain response text", none)
    }

    @Test fun largeBodyIsStreamedBothWays() = runBlocking {
        val body = ByteArray(1_048_576 - 5) { (it * 13).toByte() }
        val got = client.call(peer(), "POST", "/l/echo", ByteArrayInputStream(body), body.size.toLong()) { _, b -> b.readBytes() }
        assertArrayEquals(body, got)
    }

    @Test fun bodyOverTheLimitGets413() = runBlocking {
        val body = ByteArray(100)
        val got = client.call(peer(), "POST", "/l/small", ByteArrayInputStream(body), body.size.toLong()) { code, _ -> code }
        assertEquals(413, got)
    }

    @Test fun nonLocalRemoteIsRefused() = runBlocking {
        local = false
        http.newCall(Request.Builder().url("http://127.0.0.1:$port/l/challenge").build()).execute().use { assertEquals(403, it.code) }
        val got = client.call(peer(), "POST", "/l/echo", ByteArrayInputStream(ByteArray(1)), 1) { code, _ -> code }
        assertNull(got)
        assertTrue(seen.isEmpty())
    }

    @Test fun responseIsFramed() {
        val plain = "this is the plain answer".toByteArray()
        val raw = rawSigned("POST", "/l/echo", plain)
        raw.response.use {
            assertEquals(200, it.code)
            assertEquals("1", it.header("X-Link-Sealed"))
            val bytes = it.body.bytes()
            assertFalse(String(bytes, Charsets.ISO_8859_1).contains("plain answer"))
            assertEquals(LinkFrames.sealedLength(plain.size.toLong()), bytes.size.toLong())
            assertArrayEquals(plain, opens(bytes, raw.key, raw.exchange, 200))
            // The status is sealed with the body: another one does not open it.
            assertNull(opens(bytes, raw.key, raw.exchange, 404))
        }
    }

    @Test fun aReplayedRequestIsRefused() {
        val challenge = rawChallenge()
        rawSigned("POST", "/l/echo", "once".toByteArray(), challenge).response.use { assertEquals(200, it.code) }
        rawSigned("POST", "/l/echo", "once".toByteArray(), challenge).response.use { assertEquals(401, it.code) }
    }

    @Test fun anEvictedChallengeAnswers401AndTheTvIsNotLockedOut() {
        repeat(5) {
            val never = "%032x".format(it + 1)
            rawSigned("POST", "/l/echo", "x".toByteArray(), never).response.use { assertEquals(401, it.code) }
        }
        rawSigned("POST", "/l/echo", "x".toByteArray()).response.use { assertEquals(200, it.code) }
    }

    @Test fun aSignedPathCannotBeChanged() {
        // Signed for /l/echo, sent to /l/small.
        val challenge = rawChallenge()
        val key = LinkFrames.deriveKey(group.key, challenge + NONCE)
        val sealed = ByteArrayOutputStream().also { LinkFrames.seal(key, challenge + NONCE, ByteArrayInputStream(ByteArray(2)), 2, it) }.toByteArray()
        val signature = LinkAuth.sign(group, "POST", "/l/echo", challenge, NONCE, "tv-self", sealed.size.toLong())
        val request = Request.Builder().url("http://127.0.0.1:$port/l/small")
            .header("X-Link-Group", group.id).header("X-Link-Challenge", challenge).header("X-Link-Nonce", NONCE).header("X-Link-Auth", signature)
            .post(sealed.toRequestBody()).build()
        http.newCall(request).execute().use { assertEquals(401, it.code) }
    }

    @Test fun aChangedQueryIsRefused() {
        val challenge = rawChallenge()
        val signature = LinkAuth.sign(group, "GET", "/l/hello?a=1", challenge, NONCE, "tv-self", 0)
        val request = Request.Builder().url("http://127.0.0.1:$port/l/hello?a=2")
            .header("X-Link-Group", group.id).header("X-Link-Challenge", challenge).header("X-Link-Nonce", NONCE)
            .header("X-Link-Auth", signature).build()
        http.newCall(request).execute().use { assertEquals(401, it.code) }
    }

    @Test fun handlerExceptionAnswers500WithNoMessage() {
        val raw = rawSigned("POST", "/l/boom", ByteArray(3))
        raw.response.use {
            assertEquals(500, it.code)
            val bytes = it.body.bytes()
            assertFalse(String(bytes, Charsets.ISO_8859_1).contains("leaky"))
            // Sealed like every other outcome: one empty final frame.
            assertEquals("1", it.header("X-Link-Sealed"))
            assertArrayEquals(ByteArray(0), opens(bytes, raw.key, raw.exchange, 500))
        }
        runBlocking {
            val got = client.call(peer(), "POST", "/l/boom", ByteArrayInputStream(ByteArray(3)), 3) { code, b -> code to b.readBytes().size }
            assertEquals(500 to 0, got)
        }
    }

    @Test fun aHandlersIoFailureIsAnInternalErrorNotABadRequest() {
        val raw = rawSigned("POST", "/l/disk", ByteArray(3))
        raw.response.use {
            assertEquals(500, it.code)
            val bytes = it.body.bytes()
            assertFalse(String(bytes, Charsets.ISO_8859_1).contains("leaky"))
            assertArrayEquals(ByteArray(0), opens(bytes, raw.key, raw.exchange, 500))
        }
    }

    @Test fun aTamperedRequestBodyIsABadRequest() {
        val raw = rawSigned("POST", "/l/echo", ByteArray(40), mutateBody = { b -> b.copyOf().also { it[3] = (it[3].toInt() xor 1).toByte() } })
        raw.response.use { assertEquals(400, it.code) }
    }

    @Test fun aSealedReplyCannotCarryAStatusThatHasNoBody() {
        for (code in listOf(100, 101, 199, 204, 304)) {
            val raw = rawSigned("POST", "/l/status?code=$code", ByteArray(0))
            raw.response.use {
                assertEquals("code $code", 500, it.code)
                assertEquals("1", it.header("X-Link-Sealed"))
                assertArrayEquals(ByteArray(0), opens(it.body.bytes(), raw.key, raw.exchange, 500))
            }
        }
        val ok = rawSigned("POST", "/l/status?code=200", ByteArray(0))
        ok.response.use { assertEquals(200, it.code) }
    }

    @Test fun aHandlerWithNoReplyAnswersASealedEmptyReply() {
        val raw = rawSigned("POST", "/l/small", ByteArray(2))
        raw.response.use {
            assertEquals(200, it.code)
            assertEquals("1", it.header("X-Link-Sealed"))
            val bytes = it.body.bytes()
            assertEquals(16, bytes.size)
            assertArrayEquals(ByteArray(0), opens(bytes, raw.key, raw.exchange, 200))
        }
        runBlocking {
            assertEquals(200 to 0, client.call(peer(), "POST", "/l/small", ByteArrayInputStream(ByteArray(2)), 2) { c, b -> c to b.readBytes().size })
        }
    }

    @Test fun aHandlerThatDoesNotReadTheBodyStillGetsItChecked() {
        val body = ByteArray(200_000) { it.toByte() }
        val ok = rawSigned("POST", "/l/ignore", body)
        ok.response.use { assertEquals(200, it.code) }
        val altered = rawSigned("POST", "/l/ignore", body, mutateBody = { it.copyOf().also { c -> c[c.size - 1] = (c[c.size - 1].toInt() xor 1).toByte() } })
        altered.response.use {
            assertEquals(400, it.code)
            assertEquals("1", it.header("X-Link-Sealed"))
            assertArrayEquals(ByteArray(0), opens(it.body.bytes(), altered.key, altered.exchange, 400))
        }
        assertEquals(2, ignored.get())
    }

    @Test fun queriesAgreeBetweenClientAndServerInTheHardCases() = runBlocking {
        val cases = mapOf(
            "a=1&a=2" to mapOf("a" to "2"),
            "q=a%2Bb" to mapOf("q" to "a+b"),
            "q=a+b" to mapOf("q" to "a b"),
            "v=x%26y%3Dz&w=%3D%3D" to mapOf("v" to "x&y=z", "w" to "=="),
            "n=%C3%A9%E2%82%AC" to mapOf("n" to "\u00e9\u20ac"),
            "z=1&b=2&a=3" to mapOf("z" to "1", "b" to "2", "a" to "3"),
            "empty=&flag" to mapOf("empty" to "", "flag" to ""),
        )
        for ((query, expected) in cases) {
            seen.clear()
            val got = client.call(peer(), "GET", "/l/hello?$query", null, 0) { code, _ -> code }
            assertEquals(query, 200, got)
            assertEquals(query, expected, seen.single().second)
        }
    }

    @Test fun aRequestForAnotherTvIsRefused() = runBlocking {
        val got = client.call(peer().copy(id = "another-tv"), "GET", "/l/hello", null, 0) { code, b -> code to b.readBytes().size }
        assertEquals(401 to 0, got)
        assertTrue(seen.isEmpty())
    }

    @Test fun beforeTheGroupIsLoadedTheAnswerIs503AndTheClientRetriesLater() = runBlocking {
        ready = false
        assertNull(client.call(peer(), "GET", "/l/hello", null, 0) { code, _ -> code })
        rawSigned("GET", "/l/hello", null).response.use { assertEquals(503, it.code) }
        ready = true
        assertEquals(200, client.call(peer(), "GET", "/l/hello", null, 0) { code, _ -> code })
    }

    @Test fun aForeignGroupIsRefusedWith403() = runBlocking {
        clientGroup = LinkGroup("another-group", ByteArray(32) { 1 }, emptyList())
        val got = client.call(peer(), "GET", "/l/hello", null, 0) { code, b -> code to b.readBytes().size }
        assertEquals(403 to 0, got)
        rawSigned("GET", "/l/hello", null, mutate = { it.header("X-Link-Group", "another-group") }).response.use {
            assertEquals(403, it.code)
            assertEquals("unknown_group", it.body.string())
        }
    }

    @Test fun aTvWithoutAGroupAnswers410() = runBlocking {
        held = null
        val got = client.call(peer(), "GET", "/l/hello", null, 0) { code, _ -> code }
        assertEquals(410, got)
    }

    @Test fun clientWithoutAGroupSendsNothing() = runBlocking {
        clientGroup = null
        assertNull(client.call(peer(), "GET", "/l/hello", null, 0) { code, _ -> code })
        assertTrue(seen.isEmpty())
    }

    @Test fun clientReturnsNullWhenThePeerIsGone() = runBlocking {
        val free = ServerSocket(0).use { it.localPort }
        assertNull(client.call(peer(free), "GET", "/l/hello", null, 0) { code, _ -> code })
    }

    @Test fun clientRefusesAPeerOutsideTheLocalNetwork() = runBlocking {
        val outside = peer().copy(host = "8.8.8.8")
        assertNull(client.call(outside, "GET", "/l/hello", null, 0) { code, _ -> code })
    }
}
