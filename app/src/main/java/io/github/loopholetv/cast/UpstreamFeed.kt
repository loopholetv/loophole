package io.github.loopholetv.cast

import io.github.loopholetv.cast.relay.HlsRelay
import io.github.loopholetv.cast.relay.TsRelay
import io.github.loopholetv.player.ResolvedStream
import io.github.loopholetv.player.SWITCH_RETRY_HTTP_CODES
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** What a provider's body turned out to be. */
internal enum class Kind { TS, HLS, UNSUPPORTED }

internal sealed interface Probe {
    /** A body still being received: TS keeps reading it, anything else is closed. */
    class Opened(val response: Response, val call: Call, val kind: Kind) : Probe

    /** An HLS entry playlist, read whole so the relay doesn't request the link again. */
    class Playlist(val prefetched: HlsRelay.Prefetched) : Probe

    /** [answered]: the provider itself sent [code], rather than this TV failing to reach it. */
    class Refused(val code: Int, val answered: Boolean = false) : Probe
}

/**
 * The one request a provider is asked for, shared by everything that reads a live stream upstream:
 * the cast relay and the pause buffer. It asks for [ResolvedStream], waits for the answer and enough of
 * the body to tell what it is, asks a busy-style refusal once more, and copies a TS body on to a sink.
 * Nothing here logs a URL, header or body.
 *
 * Callers keep one request at a time: they close the previous upstream ([evict] included) before
 * the next [probe], and cancel an open one with [cancelProbe].
 */
internal class UpstreamFeed(private val http: OkHttpClient) {
    @Volatile private var probing: Call? = null

    /** Test hook: runs in [probe] just before its call is published for [cancelProbe] to cancel. */
    @Volatile internal var beforePublish: (() -> Unit)? = null

    /** Test hook: runs on IO as a probe finishes, before the opening coroutine resumes. */
    @Volatile internal var onProbed: (() -> Unit)? = null

    /** Cancels the request [probe] is waiting on, if any. */
    fun cancelProbe() {
        probing?.cancel()
    }

    /**
     * [probe], asked once more after [BUSY_RETRY_MS] when the provider answers with a busy-style
     * status ([SWITCH_RETRY_HTTP_CODES]): it may still count the connection released just before.
     * The second answer stands, as does the first if [current] turns false during the wait. The two
     * requests never overlap.
     */
    suspend fun probeAllowingBusy(stream: ResolvedStream, current: () -> Boolean): Probe? {
        val first = probe(stream, current)
        if (first !is Probe.Refused || !first.answered || first.code !in SWITCH_RETRY_HTTP_CODES) return first
        evict()
        delay(BUSY_RETRY_MS)
        if (!current()) return first
        return probe(stream, current)
    }

    /** Drops the upstream client's idle connections, which a one-connection provider may still count. */
    suspend fun evict() = withContext(NonCancellable + Dispatchers.IO) {
        http.connectionPool.evictAll()
    }

    /** Closes an opened answer that is not kept, and returns once its connection is gone. */
    suspend fun close(opened: Probe.Opened) {
        withContext(NonCancellable + Dispatchers.IO) {
            opened.call.cancel()
            opened.response.close()
        }
        evict()
    }

    /**
     * Copies [response]'s body to [write] until it ends, fails or is cancelled, then closes it. True
     * when the provider ended the body; false when reading it failed (or [write] threw an
     * [IOException], which is how a sink asks for the copy to stop). Blocking.
     */
    fun pump(response: Response, write: (ByteArray, Int, Int) -> Unit): Boolean {
        try {
            response.use {
                val source = it.body.source()
                val buf = ByteArray(PUMP_BYTES)
                while (true) {
                    val n = source.read(buf)
                    if (n < 0) return true
                    write(buf, 0, n)
                }
            }
        } catch (_: IOException) {
            // Ended by the network, a release or the sink; the readers just reach the end.
        }
        return false
    }

    /**
     * Requests [stream] and waits for the provider's answer and enough of the body to tell its kind.
     * Cancelling the caller cancels the request. Null when OkHttp can't request it at all (for
     * example an RTSP or UDP address): nothing here can share that. [current] false at the moment the
     * request would be sent cancels it at once.
     */
    private suspend fun probe(stream: ResolvedStream, current: () -> Boolean): Probe? {
        if (stream.url.toHttpUrlOrNull() == null) return null
        val request = try {
            request(stream)
        } catch (_: IllegalArgumentException) {
            return null
        }
        val call = http.newCall(request)
        beforePublish?.invoke()
        probing = call
        if (!current()) call.cancel()
        val got = AtomicReference<Response?>()
        try {
            return blocking(call) { probeOnIo(call, got) }
        } catch (e: CancellationException) {
            // Possibly cancelled after the probe finished: the response is live, so cancel the call and
            // close it off the caller's thread (closing an uncancelled body would read from the socket).
            withContext(NonCancellable + Dispatchers.IO) {
                call.cancel()
                got.get()?.close()
            }
            evict()
            throw e
        } finally {
            probing = null
        }
    }

