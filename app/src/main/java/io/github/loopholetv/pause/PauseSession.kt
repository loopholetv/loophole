package io.github.loopholetv.pause

import io.github.loopholetv.cast.relay.TsReader
import io.github.loopholetv.cast.relay.TsRelay
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Why a session does less than asked. */
enum class Degraded {
    /** The disk holds less than the chosen window, so the oldest part goes sooner. */
    WINDOW_SHRUNK,

    /** The buffer stopped (disk full, drive gone): the channel still plays live, from memory, through [PauseSession.liveUrl]. */
    OFF_FOR_NOW,
}

/** Why a session is over; its address answers nothing any more. */
enum class EndReason {
    /** The provider could not be reached again: play the channel the usual way. */
    PROVIDER_LOST,

    /** Closed on purpose (channel change, leaving the player, a release). */
    STOPPED,
}

/**
 * What a player needs to draw the bar. All times are milliseconds.
 *
 * [behindLiveMs] is how far behind live the loopback server last served from. [limitReachedAt] is the
 * absolute byte the oldest saved point now starts at, set once the buffer had to give up data a
 * reader was still behind; [PauseSession.urlAtByte] opens it. It stays set until [PauseSession.clearLimitReached].
 */
data class PauseState(
    val bufferedMs: Long = 0L,
    val behindLiveMs: Long = 0L,
    val limitReachedAt: Long? = null,
    val degraded: Degraded? = null,
    /** Set once the session is over; [degraded] then no longer matters. */
    val ended: EndReason? = null,
)

/**
 * One live channel being kept on disk, and the loopback address its player reads from.
 *
 * Every URL here starts a read at one byte of the buffer (`?from=N`, absolute); the player cannot seek
 * a transport stream, so each seek is a new URL (a new media item). A reconnect of such a read with
 * `Range: bytes=M-` continues at N + M, so the player never needs to know the buffer's own numbering.
 *
 * Nothing here logs or prints the address, which carries the session's secret; [toString] leaves it out.
 */
class PauseSession internal constructor(
    internal val id: String,
    private val buffer: DiskTsBuffer,
    private val baseUrl: () -> String,
    scope: CoroutineScope,
    private val shrunk: () -> Boolean,
    private val release: suspend (PauseSession) -> Unit,
    private val unregister: (PauseSession) -> Unit,
    tickMs: Long = TICK_MS,
) {
    private val _state = MutableStateFlow(PauseState())
    val state: StateFlow<PauseState> = _state.asStateFlow()

    private val served = CopyOnWriteArrayList<BufferReader>()
    @Volatile private var lastServed: BufferReader? = null
    @Volatile private var limit: Long? = null
    private val shut = AtomicBoolean(false)

    /** Live from memory, once the disk stopped taking data. Set by the hub. */
    @Volatile internal var memory: TsRelay? = null

    /** The upstream is gone for good. Set by the hub. */
    @Volatile internal var lost = false

    private val ticker: Job = scope.launch {
        while (isActive) {
            delay(tickMs)
            refresh()
        }
    }

    /** The address that plays from the point [msBehindLive] before now (the oldest kept point when that is older). */
    fun seekToMsBehindLive(msBehindLive: Long): String {
        if (msBehindLive <= 0L) return liveUrl()
        return urlAtByte(buffer.timeToByte(msBehindLive) ?: buffer.endByte())
    }

    /** The address that plays from the live edge as it is now. */
    fun liveUrl(): String = urlAtByte(buffer.endByte())

    /** The address that plays from absolute [byte]. */
    fun urlAtByte(byte: Long): String = "${baseUrl()}?$FROM=${byte.coerceAtLeast(0L)}"

    /** Forgets [PauseState.limitReachedAt] once the player has acted on it. */
    @Synchronized
    fun clearLimitReached() {
        limit = null
        refresh()
    }

    /** Ends the buffer and the provider read for good; the files are deleted before this returns. */
    suspend fun close() = release(this)

    /**
     * A reader starting at absolute byte [from], or at the oldest byte kept for null. A start the
     * buffer no longer holds begins at the oldest kept byte and sets [PauseState.limitReachedAt].
     */
    internal fun openReader(from: Long?): BufferReader {
        memory?.let { return MemoryReader(it.reader()) }
        val start = buffer.startByte()
        if (from != null && from < start) synchronized(this) { limit = start }
        return buffer.openRead(from ?: start).also {
            served += it
            lastServed = it
        }
    }

    /** Every reader opened by [openReader] is given back here. */
    internal fun readerDone(reader: BufferReader) {
        served -= reader
        reader.close()
    }

    /**
     * Updates [state] and enforces the size cap: a reader sitting in a chunk the buffer must give up is
     * closed (its read ends; the player moves on from [PauseState.limitReachedAt]). Run every second.
     */
    @Synchronized
    internal fun refresh() {
        if (shut.get()) return
        val readers = served.toList()
        if (readers.isNotEmpty()) {
            buffer.readerOverrun()?.let { moveTo ->
                limit = moveTo
                // Only a reader still behind the new start holds what has to go; a live-edge reader plays on.
                readers.filter { it.position < moveTo }.forEach { it.close() }
            }
        }
        val behind = lastServed?.takeIf { it in served }?.let { buffer.byteToTimeMs(it.position) } ?: 0L
        val degraded = when {
            memory != null || buffer.failed() -> Degraded.OFF_FOR_NOW
            shrunk() -> Degraded.WINDOW_SHRUNK
            else -> null
        }
        _state.value = PauseState(buffer.bufferedMs(), behind, limit, degraded)
    }

    /**
     * Ends everything that belongs to this session: the ticker, the readers and the files. Idempotent,
     * and finished even when the caller is cancelled.
     */
    internal suspend fun shutdown() = withContext(NonCancellable) {
        if (!shut.compareAndSet(false, true)) return@withContext
        unregister(this@PauseSession)
        ticker.cancel()
        served.forEach { it.close() }
        served.clear()
        memory?.close()
        buffer.close()
        _state.value = _state.value.copy(ended = if (lost) EndReason.PROVIDER_LOST else EndReason.STOPPED)
    }

    override fun toString() = "PauseSession(id=***)"

    /** A live-edge reader of the in-memory relay, in the shape the server reads. */
    private class MemoryReader(private val inner: TsReader) : BufferReader {
        override val position: Long get() = inner.position

        override fun read(buf: ByteArray, off: Int, len: Int): Int = inner.read(buf, off, len, MEMORY_WAIT_MS)

        override fun close() = inner.close()
    }

    companion object {
        internal const val FROM = "from"
        private const val TICK_MS = 1_000L
        private const val MEMORY_WAIT_MS = 2_000L
    }
}
