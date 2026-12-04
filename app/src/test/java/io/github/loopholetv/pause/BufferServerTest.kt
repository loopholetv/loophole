package io.github.loopholetv.pause

import io.github.loopholetv.cast.CastHostTest
import io.github.loopholetv.cast.net.HttpRequest
import io.github.loopholetv.cast.net.HttpResponse
import io.github.loopholetv.cast.net.LocalHttpServer
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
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

class BufferServerTest {
    private val loopback = InetAddress.getByName("127.0.0.1")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val storage = MemoryStorage()
    private val clock = AtomicLong(0L)
    private val http = LocalHttpServer(scope, maxPerRemote = 16)
    private val bufferServer = BufferServer(http)
    private val client = OkHttpClient.Builder().readTimeout(20, TimeUnit.SECONDS).retryOnConnectionFailure(false).build()
    private var port = 0
    private lateinit var buffer: DiskTsBuffer
    private lateinit var session: PauseSession

    @Before fun setUp() {
        port = http.start(listOf(loopback))
    }

    @After fun tearDown() {
        runBlocking { session.shutdown() }
        http.stop()
        scope.cancel()
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }

    private fun session(windowMs: Long = 60_000L, chunkBytes: Int = PACKET * 100) {
        buffer = DiskTsBuffer(
            storage, PAUSE_FOLDER, windowMs, { Long.MAX_VALUE }, { clock.get() },
            chunkBytes = chunkBytes, readWaitMs = 100,
        )
        session = PauseSession("0123456789abcdef0123456789abcdef", buffer, { bufferServer.urlFor(session) }, scope, { false }, { it.shutdown() }, bufferServer::unregister, tickMs = 600_000)
        bufferServer.register(session)
    }

    private fun append(packets: Int, from: Int = 0) {
        val bytes = CastHostTest.ts(packets, from)
        assertTrue(runBlocking { buffer.append(bytes, 0, bytes.size) })
    }

    private fun get(url: String, range: String? = null): Response {
        val builder = Request.Builder().url(url)
        if (range != null) builder.header("Range", range)
        return client.newCall(builder.build()).execute()
    }

    private fun local(path: String) = "http://127.0.0.1:$port$path"

    private fun read(response: Response, bytes: Long): ByteArray {
        val source = response.body.source()
        source.require(bytes)
        return source.readByteArray(bytes)
    }

    @Test fun rangeAndQueryAreEquivalent() {
        session()
        append(1_000)
        val byQuery = get(local("/pause/${session.id}?from=${PACKET * 100}")).use {
            assertEquals(200, it.code)
            assertEquals("video/mp2t", it.header("Content-Type"))
            read(it, PACKET * 200L)
        }
        val byRange = get(local("/pause/${session.id}"), "bytes=${PACKET * 100}-").use {
            assertEquals(206, it.code)
            assertEquals("video/mp2t", it.header("Content-Type"))
            read(it, PACKET * 200L)
        }
        assertArrayEquals(byQuery, byRange)
        assertEquals((100 until 300).toList(), CastHostTest.counters(byQuery))
    }

    @Test fun aReconnectOfAFromReadContinuesAfterTheBytesAlreadyServed() {
        session()
        append(1_000)
        val url = local("/pause/${session.id}?from=${PACKET * 100}")
        val resumed = get(url, "bytes=${PACKET * 50}-").use { read(it, PACKET * 10L) }
        assertEquals((150 until 160).toList(), CastHostTest.counters(resumed))
    }

    @Test fun withNeitherTheReadStartsAtTheOldestByte() {
        session()
        append(300)
        val body = get(local("/pause/${session.id}")).use { read(it, PACKET * 50L) }
        assertEquals((0 until 50).toList(), CastHostTest.counters(body))
    }

    @Test fun nonLoopbackRemoteIs403() {
        session()
        append(10)
        val answers = mutableListOf<Int>()
        val res = object : HttpResponse {
            override fun start(code: Int, contentType: String?, length: Long?, headers: Map<String, String>) {
                answers += code
            }
            override val body: OutputStream = ByteArrayOutputStream()
        }
        val request = HttpRequest("GET", "/pause/${session.id}", emptyMap(), emptyMap(), InetAddress.getByName("192.0.2.20"))
        runBlocking { bufferServer.handle(request, res) }
        assertEquals(listOf(403), answers)
        assertEquals(0L, (res.body as ByteArrayOutputStream).size().toLong())
    }

    @Test fun unknownSessionIs404() {
        session()
        assertEquals(404, get(local("/pause/ffffffffffffffffffffffffffffffff")).use { it.code })
        assertEquals(404, get(local("/pause/")).use { it.code })
        assertEquals(400, get(local("/pause/${session.id}?from=abc")).use { it.code })
    }

    @Test fun readerMovedForwardAfterOverrun() {
        session(windowMs = 1_000, chunkBytes = PACKET * 10)
        append(30)
        clock.set(5_000)
        append(10)
        val oldestKept = buffer.startByte()
        assertTrue(oldestKept > 0)
        // A start the buffer has already given up begins at the oldest byte kept, and says so.
        val body = get(local("/pause/${session.id}?from=0")).use { read(it, PACKET * 5L) }
        val first = (oldestKept / PACKET).toInt()
        assertEquals((first until first + 5).toList(), CastHostTest.counters(body))
        session.refresh()
        assertEquals(oldestKept, session.state.value.limitReachedAt)
        assertTrue(session.urlAtByte(oldestKept).endsWith("?from=$oldestKept"))
        session.clearLimitReached()
        assertNull(session.state.value.limitReachedAt)
    }

    @Test fun aReaderHoldingAChunkTheBufferMustGiveUpIsEnded() {
        session(windowMs = 1_000, chunkBytes = PACKET * 10)
        append(30)
        val reader = session.openReader(0)
        clock.set(5_000)
        append(10)
        assertEquals(0L, reader.position)
        session.refresh()
        val to = session.state.value.limitReachedAt
        assertNotNull(to)
        assertEquals(-1, reader.read(ByteArray(188), 0, 188))
        session.readerDone(reader)
        assertEquals(to, session.state.value.limitReachedAt)
    }

    @Test fun seekUrlCarriesTheByteBehindLive() {
        session()
        clock.set(0)
        append(100)
        clock.set(10_000)
        append(100)
        clock.set(20_000)
        append(100)
        val url = session.seekToMsBehindLive(10_000)
        val byte = url.substringAfter("?from=").toLong()
        assertEquals(0L, byte % PACKET)
        assertTrue("$byte", byte in PACKET * 100L..PACKET * 200L)
        assertEquals(session.liveUrl(), session.seekToMsBehindLive(0))
        assertEquals("?from=${PACKET * 300L}", session.liveUrl().substring(session.liveUrl().indexOf('?')))
        assertFalse(session.toString().contains(session.id))
    }

    @Test fun endsWithClosedSession() {
        session()
        append(100)
        get(local("/pause/${session.id}?from=0")).use { response ->
            assertEquals(PACKET * 20, read(response, PACKET * 20L).size)
            runBlocking { session.shutdown() }
            // The rest of what was kept may still arrive; then the body ends instead of waiting for more.
            val rest = response.body.source().readByteArray()
            assertTrue(rest.size <= PACKET * 80)
        }
        assertEquals(404, get(local("/pause/${session.id}")).use { it.code })
        assertTrue(storage.names.isEmpty())
    }

    private companion object {
        const val PACKET = 188
    }
}
