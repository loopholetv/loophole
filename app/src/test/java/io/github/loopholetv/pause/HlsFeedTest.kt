package io.github.loopholetv.pause

import io.github.loopholetv.cast.CastHostTest
import io.github.loopholetv.cast.net.LocalHttpServer
import io.github.loopholetv.data.settings.PauseWhere
import io.github.loopholetv.player.ResolvedStream
import io.github.loopholetv.record.HlsAttach
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class HlsFeedTest {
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

    private val hits = ConcurrentHashMap<String, AtomicInteger>()
    private val playlists = ConcurrentHashMap<String, MutableList<String>>()
    private val files = ConcurrentHashMap<String, ByteArray>()
    private val bodyDelayMs = ConcurrentHashMap<String, Long>()
    private val playlistDelayMs = ConcurrentHashMap<String, Long>()
    private val requestHeaders = ConcurrentHashMap<String, String?>()
    private var hub: LiveHub? = null

    @Before fun setUp() {
        provider.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path!!.substringBefore('?')
                val n = hits.getOrPut(path) { AtomicInteger() }.getAndIncrement()
                requestHeaders[path] = request.getHeader("X-Test")
                playlists[path]?.let { list ->
                    val body = list[minOf(n, list.size - 1)]
                    if (body == "404") return MockResponse().setResponseCode(404)
                    val response = MockResponse().setHeader("Content-Type", "application/vnd.apple.mpegurl").setBody(body)
                    playlistDelayMs[path]?.let { ms -> response.setBodyDelay(ms, TimeUnit.MILLISECONDS) }
                    return response
                }
                files[path]?.let {
                    val response = MockResponse().setBody(Buffer().write(it))
                    bodyDelayMs[path]?.let { ms -> response.setBodyDelay(ms, TimeUnit.MILLISECONDS) }
                    return response
                }
                return MockResponse().setResponseCode(404)
            }
        }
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

    private fun seg(i: Int) = CastHostTest.ts(40, i * 40)

    private fun media(first: Int, last: Int, end: Boolean = false, extra: String = "", prefix: String = "s") = buildString {
        append("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:1\n#EXT-X-MEDIA-SEQUENCE:$first\n$extra")
        for (i in first..last) append("#EXTINF:1.0,\n$prefix$i.ts\n")
        if (end) append("#EXT-X-ENDLIST\n")
    }

    private fun stream(path: String = "/live.m3u8") = ResolvedStream(provider.url(path).toString(), "ProviderAgent/9", mapOf("X-Test" to "yes"))

    private class Collected {
        val out = ByteArrayOutputStream()
        var discontinuities = 0
    }

    private fun feed(out: Collected, client: OkHttpClient = upstream, retryDelayMs: Long = 10, stallMs: Long = 60_000) = HlsFeed(
        client, stream(), { b, off, n -> synchronized(out) { out.out.write(b, off, n) }; true }, scope,
        onDiscontinuity = { out.discontinuities++ }, retryDelayMs = retryDelayMs, stallMs = stallMs, pollMs = 20,
    )

    private fun runFeed(out: Collected, feed: HlsFeed = feed(out)): HlsFeedEnd = runBlocking {
        check(feed.attach() is HlsAttach.Ready)
        feed.run()
    }

    private fun bytesOf(vararg i: Int) = i.map { seg(it) }.reduce { a, b -> a + b }

    @Test fun followsALivePlaylistAndWritesSegmentsInOrder() {
        playlists["/live.m3u8"] = mutableListOf(media(0, 2), media(0, 3), media(1, 4, end = true))
        for (i in 0..4) files["/s$i.ts"] = seg(i)
        val out = Collected()
        assertEquals(HlsFeedEnd.ENDED, runFeed(out))
        assertTrue(bytesOf(0, 1, 2, 3, 4).contentEquals(out.out.toByteArray()))
        assertEquals("yes", requestHeaders["/s0.ts"])
        assertEquals(0, out.discontinuities)
    }

    @Test fun aLongFirstWindowStartsNearTheLiveEdge() {
        playlists["/live.m3u8"] = mutableListOf(media(0, 9, end = true))
        for (i in 0..9) files["/s$i.ts"] = seg(i)
        val out = Collected()
        assertEquals(HlsFeedEnd.ENDED, runFeed(out))
        assertTrue(bytesOf(7, 8, 9).contentEquals(out.out.toByteArray()))
    }

    @Test fun neverRepeatsASegment() {
        playlists["/live.m3u8"] = mutableListOf(media(0, 2), media(0, 2), media(0, 3), media(1, 3), media(2, 4, end = true))
        for (i in 0..4) files["/s$i.ts"] = seg(i)
        val out = Collected()
        assertEquals(HlsFeedEnd.ENDED, runFeed(out))
        for (i in 0..4) assertEquals("segment $i", 1, hits["/s$i.ts"]!!.get())
        assertTrue(bytesOf(0, 1, 2, 3, 4).contentEquals(out.out.toByteArray()))
    }

    private fun encrypt(plain: ByteArray, key: ByteArray, iv: ByteArray): ByteArray =
        Cipher.getInstance("AES/CBC/PKCS5Padding").run {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            doFinal(plain)
        }

    @Test fun decryptsAes128Segments() {
        val key = ByteArray(16) { (it + 7).toByte() }
        val explicitIv = ByteArray(16) { (it * 3).toByte() }
        files["/key.bin"] = key
        files["/s5.ts"] = encrypt(seg(5), key, ByteArray(16).also { it[15] = 5 })
        files["/s6.ts"] = encrypt(seg(6), key, explicitIv)
        val hex = explicitIv.joinToString("") { "%02x".format(it) }
        playlists["/live.m3u8"] = mutableListOf(
            "#EXTM3U\n#EXT-X-TARGETDURATION:1\n#EXT-X-MEDIA-SEQUENCE:5\n" +
                "#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"\n#EXTINF:1.0,\ns5.ts\n" +
                "#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\",IV=0x$hex\n#EXTINF:1.0,\ns6.ts\n#EXT-X-ENDLIST\n",
        )
        val out = Collected()
        assertEquals(HlsFeedEnd.ENDED, runFeed(out))
        assertTrue(bytesOf(5, 6).contentEquals(out.out.toByteArray()))
        assertEquals("yes", requestHeaders["/key.bin"])
    }

    @Test fun masterPlaylistPicksTheVariantTheRecorderPicks() {
        playlists["/live.m3u8"] = mutableListOf(
            "#EXTM3U\n" +
                "#EXT-X-STREAM-INF:BANDWIDTH=800000\nlow/index.m3u8\n" +
                "#EXT-X-STREAM-INF:BANDWIDTH=3000000\nhigh/index.m3u8\n" +
                "#EXT-X-STREAM-INF:BANDWIDTH=1500000\nmid/index.m3u8\n",
        )
        for (name in listOf("high", "low", "mid")) playlists["/$name/index.m3u8"] = mutableListOf(media(0, 1, end = true, prefix = name[0].toString()))
        files["/high/h0.ts"] = seg(0)
        files["/high/h1.ts"] = seg(1)
        val out = Collected()
        assertEquals(HlsFeedEnd.ENDED, runFeed(out))
        assertTrue(hits["/low/index.m3u8"] == null && hits["/mid/index.m3u8"] == null)
        assertTrue(bytesOf(0, 1).contentEquals(out.out.toByteArray()))
    }

    @Test fun fmp4IsNotBuffered() {
        playlists["/live.m3u8"] = mutableListOf(media(0, 1, extra = "#EXT-X-MAP:URI=\"init.mp4\"\n"))
        files["/init.mp4"] = byteArrayOf(0, 0, 0, 8) + "ftyp".toByteArray()
        for (i in 0..1) files["/s$i.ts"] = seg(i)
        runBlocking { assertEquals(HlsAttach.Unsupported, feed(Collected()).attach()) }
        val h = newHub()
        assertEquals(HubOpen.NotBuffered(NotBufferedReason.NOT_TS), runBlocking { h.open(stream()) })
        assertEquals(0, hits["/init.mp4"]?.get() ?: 0)
        waitFor("nothing left connected") { openCalls() == 0 }
        assertOneAtATime()
        assertTrue(storage.names.isEmpty())
    }

    @Test fun sampleEncryptionIsNotBuffered() {
        playlists["/live.m3u8"] = mutableListOf(
            "#EXTM3U\n#EXT-X-TARGETDURATION:1\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"k\"\n#EXTINF:1.0,\ns0.ts\n",
        )
        files["/s0.ts"] = seg(0)
        val h = newHub()
        assertEquals(HubOpen.NotBuffered(NotBufferedReason.NOT_TS), runBlocking { h.open(stream()) })
        assertTrue(hits["/s0.ts"] == null)
        assertTrue(storage.names.isEmpty())
    }

    @Test fun oneConnectionForPlaylistAndSegments() {
        playlists["/live.m3u8"] = mutableListOf("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=3000000\nhigh/index.m3u8\n")
        val key = ByteArray(16) { (it + 1).toByte() }
        files["/high/key.bin"] = key
        val keyed = "#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"\n"
        playlists["/high/index.m3u8"] = mutableListOf(media(0, 2, extra = keyed, prefix = "h"), media(0, 3, extra = keyed, prefix = "h"), media(1, 4, end = true, extra = keyed, prefix = "h"))
        for (i in 0..4) {
            files["/high/h$i.ts"] = encrypt(seg(i), key, ByteArray(16).also { it[15] = i.toByte() })
            bodyDelayMs["/high/h$i.ts"] = 60
        }
        val out = Collected()
        assertEquals(HlsFeedEnd.ENDED, runFeed(out))
        assertTrue(bytesOf(0, 1, 2, 3, 4).contentEquals(out.out.toByteArray()))
        assertOneAtATime()
        assertEquals(0, openCalls())
    }

    @Test fun playlistStallRetriesThenGivesUp() {
        playlists["/live.m3u8"] = mutableListOf(media(0, 1), "404")
        for (i in 0..1) files["/s$i.ts"] = seg(i)
        val out = Collected()
        assertEquals(HlsFeedEnd.LOST, runFeed(out))
        // The entry read, the first follow-up and three retries.
        assertEquals(5, hits["/live.m3u8"]!!.get())
        assertTrue(bytesOf(0, 1).contentEquals(out.out.toByteArray()))
    }

    @Test fun aPlaylistThatComesBackIsFollowedOn() {
        playlists["/live.m3u8"] = mutableListOf(media(0, 1), "404", "404", media(0, 2, end = true))
        for (i in 0..2) files["/s$i.ts"] = seg(i)
        val out = Collected()
        assertEquals(HlsFeedEnd.ENDED, runFeed(out))
        assertTrue(bytesOf(0, 1, 2).contentEquals(out.out.toByteArray()))
    }

    @Test fun aPlaylistThatStopsMovingIsLost() {
        playlists["/live.m3u8"] = mutableListOf(media(0, 1))
        for (i in 0..1) files["/s$i.ts"] = seg(i)
        val out = Collected()
        assertEquals(HlsFeedEnd.LOST, runFeed(out, feed(out, stallMs = 300)))
    }

    @Test fun segmentErrorSkipsWithoutStoppingTheBuffer() {
        playlists["/live.m3u8"] = mutableListOf(media(0, 3, end = true))
        for (i in listOf(0, 2, 3)) files["/s$i.ts"] = seg(i)
        val out = Collected()
        assertEquals(HlsFeedEnd.ENDED, runFeed(out))
        // The first look takes the newest three (1 to 3); the one that fails is skipped.
        assertTrue(bytesOf(2, 3).contentEquals(out.out.toByteArray()))
        assertEquals(1, out.discontinuities)
    }

    @Test fun aDiscontinuityTagResyncsTheReader() {
        playlists["/live.m3u8"] = mutableListOf(
            "#EXTM3U\n#EXT-X-TARGETDURATION:1\n#EXT-X-MEDIA-SEQUENCE:0\n#EXTINF:1.0,\ns0.ts\n#EXT-X-DISCONTINUITY\n#EXTINF:1.0,\ns1.ts\n#EXT-X-ENDLIST\n",
        )
        for (i in 0..1) files["/s$i.ts"] = seg(i)
        val out = Collected()
        assertEquals(HlsFeedEnd.ENDED, runFeed(out))
        assertEquals(1, out.discontinuities)
    }

    @Test fun aSinkThatStopsEndsTheFeed() {
        playlists["/live.m3u8"] = mutableListOf(media(0, 2))
        for (i in 0..2) files["/s$i.ts"] = seg(i)
        val taken = AtomicInteger()
        val f = HlsFeed(upstream, stream(), { _, _, _ -> taken.incrementAndGet() < 2 }, scope, pollMs = 20)
        val end = runBlocking {
            f.attach()
            f.run()
        }
        assertEquals(HlsFeedEnd.STOPPED, end)
        assertTrue(hits["/s2.ts"] == null)
    }

    // Through the hub and the loopback server.

    private fun newHub() = LiveHub(
        upstream, scope, bufferServer,
        target = { PauseTarget(storage, PauseWhere.TV) },
        minutes = { 10 },
        clockMs = { System.nanoTime() / 1_000_000 },
        readWaitMs = 200,
        reconnectDelayMs = 20,
    ).also { hub = it }

    private fun opened(h: LiveHub): HubOpen.Playing {
        val result = runBlocking { h.open(stream()) }
        return result as? HubOpen.Playing ?: throw AssertionError("not playing: $result")
    }

    private fun get(url: String): Response = player.newCall(Request.Builder().url(url).build()).execute()

    private fun read(response: Response, bytes: Long): ByteArray {
        val source = response.body.source()
        source.require(bytes)
        return source.readByteArray(bytes)
    }

    @Test fun bufferAndSeekWorkOnHlsLikeTs() {
        playlists["/live.m3u8"] = mutableListOf(media(0, 2), media(0, 3), media(1, 4), media(2, 5))
        for (i in 0..5) files["/s$i.ts"] = seg(i)
        val h = newHub()
        val playing = opened(h)
        val size = seg(0).size.toLong()
        get(playing.url).use { assertTrue(bytesOf(0, 1, 2).contentEquals(read(it, size * 3))) }
        get(playing.session.urlAtByte(size)).use { assertTrue(seg(1).contentEquals(read(it, size))) }
        get(playing.session.urlAtByte(size * 2 + 188 * 10L)).use {
            assertTrue(seg(2).copyOfRange(188 * 10, seg(2).size).contentEquals(read(it, size - 188 * 10)))
        }
        // The same bytes again after the playlist moved on: no segment was fetched twice.
        waitFor("later segments") { hits["/s4.ts"] != null }
        for (i in 0..4) assertEquals("segment $i", 1, hits["/s$i.ts"]!!.get())
        assertOneAtATime()
    }

    @Test fun aSegmentErrorLeavesTheSessionPlaying() {
        playlists["/live.m3u8"] = mutableListOf(media(0, 1), media(0, 3))
        for (i in listOf(0, 2, 3)) files["/s$i.ts"] = seg(i)
        val h = newHub()
        val playing = opened(h)
        get(playing.url).use { assertTrue(bytesOf(0, 2, 3).contentEquals(read(it, seg(0).size * 3L))) }
        assertEquals(null, playing.session.state.value.ended)
    }

    @Test fun aPlaylistThatNeverComesBackEndsTheSessionAsProviderLost() {
        playlists["/live.m3u8"] = mutableListOf(media(0, 1), "404")
        for (i in 0..1) files["/s$i.ts"] = seg(i)
        val h = newHub()
        val playing = opened(h)
        waitFor("session ended") { playing.session.state.value.ended != null }
        assertEquals(EndReason.PROVIDER_LOST, playing.session.state.value.ended)
        waitFor("nothing left connected") { openCalls() == 0 }
        assertOneAtATime()
    }

    @Test fun releaseThenOpenNeverOverlapsOnHls() {
        playlists["/live.m3u8"] = mutableListOf(media(0, 2))
        playlists["/other.m3u8"] = mutableListOf(media(0, 2, prefix = "o"))
        for (i in 0..2) {
            files["/s$i.ts"] = seg(i)
            files["/o$i.ts"] = seg(i)
            bodyDelayMs["/s$i.ts"] = 150
        }
        val h = newHub()
        opened(h)
        // The first channel is in the middle of a segment when the second is asked for.
        Thread.sleep(100)
        val second = runBlocking { h.open(stream("/other.m3u8")) }
        assertTrue(second.toString(), second is HubOpen.Playing)
        assertOneAtATime()
        runBlocking { h.release() }
        assertEquals(0, openCalls())
        assertTrue(storage.names.isEmpty())
    }

    @Test fun anOpenCancelledWhileReadingTheVariantLeavesNothingConnected() {
        playlists["/live.m3u8"] = mutableListOf("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\nv.m3u8\n")
        playlists["/v.m3u8"] = mutableListOf(media(0, 2))
        playlistDelayMs["/v.m3u8"] = 5_000
        for (i in 0..2) files["/s$i.ts"] = seg(i)
        val h = newHub()
        val opening = scope.async { h.open(stream()) }
        waitFor("the variant request started") { synchronized(upstreamLog) { "start /v.m3u8" in upstreamLog } }
        val started = System.nanoTime()
        runBlocking { h.release() }
        val result = runBlocking { opening.await() }
        assertEquals(HubOpen.Busy(503), result)
        assertTrue("release did not wait for the delayed body", System.nanoTime() - started < TimeUnit.SECONDS.toNanos(4))
        assertEquals(0, openCalls())
        assertOneAtATime()
        assertEquals(0, hits["/s0.ts"]?.get() ?: 0)
        assertTrue(storage.names.isEmpty())
    }

    @Test fun aVariantThatCannotBeReadIsBusy() {
        playlists["/live.m3u8"] = mutableListOf("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\nv.m3u8\n")
        playlists["/v.m3u8"] = mutableListOf("404")
        val h = newHub()
        assertEquals(HubOpen.Busy(503), runBlocking { h.open(stream()) })
        waitFor("nothing left connected") { openCalls() == 0 }
        assertOneAtATime()
        assertTrue(storage.names.isEmpty())
    }

    @Test fun aSetupFailureAfterTheVariantIsReadLeavesNothingConnected() {
        playlists["/live.m3u8"] = mutableListOf(media(0, 2))
        for (i in 0..2) files["/s$i.ts"] = seg(i)
        val broken = BufferServer(LocalHttpServer(scope, newListener = { throw IOException("no socket") }))
        val h = LiveHub(
            upstream, scope, broken,
            target = { PauseTarget(storage, PauseWhere.TV) },
            minutes = { 10 },
            clockMs = { System.nanoTime() / 1_000_000 },
            reconnectDelayMs = 20,
        ).also { hub = it }
        assertEquals(HubOpen.NotBuffered(NotBufferedReason.STORAGE_UNAVAILABLE), runBlocking { h.open(stream()) })
        waitFor("nothing left connected") { openCalls() == 0 }
        assertEquals(0, hits["/s0.ts"]?.get() ?: 0)
        assertOneAtATime()
        assertTrue(storage.names.isEmpty())
    }

    private fun endOf(session: PauseSession): EndReason? {
        waitFor("session ended") { session.state.value.ended != null }
        return session.state.value.ended
    }

    @Test fun aFinishedStreamEndsTheSessionAsStopped() {
        playlists["/live.m3u8"] = mutableListOf(media(0, 2, end = true))
        for (i in 0..2) files["/s$i.ts"] = seg(i)
        val playing = opened(newHub())
        assertEquals(EndReason.STOPPED, endOf(playing.session))
        waitFor("nothing left connected") { openCalls() == 0 }
    }

    @Test fun aSwitchToSampleEncryptionMidStreamEndsTheSessionAsProviderLost() {
        playlists["/live.m3u8"] = mutableListOf(
            media(0, 1),
            media(0, 1) + "#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"k\"\n#EXTINF:1.0,\ns2.ts\n",
        )
        for (i in 0..2) files["/s$i.ts"] = seg(i)
        val playing = opened(newHub())
        assertEquals(EndReason.PROVIDER_LOST, endOf(playing.session))
        assertEquals(0, hits["/s2.ts"]?.get() ?: 0)
    }

    @Test fun aSwitchToFragmentedMp4MidStreamEndsTheSessionAsProviderLost() {
        playlists["/live.m3u8"] = mutableListOf(
            media(0, 1),
            media(0, 1) + "#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:1.0,\ns2.ts\n",
        )
        for (i in 0..2) files["/s$i.ts"] = seg(i)
        files["/init.mp4"] = byteArrayOf(0, 0, 0, 8) + "ftyp".toByteArray()
        val playing = opened(newHub())
        assertEquals(EndReason.PROVIDER_LOST, endOf(playing.session))
        assertEquals(0, hits["/init.mp4"]?.get() ?: 0)
    }

    private fun waitFor(what: String, check: () -> Boolean) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        while (!check()) {
            if (System.nanoTime() > until) throw AssertionError("timed out: $what")
            Thread.sleep(20)
        }
    }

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
}