    /** The blocking part of [probe]; every response it doesn't hand on is closed here, on IO. */
    private fun probeOnIo(call: Call, got: AtomicReference<Response?>): Probe {
        val response = try {
            call.execute()
        } catch (_: IOException) {
            return Probe.Refused(UNREACHABLE)
        }
        got.set(response)
        val probe = try {
            classify(response, call)
        } catch (_: IOException) {
            Probe.Refused(UNREACHABLE)
        }
        if (probe !is Probe.Opened) response.close()
        onProbed?.invoke()
        return probe
    }

    private fun request(stream: ResolvedStream): Request {
        val builder = Request.Builder().url(stream.url)
        stream.headers.forEach { (name, value) -> builder.header(name, value) }
        builder.header("User-Agent", stream.userAgent)
        return builder.build()
    }

    /**
     * The body decides: `#EXTM3U` is HLS and sync bytes a packet apart are TS. The content type only
     * breaks a tie: an error page (HTML, JSON, any text, or nothing at all) is a provider failure
     * the player should retry, a playlist type is HLS, and anything else can't be shared.
     */
    private fun classify(response: Response, call: Call): Probe {
        if (!response.isSuccessful) return Probe.Refused(response.code, answered = true)
        val type = response.header("Content-Type").orEmpty().lowercase()
        val source = response.body.source()
        source.request(SNIFF_BYTES)
        val size = minOf(source.buffer.size, SNIFF_BYTES)
        val head = source.buffer.snapshot(size.toInt()).toByteArray()
        return when {
            looksLikePlaylist(head) -> playlist(response)
            looksLikeTs(head) -> Probe.Opened(response, call, Kind.TS)
            looksLikeErrorPage(head, type) -> Probe.Refused(BAD_GATEWAY)
            "mpegurl" in type -> playlist(response)
            else -> Probe.Opened(response, call, Kind.UNSUPPORTED)
        }
    }

    private fun playlist(response: Response): Probe {
        val source = response.body.source()
        if (source.request(MAX_PLAYLIST_BYTES + 1)) return Probe.Refused(BAD_GATEWAY)
        return Probe.Playlist(HlsRelay.Prefetched(source.readByteArray(), response.request.url.toString()))
    }

    /** Runs [block] on IO; cancelling the caller cancels [call], which unblocks the reads in [block]. */
    private suspend fun <T> blocking(call: Call, block: () -> T): T = coroutineScope {
        val finished = AtomicBoolean(false)
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                if (!finished.get()) call.cancel()
            }
        }
        try {
            withContext(Dispatchers.IO) { block() }
        } finally {
            finished.set(true)
            watcher.cancel()
        }
    }

    companion object {
        /** The provider could not be reached; a busy-style code the player already retries. */
        const val UNREACHABLE = 503
        private const val BAD_GATEWAY = 502
        private const val MAX_PLAYLIST_BYTES = 2L * 1024 * 1024
        internal const val PUMP_BYTES = 64 * 1024
        private const val BUSY_RETRY_MS = 500L
        private const val PACKET = 188
        private const val SNIFF_BYTES = PACKET * 4L
        private val BOM = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())

        internal fun looksLikePlaylist(head: ByteArray): Boolean {
            var i = if (head.size >= 3 && head.copyOfRange(0, 3).contentEquals(BOM)) 3 else 0
            while (i < head.size && head[i].toInt().toChar().isWhitespace()) i++
            val tag = "#EXTM3U".toByteArray()
            return head.size - i >= tag.size && head.copyOfRange(i, i + tag.size).contentEquals(tag)
        }

        /** Nothing at all, a text type, or a body that opens like HTML or JSON. */
        internal fun looksLikeErrorPage(head: ByteArray, contentType: String): Boolean {
            if (head.isEmpty()) return true
            if (contentType.startsWith("text/") || "json" in contentType || "html" in contentType) return true
            val text = String(head, Charsets.ISO_8859_1).trimStart().lowercase()
            return text.startsWith("<!doctype html") || text.startsWith("<html") || // not UI text
                text.startsWith("{") || text.startsWith("[")
        }

        /** A sync byte at some offset within the first packet, repeated one and two packets later. */
        internal fun looksLikeTs(head: ByteArray): Boolean {
            if (head.size < 3 * PACKET) return head.isNotEmpty() && head[0] == TsRelay.SYNC
            return (0 until minOf(PACKET, head.size - 2 * PACKET)).any { k ->
                head[k] == TsRelay.SYNC && head[k + PACKET] == TsRelay.SYNC && head[k + 2 * PACKET] == TsRelay.SYNC
            }
        }
    }
}
