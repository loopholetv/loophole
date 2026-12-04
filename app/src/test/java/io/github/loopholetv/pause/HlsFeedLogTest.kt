package io.github.loopholetv.pause

import android.util.Base64
import io.github.loopholetv.cast.CastHostTest
import io.github.loopholetv.player.ResolvedStream
import io.github.loopholetv.record.HlsAttach
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.util.logging.Handler
import java.util.logging.LogRecord
import java.util.logging.Logger
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLog

/** A keyed HLS feed with a failing segment writes nothing that names a URL, a key or an IV to any log or output. */
@RunWith(RobolectricTestRunner::class)
class HlsFeedLogTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val provider = MockWebServer()

    @After fun tearDown() {
        provider.shutdown()
        scope.cancel()
    }

    @Test fun noUrlKeyOrIvIsLogged() {
        val key = ByteArray(16) { (it + 40).toByte() }
        val iv = ByteArray(16) { (it * 5 + 1).toByte() }
        val seg = CastHostTest.ts(40, 0)
        val encrypted = Cipher.getInstance("AES/CBC/PKCS5Padding").run {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            doFinal(seg)
        }
        val ivHex = iv.joinToString("") { "%02x".format(it) }
        val playlist = "#EXTM3U\n#EXT-X-TARGETDURATION:1\n#EXT-X-MEDIA-SEQUENCE:0\n" +
            "#EXT-X-KEY:METHOD=AES-128,URI=\"secret-key.bin\",IV=0x$ivHex\n" +
            "#EXTINF:1.0,\nfirst-seg.ts\n#EXTINF:1.0,\nmissing-seg.ts\n#EXT-X-ENDLIST\n"
        provider.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/live.m3u8" -> MockResponse().setBody(playlist)
                "/secret-key.bin" -> MockResponse().setBody(Buffer().write(key))
                "/first-seg.ts" -> MockResponse().setBody(Buffer().write(encrypted))
                else -> MockResponse().setResponseCode(404)
            }
        }
        provider.start()
        val stream = ResolvedStream(provider.url("/live.m3u8").toString(), "ProviderAgent/9", mapOf("X-Token" to "tok-123"))
        val jul = StringBuilder()
        val handler = object : Handler() {
            override fun publish(record: LogRecord) {
                jul.append(record.message).append(record.thrown ?: "")
            }

            override fun flush() = Unit
            override fun close() = Unit
        }
        val root = Logger.getLogger("")
        val oldOut = System.out
        val oldErr = System.err
        val printed = ByteArrayOutputStream()
        ShadowLog.clear()
        root.addHandler(handler)
        System.setOut(PrintStream(printed))
        System.setErr(PrintStream(printed))
        val received = ByteArrayOutputStream()
        val end = try {
            runBlocking {
                val feed = HlsFeed(
                    OkHttpClient(), stream, { b, off, n -> received.write(b, off, n); true }, scope,
                    retryDelayMs = 10, pollMs = 20,
                )
                assertTrue(feed.attach() is HlsAttach.Ready)
                feed.run()
            }
        } finally {
            System.setOut(oldOut)
            System.setErr(oldErr)
            root.removeHandler(handler)
        }
        assertEquals(HlsFeedEnd.ENDED, end)
        assertTrue(seg.contentEquals(received.toByteArray()))
        val text = jul.toString() + printed.toString() + ShadowLog.getLogs().joinToString { "${it.tag} ${it.msg} ${it.throwable ?: ""}" }
        val secrets = listOf(
            provider.hostName, provider.port.toString(), "secret-key", "first-seg", "missing-seg", "ProviderAgent", "tok-123",
            key.joinToString("") { "%02x".format(it) }, Base64.encodeToString(key, Base64.NO_WRAP), ivHex,
            Base64.encodeToString(iv, Base64.NO_WRAP),
        )
        for (secret in secrets) assertFalse("a log mentions a secret", secret in text)
    }
}
