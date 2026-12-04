package io.github.loopholetv.link

import io.github.loopholetv.cast.CastPeer
import io.github.loopholetv.cast.CastStatus
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Collections
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The sending side against a peer that does not behave: a fake server under the test's control. */
@RunWith(RobolectricTestRunner::class)
class LinkClientTest {
    private val group = LinkGroup("group-1", ByteArray(32) { (it + 3).toByte() }, emptyList())
    private val fixedChallenge = "c".repeat(32)
    private val server = MockWebServer()
    private val client = LinkClient(OkHttpClient(), group = { group })
    private val requests: MutableList<RecordedRequest> = Collections.synchronizedList(mutableListOf())
    private val bodies: MutableList<ByteArray> = Collections.synchronizedList(mutableListOf())

    /** What the fake answers a request with, given the exchange it can derive from the request's headers. */
    private var answer: (exchange: String) -> MockResponse = { sealed(it, 200, "pong") }

    private fun sealedBytes(exchange: String, status: Int, text: String, last: Boolean = true): ByteArray {
        val key = LinkFrames.deriveKey(group.key, exchange)
        val out = ByteArrayOutputStream()
        val plain = text.toByteArray()
        LinkFrames.seal(key, exchange, ByteArrayInputStream(plain), plain.size.toLong(), out, response = true, status = status)
        return if (last) out.toByteArray() else ByteArray(0)
    }

    private fun sealed(exchange: String, status: Int, text: String, servedAs: Int = status): MockResponse =
        MockResponse().setResponseCode(servedAs).addHeader("X-Link-Sealed", "1")
            .setBody(Buffer().write(sealedBytes(exchange, status, text)))

    @Before fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path == "/l/challenge") return MockResponse().setBody("""{"c":"$fixedChallenge"}""")
                requests += request
                bodies += request.body.readByteArray()
                return answer(fixedChallenge + request.getHeader("X-Link-Nonce").orEmpty())
            }
        }
        server.start()
    }

    @After fun tearDown() = server.shutdown()

    private fun peer() = CastPeer("tv-self", "Peer", "127.0.0.1", server.port, CastStatus.IDLE, true, null, null, null, 0)

    private fun post(text: String = "ping") = runBlocking {
        client.call(peer(), "POST", "/l/echo", ByteArrayInputStream(text.toByteArray()), text.length.toLong()) { code, b ->
            code to String(b.readBytes())
        }
    }

    @Test fun aSealedReplyIsRead() {
        assertEquals(200 to "pong", post())
    }

    @Test fun aPeerThatRepeatsAChallengeStillGetsFreshKeys() {
        post()
        post()
        val nonces = requests.map { it.getHeader("X-Link-Nonce") }
        assertEquals(2, nonces.size)
        assertNotEquals(nonces[0], nonces[1])
        assertEquals(32, nonces[0]!!.length)
        // Same challenge, same plain body: different signatures and different sealed bytes.
        assertNotEquals(requests[0].getHeader("X-Link-Auth"), requests[1].getHeader("X-Link-Auth"))
        assertNotEquals(bodies[0].toList(), bodies[1].toList())
    }

    @Test fun anOldReplyReplayedToANewRequestFails() {
        var saved: ByteArray? = null
        answer = { exchange ->
            val current = saved
            if (current == null) {
                sealed(exchange, 200, "first").also { saved = sealedBytes(exchange, 200, "first") }
            } else {
                MockResponse().addHeader("X-Link-Sealed", "1").setBody(Buffer().write(current))
            }
        }
        assertEquals(200 to "first", post())
        assertNull(post())
    }

    @Test fun aStatusRewrittenOnTheWayFails() {
        answer = { sealed(it, 200, "pong", servedAs = 404) }
        assertNull(post())
        answer = { sealed(it, 404, "gone", servedAs = 200) }
        assertNull(post())
        answer = { sealed(it, 404, "gone") }
        assertEquals(404 to "gone", post())
    }

    @Test fun anUnsealedSuccessIsAFailure() {
        for (code in listOf(200, 404, 500)) {
            answer = { MockResponse().setResponseCode(code).setBody("pong") }
            assertNull("code $code", post())
        }
    }

    @Test fun onlyTheEarlyRefusalsAreBelievedUnsealed() {
        for (code in listOf(401, 403, 410, 413, 429)) {
            answer = { MockResponse().setResponseCode(code) }
            assertEquals(code to "", post())
        }
        answer = { MockResponse().setResponseCode(503) }
        assertNull(post())
    }

    @Test fun aReplyCutBeforeItsLastFrameFails() {
        val long = "x".repeat(LinkFrames.FRAME_MAX * 2 + 10)
        answer = { exchange ->
            val whole = sealedBytes(exchange, 200, long)
            MockResponse().addHeader("X-Link-Sealed", "1")
                .setBody(Buffer().write(whole.copyOf(LinkFrames.FRAME_MAX + 16)))
        }
        assertNull(post())
    }

    @Test fun aReplyWhoseEndIsAlteredFailsEvenIfTheReaderStopsEarly() {
        answer = { exchange ->
            val whole = sealedBytes(exchange, 200, "x".repeat(LinkFrames.FRAME_MAX + 10))
            whole[whole.size - 1] = (whole[whole.size - 1].toInt() xor 1).toByte()
            MockResponse().addHeader("X-Link-Sealed", "1").setBody(Buffer().write(whole))
        }
        val got = runBlocking {
            client.call(peer(), "POST", "/l/echo", ByteArrayInputStream(ByteArray(1)), 1) { code, b -> code to b.read() }
        }
        assertNull(got)
    }

    @Test fun anEmptySealedReplyIsAFrameNotNothing() {
        answer = { MockResponse().addHeader("X-Link-Sealed", "1") }
        assertNull(post())
        answer = { sealed(it, 200, "") }
        assertEquals(200 to "", post())
    }
}
