package io.github.loopholetv.pause

import io.github.loopholetv.cast.Kind
import io.github.loopholetv.cast.Probe
import io.github.loopholetv.cast.UpstreamFeed
import io.github.loopholetv.cast.relay.TsRelay
import io.github.loopholetv.data.settings.PauseWhere
import io.github.loopholetv.player.ResolvedStream
import io.github.loopholetv.record.HlsAttach
import io.github.loopholetv.record.storage.RecordingStorage
import io.github.loopholetv.record.storage.StorageKind
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient

/** Where a buffer goes, and the space rules ([where]) that go with that place. One decision, never two. */
class PauseTarget(val storage: RecordingStorage?, val where: PauseWhere)

/**
 * The drive is used only when it was asked for and it is also where recordings go; otherwise the buffer
 * is kept on the TV, under the TV's reserve of free space. [usb] and [tv] are asked only when chosen.
 */
fun choosePauseTarget(
    asked: PauseWhere,
    recordings: StorageKind,
    usb: () -> RecordingStorage?,
    tv: () -> RecordingStorage?,
): PauseTarget =
    if (asked == PauseWhere.USB && recordings == StorageKind.USB) PauseTarget(usb(), PauseWhere.USB) else PauseTarget(tv(), PauseWhere.TV)

/** What the player needs of the live hub: one provider read at a time, and a release that returns once it is gone. */
interface PauseHub {
    suspend fun open(stream: ResolvedStream): HubOpen

    suspend fun release()
}

sealed interface HubOpen {
    /** Play [url] (loopback); [session] follows and seeks the buffer. */
    data class Playing(val url: String, val session: PauseSession) : HubOpen {
        override fun toString() = "Playing(url=***, session=$session)"
    }

    /** Nothing was kept; the caller plays the channel itself, as without Pause live TV. */
    data class NotBuffered(val reason: NotBufferedReason) : HubOpen

    /** The provider refused (or could not be reached): [code] is what the player's own retry logic expects. */
    data class Busy(val code: Int) : HubOpen
}

enum class NotBufferedReason { NOT_TS, NOT_ENOUGH_SPACE, STORAGE_UNAVAILABLE }

/**
 * The one provider read behind a buffered channel. [open] requests the stream once, keeps what it
 * delivers in a [DiskTsBuffer] and gives the player a loopback address to read it back from; the player
 * never talks to the provider. [release] ends that read and deletes the buffer, and returns only when
 * the provider connection is gone, so a following [open] never overlaps it.
 *
 * Only MPEG-TS is kept, as a plain stream or as the segments of an HLS stream (see [HlsFeed]). A provider
 * that drops the connection mid-stream is asked again (as the cast relay asks for a busy one) while the
 * buffer keeps its history. When the disk stops taking data the
 * channel plays on from memory, and [PauseState.degraded] says so.
 *
 * Nothing here logs a URL, address, path or channel name.
 */
