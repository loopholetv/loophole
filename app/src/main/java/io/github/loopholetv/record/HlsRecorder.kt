package io.github.loopholetv.record

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

internal sealed interface HlsAttach {
    /** The playlist is usable; [extension] is the file extension its segments call for. */
    data class Ready(val extension: String) : HlsAttach
    data object Lost : HlsAttach
    data object Unsupported : HlsAttach
}

internal sealed interface HlsEnd {
    data object Deadline : HlsEnd
    data object EndList : HlsEnd

    /** The playlist could not be fetched (or stopped moving) for too long: the caller should re-open the stream. */
    data object Lost : HlsEnd
    data object Unsupported : HlsEnd
}

/**
 * Follows a live HLS playlist and appends each segment once. Keeps its place across [attach] calls, so a
 * re-opened stream carries on without repeating segments. Segments are fetched with the same request
 * settings as the playlist ([newRequest]).
 */
internal class HlsRecorder(
    private val http: OkHttpClient,
    private val newRequest: (HttpUrl) -> Request,
    private val writer: RecordWriter,
    private val until: () -> Long,
    private val clock: () -> Long,
    private val retryDelay: suspend (Long) -> Unit,
) {
    private val segments = HlsSegments(http, newRequest, retryDelay, write = { b, off, n -> writer.write(b, off, n) })

    private var skipped = 0

    val gaps: Int get() = skipped + segments.gaps

    private var mediaUrl: HttpUrl? = null
    private var pending: HlsSegments.Media? = null
    private var lastProgress = clock()

    /** Takes the playlist [body] fetched from [url]; a master playlist is resolved to its best media playlist. */
    suspend fun attach(url: String, body: String): HlsAttach {
        val resolved = when (val r = segments.resolveMaster(url, body)) {
            HlsSegments.Resolved.Lost -> return HlsAttach.Lost
            HlsSegments.Resolved.Unsupported -> return HlsAttach.Unsupported
            is HlsSegments.Resolved.Media -> r
        }
        mediaUrl = resolved.url
        pending = resolved.media
        lastProgress = clock()
        return HlsAttach.Ready(if (resolved.media.segs.any { it.map != null }) "mp4" else "ts")
    }

    suspend fun run(): HlsEnd {
        var failures = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            if (clock() >= until()) return HlsEnd.Deadline
            val media = pending ?: mediaUrl?.let { u -> segments.fetchText(u)?.let { segments.parse(it, u) } }
            pending = null
            if (media == null) {
                if (++failures >= MAX_PLAYLIST_FAILURES) return HlsEnd.Lost
                retryDelay(BACKOFF_MS * failures)
                continue
            }
            failures = 0
            processSegments(media)?.let { return it }
            if (media.end) return HlsEnd.EndList
            if (clock() - lastProgress >= STALL_MS) return HlsEnd.Lost
            retryDelay(maxOf(MIN_POLL_MS, (media.target ?: DEFAULT_TARGET_S) * 500L))
        }
    }

    private suspend fun processSegments(media: HlsSegments.Media): HlsEnd? {
        for (seg in segments.select(media)) {
            currentCoroutineContext().ensureActive()
            if (clock() >= until()) return HlsEnd.Deadline
            if (seg.unsupportedKey) return HlsEnd.Unsupported
            if (segments.writeSegment(seg)) lastProgress = clock() else skipped++
            segments.done(media, seg)
        }
        return null
    }

    private companion object {
        const val MAX_PLAYLIST_FAILURES = 3
        const val BACKOFF_MS = 500L
        const val MIN_POLL_MS = 500L
        const val DEFAULT_TARGET_S = 4
        const val STALL_MS = 60_000L
    }
}
