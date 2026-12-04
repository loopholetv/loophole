package io.github.loopholetv.pause

import io.github.loopholetv.cast.relay.HlsRelay
import io.github.loopholetv.player.ResolvedStream
import io.github.loopholetv.record.HlsAttach
import io.github.loopholetv.record.HlsSegments
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/** Why an [HlsFeed] stopped. */
internal enum class HlsFeedEnd {
    /** The playlist could not be had, or stopped moving, for longer than the tries allow. */
    LOST,

    /** The provider marked the stream finished. */
    ENDED,

    /** The stream turned out to need what this cannot read (an unsupported encryption). */
    UNSUPPORTED,

    /** The sink would take no more. */
    STOPPED,
}

/**
 * Follows a live HLS media playlist and hands each segment's MPEG-TS bytes to [sink], oldest first, once.
 * AES-128 segments are decrypted on the way; a master playlist is resolved to its best variant exactly as
 * recording does ([HlsSegments]). Streams with an init map (fragmented MP4) are not followed.
 *
 * The provider is asked for one thing at a time: a playlist, a key or a segment, each finished before the
 * next begins, so a provider that allows one connection per account never sees two. A segment that cannot
 * be had is skipped and [onDiscontinuity] is called before the next bytes, so the reader of [sink] does not
 * glue the pieces together. A playlist that fails is asked again [MAX_RETRIES] times, [retryDelayMs] times the
 * try number apart; when those run out, or no new segment arrives for [stallMs], [run] returns [HlsFeedEnd.LOST].
 *
 * Nothing here logs a URL, a key or a segment's contents.
 */
internal class HlsFeed(
    client: OkHttpClient,
    private val upstream: ResolvedStream,
    private val sink: suspend (ByteArray, Int, Int) -> Boolean,
    private val scope: CoroutineScope,
    private val onDiscontinuity: () -> Unit = {},
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val retryDelayMs: Long = RETRY_DELAY_MS,
    private val stallMs: Long = STALL_MS,
    /** A fixed wait between playlist reads; null waits half the playlist's target duration. */
    private val pollMs: Long? = null,
) {
    @Volatile private var stopped = false
    private val segments = HlsSegments(
        client, ::requestFor, { delay(it) },
        write = { b, off, n ->
            if (!sink(b, off, n)) {
                stopped = true
                throw IOException("sink closed") // not UI text
            }
        },
        firstSegments = FIRST_SEGMENTS,
    )
    private var mediaUrl: HttpUrl? = null
    private var pending: HlsSegments.Media? = null
    private var lastProgress = clockMs()

    /**
     * Reads the entry playlist ([prefetched] when the caller already has it, otherwise fetched) and, for a
     * master playlist, the best variant's. [HlsAttach.Unsupported] when the stream can't be followed here.
     */
    suspend fun attach(prefetched: HlsRelay.Prefetched? = null): HlsAttach {
        val (url, body) = if (prefetched != null) {
            prefetched.finalUrl to prefetched.bytes.toString(Charsets.UTF_8)
        } else {
            val entry = upstream.url.toHttpUrlOrNull() ?: return HlsAttach.Unsupported
            entry.toString() to (segments.fetchText(entry) ?: return HlsAttach.Lost)
        }
        val resolved = when (val r = segments.resolveMaster(url, body)) {
            HlsSegments.Resolved.Lost -> return HlsAttach.Lost
            HlsSegments.Resolved.Unsupported -> return HlsAttach.Unsupported
            is HlsSegments.Resolved.Media -> r
        }
        // Nothing to follow, or segments this cannot keep as TS.
        if (resolved.media.segs.isEmpty() || resolved.media.segs.any { it.map != null || it.unsupportedKey }) return HlsAttach.Unsupported
        mediaUrl = resolved.url
        pending = resolved.media
        lastProgress = clockMs()
        return HlsAttach.Ready("ts")
    }

    /** Follows the playlist until it ends, is lost, or the caller is cancelled. [attach] must have succeeded. */
    suspend fun run(): HlsFeedEnd {
        var failures = 0
        var resync = false
        while (scope.isActive) {
            currentCoroutineContext().ensureActive()
            val url = mediaUrl ?: return HlsFeedEnd.LOST
            val media = pending ?: segments.fetchText(url)?.let { segments.parse(it, url) }
            pending = null
            if (media == null) {
                if (++failures > MAX_RETRIES) return HlsFeedEnd.LOST
                delay(retryDelayMs * failures)
                continue
            }
            failures = 0
            for (seg in segments.select(media)) {
                currentCoroutineContext().ensureActive()
                if (seg.unsupportedKey || seg.map != null) return HlsFeedEnd.UNSUPPORTED
                if (seg.discontinuity || resync) onDiscontinuity()
                resync = false
                if (segments.writeSegment(seg)) {
                    lastProgress = clockMs()
                } else {
                    if (stopped) return HlsFeedEnd.STOPPED
                    // Part of it may be in already: the next bytes start a fresh packet.
                    resync = true
                }
                segments.done(media, seg)
            }
            if (media.end) return HlsFeedEnd.ENDED
            if (clockMs() - lastProgress >= stallMs) return HlsFeedEnd.LOST
            delay(pollMs ?: maxOf(MIN_POLL_MS, (media.target ?: DEFAULT_TARGET_S) * 500L))
        }
        return HlsFeedEnd.STOPPED
    }

    private fun requestFor(url: HttpUrl): Request = Request.Builder().url(url).apply {
        upstream.headers.forEach { (name, value) -> header(name, value) }
        header("User-Agent", upstream.userAgent)
    }.build()

    companion object {
        const val MAX_RETRIES = 3
        private const val RETRY_DELAY_MS = 500L
        private const val STALL_MS = 60_000L
        private const val MIN_POLL_MS = 500L
        private const val DEFAULT_TARGET_S = 4
        private const val FIRST_SEGMENTS = 3
    }
}