class LiveHub(
    private val client: OkHttpClient,
    private val scope: CoroutineScope,
    private val server: BufferServer,
    private val target: suspend () -> PauseTarget,
    private val minutes: () -> Int,
    private val clockMs: () -> Long,
    /** Runs once, before the first [open] reads anything: the start-up sweep of leftovers. */
    private val beforeFirstOpen: suspend () -> Unit = {},
    private val random: SecureRandom = SecureRandom(),
    private val chunkBytes: Int = DEFAULT_CHUNK_BYTES,
    private val readWaitMs: Long = DEFAULT_READ_WAIT_MS,
    private val reconnectDelayMs: Long = RECONNECT_DELAY_MS,
    private val memoryBytes: Int = MEMORY_BYTES,
    /** A connection that lasted this long counts as having worked, so the next loss starts the tries afresh. */
    private val stableMs: Long = STABLE_MS,
) : PauseHub {
    private class Active(val session: PauseSession, val buffer: DiskTsBuffer, val relay: TsRelay, val stream: ResolvedStream) {
        @Volatile var released = false
        @Volatile var call: Call? = null
        @Volatile var memory: TsRelay? = null
        val received = AtomicLong()
        lateinit var job: Job
    }

    private val feed = UpstreamFeed(client)
    private val connectionPool = client.connectionPool
    private val switching = Mutex()
    private val releases = AtomicInteger()
    private var active: Active? = null
    private var ready = false
    private val attaching = AtomicReference<Deferred<HlsAttach>?>(null)
    @Volatile private var current: PauseSession? = null

    /**
     * Opens [stream] through the hub, ending the channel it held before. Exactly one provider request is
     * made, and none when the space is too small or there is no storage. Two opens at once run one after the other.
     */
    override suspend fun open(stream: ResolvedStream): HubOpen {
        val ticket = releases.get()
        return switching.withLock {
            if (!ready) {
                beforeFirstOpen()
                ready = true
            }
            releaseLocked()
            val chosen = minutes()
            val place = target()
            val store = place.storage ?: return@withLock HubOpen.NotBuffered(NotBufferedReason.STORAGE_UNAVAILABLE)
            val free = store.freeBytes() ?: return@withLock HubOpen.NotBuffered(NotBufferedReason.STORAGE_UNAVAILABLE)
            if (!PauseSpace.fits(chosen, DEFAULT_BYTES_PER_SECOND, free, place.where)) {
                return@withLock HubOpen.NotBuffered(NotBufferedReason.NOT_ENOUGH_SPACE)
            }
            val current = { releases.get() == ticket }
            val probe = feed.probeAllowingBusy(stream, current)
            if (!current()) {
                (probe as? Probe.Opened)?.let { feed.close(it) } ?: feed.evict()
                return@withLock HubOpen.Busy(UpstreamFeed.UNREACHABLE)
            }
            when (probe) {
                null -> HubOpen.NotBuffered(NotBufferedReason.NOT_TS)
                is Probe.Refused -> {
                    feed.evict()
                    HubOpen.Busy(probe.code)
                }
                is Probe.Playlist -> {
                    // The entry playlist was read whole and its connection is closed.
                    feed.evict()
                    openHls(probe, stream, store, chosen, place.where, free, current)
                }
                is Probe.Opened -> if (probe.kind == Kind.TS) {
                    start(probe, null, stream, store, chosen, place.where, free)
                } else {
                    feed.close(probe)
                    HubOpen.NotBuffered(NotBufferedReason.NOT_TS)
                }
            }
        }
    }

    /**
     * Ends the provider read and deletes the buffer, returning once both are done (even if the caller is
     * cancelled). An [open] still waiting for the provider is cancelled and gives up.
     */
    override suspend fun release() {
        releases.incrementAndGet()
        cancelPending()
        switching.withLock { releaseLocked() }
    }

    private suspend fun releaseSession(session: PauseSession) {
        // A session that is no longer the current one must not disturb whatever is opening now.
        if (current !== session) return session.shutdown()
        releases.incrementAndGet()
        cancelPending()
        switching.withLock { if (active?.session === session) releaseLocked() else session.shutdown() }
    }

    private fun cancelPending() {
        feed.cancelProbe()
        attaching.get()?.cancel()
    }

    /**
     * An HLS channel: its playlists and segments are read one request at a time by an [HlsFeed], whose
     * MPEG-TS goes through the same packet relay as a plain TS body. Anything that can't be kept as TS
     * (a fragmented-MP4 stream, an unsupported encryption) is not buffered.
     */
    private suspend fun openHls(
        playlist: Probe.Playlist,
        stream: ResolvedStream,
        store: RecordingStorage,
        minutes: Int,
        where: PauseWhere,
        free: Long,
        current: () -> Boolean,
    ): HubOpen {
        lateinit var run: Active
        val hls = HlsFeed(
            client, stream,
            sink = { b, off, n ->
                run.received.addAndGet(n.toLong())
                run.relay.write(b, off, n)
                !run.released
            },
            scope = scope,
            onDiscontinuity = { run.relay.resync() },
            clockMs = clockMs,
            retryDelayMs = reconnectDelayMs,
        )
        // The variant playlist of a master playlist is read here, so release can cancel it.
        val attach = scope.async(Dispatchers.IO) { hls.attach(playlist.prefetched) }
        attaching.set(attach)
        val attached = try {
            attach.await()
        } catch (e: CancellationException) {
            attach.cancel()
            withContext(NonCancellable) { attach.join() }
            feed.evict()
            if (!currentCoroutineContext().isActive) throw e
            return HubOpen.Busy(UpstreamFeed.UNREACHABLE)
        } finally {
            attaching.compareAndSet(attach, null)
        }
        if (!current()) {
            feed.evict()
            return HubOpen.Busy(UpstreamFeed.UNREACHABLE)
        }
        return when (attached) {
            HlsAttach.Unsupported -> HubOpen.NotBuffered(NotBufferedReason.NOT_TS)
            HlsAttach.Lost -> HubOpen.Busy(UpstreamFeed.UNREACHABLE)
            is HlsAttach.Ready -> start(null, hls, stream, store, minutes, where, free) { run = it }
        }
    }

    @OptIn(DelicateCoroutinesApi::class)
    private suspend fun start(
        opened: Probe.Opened?,
        hls: HlsFeed?,
        stream: ResolvedStream,
        store: RecordingStorage,
        minutes: Int,
        where: PauseWhere,
        free: Long,
        /** Gives the feed (made before the session existed) the session's state to write to. */
        bind: (Active) -> Unit = {},
    ): HubOpen {
        var session: PauseSession? = null
        try {
            check(scope.isActive)
            val allowed = PauseSpace.allowedBytes(free, where)
            val buffer = DiskTsBuffer(
                store, PAUSE_FOLDER, windowMs = minutes * 60_000L, maxBytes = { allowed }, clockMs = clockMs,
                chunkBytes = chunkBytes, readWaitMs = readWaitMs,
            )
            lateinit var run: Active
            val relay = TsRelay(capacityBytes = 0, clock = clockMs, sink = { b, off, n -> deliver(run, b, off, n) })
            val shrunk = {
                val rate = buffer.measuredBytesPerSecond()
                rate > 0.0 && PauseSpace.windowMinutes(minutes, rate, free, where) < minutes
            }
            lateinit var made: PauseSession
            made = PauseSession(id = hex(ID_BYTES), buffer, { server.urlFor(made) }, scope, shrunk, ::releaseSession, server::unregister)
            session = made
            run = Active(made, buffer, relay, stream)
            bind(run)
            server.start()
            server.register(made)
            active = run
            current = made
            run.call = opened?.call
            // ATOMIC: a release before the pump got a thread must still run its cleanup, which closes the response.
            run.job = scope.launch(Dispatchers.IO, start = CoroutineStart.ATOMIC) { if (hls != null) runHls(run, hls) else runUpstream(run, checkNotNull(opened)) }
            return HubOpen.Playing(made.liveUrl(), made)
        } catch (e: Exception) {
            // Nothing took over the provider's response: it must not stay connected.
            active = null
            current = null
            if (opened != null) feed.close(opened) else feed.evict()
            withContext(NonCancellable) { session?.shutdown() }
            if (e is CancellationException) throw e
            return HubOpen.NotBuffered(NotBufferedReason.STORAGE_UNAVAILABLE)
        }
    }

    /** Whole packets from the provider: onto the disk, or into memory once the disk stopped. Blocking, on the pump's thread. */
    private fun deliver(a: Active, b: ByteArray, off: Int, n: Int) {
        a.memory?.let {
            it.write(b, off, n)
            return
        }
        // The buffer's writer is a suspend function; the pump runs on its own IO thread, so it waits here.
        val stored = runBlocking { a.buffer.append(b, off, n) }
        if (!stored) {
            val fallback = TsRelay(memoryBytes, clockMs)
            a.memory = fallback
            a.session.memory = fallback
            fallback.write(b, off, n)
        }
    }

    /**
     * Pumps the provider's body into the buffer. When it ends or fails the provider is asked again, at most
     * [MAX_RECONNECTS] times, 0.5 s, 1 s and 1.5 s apart. A body counts as having worked only if it delivered
     * data for [stableMs]; a body that ends cleanly sooner (a short finite file) counts as a failure, so it is
     * never asked for over and over. When the tries run out the session ends.
     */
    private suspend fun runUpstream(a: Active, first: Probe.Opened) {
        var opened: Probe.Opened? = first
        var failures = 0
        try {
            while (!a.released && currentCoroutineContext().isActive) {
                val now = opened ?: break
                val before = a.received.get()
                val startedAt = clockMs()
                a.call = now.call
                withContext(Dispatchers.IO) {
                    feed.pump(now.response) { b, off, n ->
                        a.received.addAndGet(n.toLong())
                        a.relay.write(b, off, n)
                    }
                }
                opened = null
                now.call.cancel()
                feed.evict()
                if (a.released) break
                failures = if (a.received.get() > before && clockMs() - startedAt >= stableMs) 0 else failures + 1
                while (opened == null && !a.released && failures <= MAX_RECONNECTS) {
                    delay(reconnectDelayMs * failures)
                    a.relay.resync()
                    opened = reconnect(a)
                    if (opened == null) failures++
                }
            }
        } finally {
            // A body a reconnect opened just as the channel was released.
            opened?.let { feed.close(it) }
            a.relay.close()
            if (!a.released) {
                // The provider is gone: the channel cannot go on from here, so the buffer ends and the player is told by the end of its read.
                a.session.lost = true
                withContext(NonCancellable) { a.session.shutdown() }
            }
        }
    }

    /**
     * Follows the HLS playlist into the buffer. The feed asks again for a playlist that fails (3 times, 0.5 s,
     * 1 s and 1.5 s apart) and ends when those run out or the playlist stops moving. A stream that
     * the provider marked finished ends the session as stopped; any other end means the provider is lost.
     * Either way the player is told by the end of its read.
     */
    private suspend fun runHls(a: Active, hls: HlsFeed) {
        var end: HlsFeedEnd? = null
        try {
            end = hls.run()
        } finally {
            a.relay.close()
            if (!a.released) {
                a.session.lost = end != HlsFeedEnd.ENDED
                withContext(NonCancellable) { a.session.shutdown() }
            }
        }
    }

    private suspend fun reconnect(a: Active): Probe.Opened? {
        val probe = feed.probeAllowingBusy(a.stream) { !a.released }
        if (probe is Probe.Opened && probe.kind == Kind.TS && !a.released) return probe
        when (probe) {
            is Probe.Opened -> feed.close(probe)
            else -> feed.evict()
        }
        return null
    }

    private suspend fun releaseLocked() = withContext(NonCancellable) {
        val a = active ?: return@withContext
        active = null
        current = null
        a.released = true
        a.call?.cancel()
        a.job.cancel()
        a.job.join()
        withContext(Dispatchers.IO) { connectionPool.evictAll() }
        a.session.shutdown()
    }

    private fun hex(bytes: Int): String {
        val b = ByteArray(bytes)
        random.nextBytes(b)
        return b.joinToString("") { "%02x".format(it) }
    }

    companion object {
        /** 8 Mbps, used to judge the space before the real rate is known. */
        const val DEFAULT_BYTES_PER_SECOND = 1_000_000.0
        private const val DEFAULT_CHUNK_BYTES = 16 shl 20
        private const val DEFAULT_READ_WAIT_MS = 2_000L
        private const val RECONNECT_DELAY_MS = 500L
        private const val MAX_RECONNECTS = 3
        private const val STABLE_MS = 30_000L
        private const val MEMORY_BYTES = 12 * 1024 * 1024
        private const val ID_BYTES = 16
    }
}
