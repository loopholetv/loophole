package io.github.loopholetv.pause

import io.github.loopholetv.cast.CastHostTest
import io.github.loopholetv.cast.net.LocalHttpServer
import io.github.loopholetv.data.settings.PauseWhere
import io.github.loopholetv.player.ResolvedStream
import java.io.IOException
import java.net.InetAddress
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LiveHubTest {
    private val loopback = InetAddress.getByName("127.0.0.1")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val provider = MockWebServer()
    private val upstreamLog: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val upstream = OkHttpClient.Builder()
        .eventListenerFactory { UpstreamLog(upstreamLog) }
        .connectionPool(okhttp3.ConnectionPool())
        .readTimeout(20, TimeUnit.SECONDS)
        .build()
    private val player = OkHttpClient.Builder().readTimeout(20, TimeUnit.SECONDS).retryOnConnectionFailure(false).build()
    private val http = LocalHttpServer(scope, maxPerRemote = 16)
    private val bufferServer = BufferServer(http)
    private val storage = MemoryStorage()
    private var storageAvailable = true
    private var where = PauseWhere.TV
    @Volatile private var clockOffset = 0L

    @Before fun setUp() {
        provider.start()
        http.start(listOf(loopback))
    }

    @After fun tearDown() {
        runBlocking { hub?.release() }
        waitFor("every provider call ended") { openCalls() == 0 }
        http.stop()
        provider.shutdown()
        scope.cancel()
        player.dispatcher.executorService.shutdown()
        player.connectionPool.evictAll()
        upstream.dispatcher.executorService.shutdown()
        upstream.connectionPool.evictAll()
    }

    private var hub: LiveHub? = null

    private fun newHub(chunkBytes: Int = 16 shl 20, server: BufferServer = bufferServer) = LiveHub(
        upstream, scope, server,
        target = { PauseTarget(storage.takeIf { storageAvailable }, where) },
        minutes = { 10 },
        clockMs = { System.nanoTime() / 1_000_000 + clockOffset },
        chunkBytes = chunkBytes,
        readWaitMs = 200,
        reconnectDelayMs = 50,
    ).also { hub = it }

    private fun stream(path: String) = ResolvedStream(provider.url(path).toString(), "ProviderAgent/9", emptyMap())

    /** A live-like stream: [packets] packets at about 1.9 MB/s. */
    private fun live(packets: Int = 40_000, from: Int = 0) = MockResponse().setHeader("Content-Type", "video/mp2t")
        .setBody(Buffer().write(CastHostTest.ts(packets, from)))
        .throttleBody(PACKET * 100L, 10, TimeUnit.MILLISECONDS)

    private fun opened(h: LiveHub, path: String = "/live/1.ts"): HubOpen.Playing {
        val result = runBlocking { h.open(stream(path)) }
        return result as? HubOpen.Playing ?: throw AssertionError("not playing: $result")
    }

    private fun get(url: String): Response = player.newCall(Request.Builder().url(url).build()).execute()

    private fun read(response: Response, bytes: Long): ByteArray {
        val source = response.body.source()
        source.require(bytes)
        return source.readByteArray(bytes)
    }

    private fun waitFor(what: String, check: () -> Boolean) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        while (!check()) {
            if (System.nanoTime() > until) throw AssertionError("timed out: $what")
            Thread.sleep(20)
        }
    }

    /** Provider calls started and not yet ended. */
    private fun openCalls(): Int = synchronized(upstreamLog) { upstreamLog.count { it.startsWith("start") } - upstreamLog.count { it.startsWith("end") } }

    private fun assertOneAtATime() {
        var open = 0
        synchronized(upstreamLog) {
            upstreamLog.forEach {
                if (it.startsWith("start")) open++ else open--
                assertTrue(upstreamLog.toString(), open in 0..1)
            }
        }
    }

    @Test fun bufferedPlayerIsTheOnlyProviderFetch() {
        provider.enqueue(live())
        val h = newHub()
        val playing = opened(h)
        val session = playing.session
        get(playing.url).use { assertEquals(PACKET * 500, read(it, PACKET * 500L).size) }
        // The picture is paused for 10 s (the buffer's clock jumps; the provider keeps sending): nothing reads.
        Thread.sleep(1_000)
        clockOffset += 10_000
        Thread.sleep(500)
        session.refresh()
        assertTrue(session.state.value.bufferedMs >= 10_000)
        repeat(3) {
            get(session.seekToMsBehindLive(10_000)).use { read(it, PACKET * 100L) }
            get(session.urlAtByte(PACKET * 50L)).use { read(it, PACKET * 100L) }
            get(session.liveUrl()).use { assertEquals(PACKET * 50, read(it, PACKET * 50L).size) }
        }
        assertEquals(1, provider.requestCount)
        assertOneAtATime()
    }

    @Test fun seekDoesNotRefetch() {
        provider.enqueue(live())
        val h = newHub()
        val playing = opened(h)
        get(playing.url).use { assertEquals((0 until 400).toList(), CastHostTest.counters(read(it, PACKET * 400L))) }
        get(playing.session.urlAtByte(PACKET * 100L)).use {
            assertEquals((100 until 200).toList(), CastHostTest.counters(read(it, PACKET * 100L)))
        }
        assertEquals(1, provider.requestCount)
    }

    @Test fun releaseThenOpenNeverOverlaps() {
        provider.enqueue(live())
        provider.enqueue(live())
        val h = newHub()
        val first = opened(h, "/live/a.ts")
        get(first.url).use { read(it, PACKET * 100L) }
        val second = opened(h, "/live/b.ts")
        get(second.url).use { read(it, PACKET * 100L) }
        val log = synchronized(upstreamLog) { upstreamLog.toList() }
        assertTrue(log.toString(), log.indexOf("end /live/a.ts") in 0 until log.indexOf("start /live/b.ts"))
        assertOneAtATime()
        assertEquals(2, provider.requestCount)
        // The first buffer is gone; only the second one's files are left.
        assertTrue(storage.names.all { it.startsWith("$PAUSE_FOLDER/buf-") })
        assertEquals(404, get(first.url).use { it.code })
    }

    @Test fun busyProviderRetriesLikeCast() {
        provider.enqueue(MockResponse().setResponseCode(403))
        provider.enqueue(live())
        val h = newHub()
        val started = System.nanoTime()
        val playing = opened(h)
        assertTrue(System.nanoTime() - started >= TimeUnit.MILLISECONDS.toNanos(500))
        get(playing.url).use { read(it, PACKET * 100L) }
        assertEquals(2, provider.requestCount)
        assertOneAtATime()
    }

    @Test fun refusalCodesPassThrough() {
        val h = newHub()
        provider.enqueue(MockResponse().setResponseCode(404))
        assertEquals(HubOpen.Busy(404), runBlocking { h.open(stream("/live/1.ts")) })
        provider.enqueue(MockResponse().setResponseCode(500))
        assertEquals(HubOpen.Busy(500), runBlocking { h.open(stream("/live/1.ts")) })
        // A busy-style answer is asked again once before it counts.
        repeat(2) { provider.enqueue(MockResponse().setResponseCode(429)) }
        assertEquals(HubOpen.Busy(429), runBlocking { h.open(stream("/live/1.ts")) })
        assertEquals(HubOpen.Busy(503), runBlocking { h.open(ResolvedStream("http://127.0.0.1:1/live.ts", "UA", emptyMap())) })
        assertEquals(4, provider.requestCount)
        assertOneAtATime()
        assertTrue(storage.names.isEmpty())
    }

    @Test fun nonTsStreamIsNotBuffered() {
        provider.enqueue(MockResponse().setHeader("Content-Type", "video/mp4").setBody(Buffer().write(ByteArray(4_000) { 1 })))
        val h = newHub()
        assertEquals(HubOpen.NotBuffered(NotBufferedReason.NOT_TS), runBlocking { h.open(stream("/film.mp4")) })
        provider.enqueue(MockResponse().setHeader("Content-Type", "application/vnd.apple.mpegurl").setBody("#EXTM3U\n#EXT-X-VERSION:3\n"))
        assertEquals(HubOpen.NotBuffered(NotBufferedReason.NOT_TS), runBlocking { h.open(stream("/live.m3u8")) })
        assertEquals(2, provider.requestCount)
        assertOneAtATime()
        assertTrue(storage.names.isEmpty())
    }

    @Test fun lessThanFiveMinutesFitsIsNotBuffered() {
        // 1 GiB is kept free; 100 MiB left is under two minutes at 8 Mbps.
        storage.free = (1L shl 30) + (100L shl 20)
        val h = newHub()
        assertEquals(HubOpen.NotBuffered(NotBufferedReason.NOT_ENOUGH_SPACE), runBlocking { h.open(stream("/live/1.ts")) })
        assertEquals(0, provider.requestCount)
        assertTrue(storage.names.isEmpty())
    }

    @Test fun noStorageIsNotBufferedAndAsksNothing() {
        storageAvailable = false
        val h = newHub()
        assertEquals(HubOpen.NotBuffered(NotBufferedReason.STORAGE_UNAVAILABLE), runBlocking { h.open(stream("/live/1.ts")) })
        storageAvailable = true
        storage.free = null
        assertEquals(HubOpen.NotBuffered(NotBufferedReason.STORAGE_UNAVAILABLE), runBlocking { h.open(stream("/live/1.ts")) })
        assertEquals(0, provider.requestCount)
    }

    @Test fun bufferWritesNeverWaitForThePlayer() {
        provider.enqueue(live(60_000))
        val h = newHub()
        opened(h)
        // Nobody reads: the buffer still takes everything the provider sends.
        waitFor("2 MB buffered") { storage.totalBytes > 2_000_000 }
        assertEquals(1, provider.requestCount)
    }

    @Test fun reconnectsToProviderWithoutDroppingTheBuffer() {
        provider.enqueue(
            MockResponse().setHeader("Content-Type", "video/mp2t").setBody(Buffer().write(CastHostTest.ts(2_000)))
                .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY),
        )
        provider.enqueue(live(20_000, from = 100_000))
        val h = newHub()
        val playing = opened(h)
        get(playing.url).use { response ->
            val seen = mutableListOf<Int>()
            while (seen.none { it >= 100_000 }) seen += CastHostTest.counters(read(response, PACKET * 50L))
            assertEquals("the first stretch is still there", 0, seen.first())
            assertTrue(seen.indexOfFirst { it >= 100_000 } > 0)
            // No packet is repeated or torn at the join.
            assertEquals(seen.sorted(), seen)
        }
        assertEquals(2, provider.requestCount)
        assertOneAtATime()
    }

    @Test fun providerThatNeverComesBackEndsTheBuffer() {
        provider.enqueue(
            MockResponse().setHeader("Content-Type", "video/mp2t").setBody(Buffer().write(CastHostTest.ts(500)))
                .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY),
        )
        repeat(8) { provider.enqueue(MockResponse().setResponseCode(404)) }
        val h = newHub()
        val playing = opened(h)
        waitFor("buffer ended") { playing.session.state.value.ended == EndReason.PROVIDER_LOST }
        waitFor("files deleted") { storage.names.isEmpty() }
        // The first request plus exactly three tries.
        assertEquals(4, provider.requestCount)
        assertEquals(null, playing.session.state.value.degraded)
        assertOneAtATime()
    }

    @Test fun stoppedDeletesTheFolder() {
        provider.enqueue(live())
        val h = newHub()
        val playing = opened(h)
        get(playing.url).use { read(it, PACKET * 100L) }
        assertTrue(storage.names.isNotEmpty())
        runBlocking { h.release() }
        assertTrue(storage.names.isEmpty())
        assertTrue(synchronized(upstreamLog) { upstreamLog.last() }.startsWith("end"))
        assertEquals(404, get(playing.url).use { it.code })
        assertEquals(EndReason.STOPPED, playing.session.state.value.ended)
    }

    @Test fun closingTheSessionReleasesTheProvider() {
        provider.enqueue(live())
        val h = newHub()
        val playing = opened(h)
        get(playing.url).use { read(it, PACKET * 100L) }
        runBlocking { playing.session.close() }
        assertTrue(storage.names.isEmpty())
        assertTrue(synchronized(upstreamLog) { upstreamLog.last() }.startsWith("end"))
    }

    @Test fun crashLeavesOnlySweepableFiles() {
        provider.enqueue(live())
        val h = newHub()
        val playing = opened(h)
        get(playing.url).use { read(it, PACKET * 100L) }
        // Whatever a crash leaves behind sits in one folder and says nothing about the channel.
        val before = storage.names
        assertTrue(before.isNotEmpty())
        assertTrue(before.toString(), before.all { it.matches(Regex("$PAUSE_FOLDER/buf-\\d+\\.ts")) })
        runBlocking { DiskTsBuffer.sweep(storage, PAUSE_FOLDER) }
        assertTrue(storage.names.none { it in before })
    }

    @Test fun diskFailureKeepsLiveFlowingFromMemory() {
        provider.enqueue(live(60_000))
        val h = newHub(chunkBytes = PACKET * 400)
        val playing = opened(h)
        get(playing.url).use { read(it, PACKET * 100L) }
        storage.failWrites = true
        waitFor("off for now") { playing.session.refresh(); playing.session.state.value.degraded == Degraded.OFF_FOR_NOW }
        get(playing.session.liveUrl()).use { response ->
            val got = CastHostTest.counters(read(response, PACKET * 200L))
            assertEquals((got.first() until got.first() + 200).toList(), got)
        }
        assertEquals(1, provider.requestCount)
    }

    @Test fun anOpenCancelledByAReleaseGivesUpAndLeavesNothingConnected() {
        provider.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val h = newHub()
        val pending = scope.async { h.open(stream("/live/1.ts")) }
        waitFor("request made") { provider.requestCount == 1 }
        runBlocking { h.release() }
        assertEquals(HubOpen.Busy(503), runBlocking { pending.await() })
        assertTrue(storage.names.isEmpty())
    }

    @Test fun aShortFiniteBodyIsNotAskedForForever() {
        provider.enqueue(MockResponse().setHeader("Content-Type", "video/mp2t").setBody(Buffer().write(CastHostTest.ts(300))))
        repeat(3) { provider.enqueue(MockResponse().setHeader("Content-Type", "video/mp2t").setBody(Buffer().write(CastHostTest.ts(300)))) }
        repeat(5) { provider.enqueue(MockResponse().setResponseCode(404)) }
        val h = newHub()
        val playing = opened(h)
        waitFor("session over") { playing.session.state.value.ended == EndReason.PROVIDER_LOST }
        assertEquals(4, provider.requestCount)
        assertOneAtATime()
    }

    @Test fun releaseDuringTheReconnectDelayLeavesNothingConnected() {
        provider.enqueue(
            MockResponse().setHeader("Content-Type", "video/mp2t").setBody(Buffer().write(CastHostTest.ts(500)))
                .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY),
        )
        provider.enqueue(live())
        val slow = LiveHub(
            upstream, scope, bufferServer, { PauseTarget(storage, where) }, { 10 }, { System.nanoTime() / 1_000_000 },
            readWaitMs = 200, reconnectDelayMs = 3_000,
        ).also { hub = it }
        val playing = opened(slow)
        waitFor("first body ended") { openCalls() == 0 }
        runBlocking { slow.release() }
        assertEquals(1, provider.requestCount)
        assertEquals(0, openCalls())
        assertTrue(storage.names.isEmpty())
        assertEquals(EndReason.STOPPED, playing.session.state.value.ended)
    }

    @Test fun releaseDuringTheProbeEndsTheCallAndNothingOverlaps() {
        provider.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        provider.enqueue(live())
        val h = newHub()
        val pending = scope.async { h.open(stream("/live/1.ts")) }
        waitFor("request made") { provider.requestCount == 1 }
        runBlocking { h.release() }
        assertEquals(HubOpen.Busy(503), runBlocking { pending.await() })
        waitFor("call ended") { openCalls() == 0 }
        // The next open starts only after the first call is over.
        opened(h, "/live/2.ts")
        val log = synchronized(upstreamLog) { upstreamLog.toList() }
        assertTrue(log.toString(), log.indexOf("end /live/1.ts") in 0 until log.indexOf("start /live/2.ts"))
    }

    @Test fun aSetupFailureAfterTheProbeClosesTheProviderConnection() {
        provider.enqueue(live())
        val broken = BufferServer(LocalHttpServer(scope, newListener = { throw IOException("no socket") }))
        val h = newHub(server = broken)
        assertEquals(HubOpen.NotBuffered(NotBufferedReason.STORAGE_UNAVAILABLE), runBlocking { h.open(stream("/live/1.ts")) })
        waitFor("call ended") { openCalls() == 0 }
        assertEquals(1, provider.requestCount)
        assertTrue(storage.names.isEmpty())
    }

    /** A release that comes before the pump's coroutine got a thread must still close the provider's response. */
    @Test fun aReleaseBeforeThePumpHasStartedStillEndsTheCall() {
        val busy = CountDownLatch(1)
        provider.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                // Every IO thread is taken from here on, so the pump launched after the probe cannot start.
                repeat(200) { scope.launch(Dispatchers.IO) { busy.await() } }
                return live()
            }
        }
        val h = newHub()
        opened(h)
        val releasing = Thread { runBlocking { h.release() } }.also { it.start() }
        Thread.sleep(300)
        busy.countDown()
        releasing.join(10_000)
        waitFor("call ended") { openCalls() == 0 }
    }

    @Test fun aLateCloseOfAnOldSessionDoesNotTouchTheNewOpen() {
        provider.enqueue(live())
        provider.enqueue(live())
        val h = newHub()
        val old = opened(h, "/live/a.ts")
        val fresh = opened(h, "/live/b.ts")
        runBlocking { old.session.close() }
        get(fresh.url).use { assertEquals(PACKET * 50, read(it, PACKET * 50L).size) }
        assertEquals(2, provider.requestCount)
        assertEquals(null, fresh.session.state.value.ended)
    }

    /** Calls starting and ending, so overlapping provider requests show up. */
    private class UpstreamLog(private val log: MutableList<String>) : EventListener() {
        override fun callStart(call: Call) {
            log += "start ${call.request().url.encodedPath}"
        }

        override fun callEnd(call: Call) {
            log += "end ${call.request().url.encodedPath}"
        }

        override fun callFailed(call: Call, ioe: IOException) {
            log += "end ${call.request().url.encodedPath}"
        }
    }

    private companion object {
        const val PACKET = 188
    }
}
