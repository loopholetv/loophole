package io.github.loopholetv.pause

import io.github.loopholetv.record.storage.RecordingStorage
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Folder, inside the chosen storage, that holds the buffer's chunks. */
const val PAUSE_FOLDER = "pause-buffer"

private const val TS_PACKET = 188L
private const val SAMPLE_INTERVAL_MS = 1_000L
private const val DEFAULT_CHUNK_BYTES = 16 shl 20
private const val DEFAULT_READ_WAIT_MS = 2_000L

/** One reader of a [DiskTsBuffer]. Reads block, so it belongs on a loader thread. */
interface BufferReader : Closeable {
    /** Absolute position of the next byte [read] returns. */
    val position: Long

    /**
     * Reads at most [len] bytes. Returns -1 once the reader has caught up with the end of a buffer that
     * is closed or has stopped taking data (or lost its storage), and 0 when it waited [DiskTsBuffer]'s
     * read wait at the live edge without new data: 0 means "no data yet, ask again". Because of that, a
     * reader must never be wrapped as an `InputStream` or a Media3 `DataSource`, which forbid 0 for a
     * non-empty read; only a loop that treats 0 as a heartbeat (the loopback server) may consume it.
     */
    fun read(buf: ByteArray, off: Int, len: Int): Int

    /** Releases the chunk this reader holds. */
    override fun close()
}

/**
 * The last minutes of a live MPEG-TS stream, kept as numbered chunk files in [folder] of [storage] and
 * addressed by absolute byte (the first byte written is byte 0, whatever has been trimmed since).
 *
 * One writer calls [append]; any number of readers read behind it. The writer never waits for a
 * reader, and a chunk a reader holds is never deleted: when the buffer is due to give such a chunk up,
 * [readerOverrun] says where the reader has to move to instead. The stream is expected to start on a
 * 188-byte packet boundary; readers start on one too.
 *
 * [windowMs] is how long data is kept, [maxBytes] the most that may be kept (asked again at every
 * trim, as the free space changes). When the storage runs out of room the oldest chunks go first; when
 * nothing can be freed or the storage is gone the buffer stops taking data and [append] returns false.
 */
class DiskTsBuffer(
    private val storage: RecordingStorage,
    private val folder: String,
    private val windowMs: Long,
    private val maxBytes: () -> Long,
    private val clockMs: () -> Long,
    private val chunkBytes: Int = DEFAULT_CHUNK_BYTES,
    private val readWaitMs: Long = DEFAULT_READ_WAIT_MS,
) {
    private class Chunk(val name: String, val start: Long, val firstMs: Long) {
        var length = 0L
        var pins = 0
        val end get() = start + length
    }

    private class Sample(val ms: Long, val byte: Long)

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private val writing = Mutex()

    // Everything below is guarded by [lock]; [out] and [nextIndex] belong to the writer.
    private val chunks = ArrayDeque<Chunk>()
    private val samples = ArrayDeque<Sample>()
    private var end = 0L
    private var lastAppendMs = 0L
    private var failed = false
    private var closed = false

    private var out: OutputStream? = null
    private var nextIndex = 0

    /**
     * Appends [len] bytes. False when nothing can be written any more (see [failed]); it never waits for a
     * reader. The file writes run on the IO dispatcher whatever the caller's.
     */
    suspend fun append(bytes: ByteArray, off: Int, len: Int): Boolean = writing.withLock {
        if (ended()) return@withLock false
        var done = 0
        while (done < len) {
            val room = currentRoom().takeIf { it > 0 } ?: chunkBytes
            val n = minOf(len - done, room)
            if (!writePiece(bytes, off + done, n)) {
                markFailed()
                return@withLock false
            }
            done += n
        }
        true
    }

    /** Absolute position of the oldest byte kept. */
    fun startByte(): Long = lock.withLock { startLocked() }

    /** Absolute position after the newest byte written. */
    fun endByte(): Long = lock.withLock { end }

    /** Whether the buffer stopped taking data after a failed write (disk full with nothing to free, or the storage gone). */
    fun failed(): Boolean = lock.withLock { failed }

    /** The byte [msBehindLive] before now, on a packet boundary; the oldest byte kept when that is older than the buffer; null while it is empty. */
    fun timeToByte(msBehindLive: Long): Long? = lock.withLock {
        val target = clockMs() - msBehindLive.coerceAtLeast(0L)
        val first = samples.firstOrNull() ?: return@withLock null
        if (target < first.ms) return@withLock keepInside(startLocked())
        val byte = if (target >= lastAppendMs) end else interpolate(target)
        keepInside(alignDown(byte))
    }

    /** How long before now [byte] was written, to the second; null when it is outside the buffer. */
    fun byteToTimeMs(byte: Long): Long? = lock.withLock {
        if (byte < startLocked() || byte > end) return@withLock null
        val first = samples.firstOrNull() ?: return@withLock null
        val at = when {
            byte >= end -> lastAppendMs
            byte <= first.byte -> first.ms
            else -> interpolateTime(byte)
        }
        (clockMs() - at).coerceAtLeast(0L)
    }

    /** How much time the buffer holds, from its one-second samples. */
    fun bufferedMs(): Long = lock.withLock {
        val first = samples.firstOrNull() ?: return@withLock 0L
        (lastAppendMs - first.ms).coerceAtLeast(0L)
    }

    /** Bytes per second the stream has been running at, from the samples; 0 until there are two a second apart. */
    fun measuredBytesPerSecond(): Double = lock.withLock {
        val first = samples.firstOrNull() ?: return@withLock 0.0
        val last = samples.lastOrNull() ?: return@withLock 0.0
        val ms = last.ms - first.ms
        if (ms < SAMPLE_INTERVAL_MS) 0.0 else (last.byte - first.byte) * 1_000.0 / ms
    }

    /** A reader starting at [from], moved onto a packet boundary inside the buffer. */
    fun openRead(from: Long): BufferReader = lock.withLock {
        val start = alignUp(startLocked())
        val first = alignDown(from).coerceAtLeast(start).coerceAtMost(alignDown(end).coerceAtLeast(start))
        Reader(first).also { it.pinLocked() }
    }

    /**
     * Where a reader has to move when the buffer is due to give up chunks it holds (the pause limit is
     * reached): the first byte that stays. Null when no reader is in the way.
     */
    fun readerOverrun(): Long? = lock.withLock {
        val now = clockMs()
        var total = end - startLocked()
        var i = 0
        var blocked = false
        while (i < chunks.size - 1) {
            if (!due(i, total, now)) break
            if (chunks[i].pins > 0) blocked = true
            total -= chunks[i].length
            i++
        }
        if (blocked) alignUp(chunks[i].start) else null
    }

    /** Ends the buffer: readers are told it is over and every chunk and the folder are deleted. */
    suspend fun close() = withContext(NonCancellable) {
        val names = lock.withLock {
            closed = true
            val names = chunks.map { it.name }
            chunks.clear()
            samples.clear()
            changed.signalAll()
            names
        }
        closeOut()
        if (!removeFolder(storage, folder)) names.forEach { quietly { storage.delete(it) } }
    }

    // --- writing ---

    private fun ended() = lock.withLock { failed || closed }

    private fun markFailed() = lock.withLock {
        failed = true
        changed.signalAll()
    }

    private fun currentRoom(): Int = lock.withLock {
        val last = chunks.lastOrNull()
        if (out == null || last == null) 0 else (chunkBytes - last.length).toInt()
    }

    private suspend fun writePiece(b: ByteArray, off: Int, n: Int): Boolean {
        while (true) {
            try {
                val chunk = openChunk()
                val stream = lock.withLock { out } ?: throw IOException(NO_STREAM)
                withContext(Dispatchers.IO) {
                    stream.write(b, off, n)
                    stream.flush()
                }
                commit(chunk, n)
                return true
            } catch (e: CancellationException) {
                // A write cut short leaves the stream in an unknown state: the next append starts a new chunk.
                closeOut()
                throw e
            } catch (e: Exception) {
                if (lock.withLock { closed }) return false
            }
            // The stream is no longer trusted after a failed write: stop using it, and make room for a retry.
            abandonOpenChunk()
            if (!dropOldestUnheld()) return false
        }
    }

    /** The chunk to write into: the open one while it has room, else a new one (trimmed after the roll). */
    private suspend fun openChunk(): Chunk {
        val last = lock.withLock { chunks.lastOrNull() }
        if (lock.withLock { out } != null && last != null && last.length < chunkBytes) return last
        closeOut()
        val name = "$folder/buf-${nextIndex++}.ts"
        if (storage.size(name) != null) storage.delete(name)
        val stream = storage.openAppend(name)
        // The stream is handed over under the lock, so a close that came first closes it here and one
        // that comes after finds it in [out].
        val chunk = lock.withLock {
            if (closed) null else Chunk(name, end, clockMs()).also { chunks.addLast(it); out = stream }
        }
        if (chunk == null) {
            quietly { stream.close() }
            quietly { storage.delete(name) }
            throw IOException(BUFFER_CLOSED)
        }
        trim()
        return chunk
    }

    private suspend fun commit(chunk: Chunk, n: Int) {
        val tick = lock.withLock {
            val now = clockMs()
            val due = samples.isEmpty() || now - samples.last().ms >= SAMPLE_INTERVAL_MS
            if (due) samples.addLast(Sample(now, end))
            chunk.length += n
            end += n
            lastAppendMs = now
            changed.signalAll()
            due
        }
        if (tick) trim()
    }

    private suspend fun abandonOpenChunk() {
        closeOut()
        val empty = lock.withLock { chunks.lastOrNull()?.takeIf { it.length == 0L }?.also { chunks.removeLast() } }
        empty?.let { quietly { storage.delete(it.name) } }
    }

    /** Frees the oldest chunk no reader holds, so a failed write can be tried again. */
    private suspend fun dropOldestUnheld(): Boolean {
        val victim = lock.withLock { removeFrontLocked { it.pins == 0 } } ?: return false
        quietly { storage.delete(victim.name) }
        return true
    }

    private fun closeOut() {
        val s = lock.withLock { out.also { out = null } }
        s?.let { quietly { it.close() } }
    }

    // --- trimming ---

    /** Deletes the oldest chunks while they are older than the window or the buffer is over its size, unless held. */
    private suspend fun trim() {
        while (true) {
            val victim = lock.withLock {
                if (chunks.size > 1 && due(0, end - chunks[0].start, clockMs())) removeFrontLocked { it.pins == 0 } else null
            } ?: return
            quietly { storage.delete(victim.name) }
        }
    }

    /** Whether chunk [i] (not the newest) is due to go: all of it is older than the window, or the buffer is over [maxBytes]. */
    private fun due(i: Int, total: Long, now: Long): Boolean =
        total > maxBytes() || chunks[i + 1].firstMs <= now - windowMs

    private fun removeFrontLocked(allowed: (Chunk) -> Boolean): Chunk? {
        val front = chunks.firstOrNull()?.takeIf(allowed) ?: return null
        chunks.removeFirst()
        val start = startLocked()
        while (samples.isNotEmpty() && samples.first().byte < start) samples.removeFirst()
        return front
    }

    // --- positions ---

    private fun startLocked(): Long = chunks.firstOrNull()?.start ?: end

    private fun alignDown(byte: Long) = byte - byte % TS_PACKET

    private fun alignUp(byte: Long) = alignDown(byte + TS_PACKET - 1)

    private fun keepInside(byte: Long): Long = byte.coerceAtLeast(alignUp(startLocked())).coerceAtMost(end)

    /** The byte written at [target], between the two samples around it. */
    private fun interpolate(target: Long): Long {
        var before = samples.first()
        for (s in samples) {
            if (s.ms > target) return span(before.ms, before.byte, s.ms, s.byte, target)
            before = s
        }
        return span(before.ms, before.byte, lastAppendMs, end, target)
    }

    private fun span(t0: Long, b0: Long, t1: Long, b1: Long, t: Long): Long =
        if (t1 <= t0) b0 else b0 + (b1 - b0) * (t - t0) / (t1 - t0)

    /** The time [byte] was written, between the two samples around it. */
    private fun interpolateTime(byte: Long): Long {
        var before = samples.first()
        for (s in samples) {
            if (s.byte > byte) return spanTime(before, s.ms, s.byte, byte)
            before = s
        }
        return spanTime(before, lastAppendMs, end, byte)
    }

    private fun spanTime(from: Sample, t1: Long, b1: Long, byte: Long): Long =
        if (b1 <= from.byte) from.ms else from.ms + (t1 - from.ms) * (byte - from.byte) / (b1 - from.byte)

    // --- reading ---

    private inner class Reader(start: Long) : BufferReader {
        @Volatile private var at = start
        override val position: Long get() = at

        private var held: Chunk? = null
        private var stream: InputStream? = null
        private var streamChunk: Chunk? = null
        private var streamAt = -1L
        @Volatile private var done = false

        /** Holds the chunk at [position] (or the newest), so it cannot be deleted. Needs [lock]. */
        fun pinLocked() {
            val c = chunks.firstOrNull { at >= it.start && at < it.end }
                ?: chunks.lastOrNull()?.takeIf { at == it.end }
                ?: return
            if (held === c) return
            c.pins++
            held?.let { it.pins-- }
            held = c
        }

        override fun read(buf: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(readWaitMs)
            while (true) {
                val chunk: Chunk
                val room: Int
                lock.withLock {
                    while (true) {
                        if (done || closed) return -1
                        val c = chunks.firstOrNull { at >= it.start && at < it.end }
                        if (c != null) {
                            pinLocked()
                            chunk = c
                            room = minOf(len.toLong(), c.end - at).toInt()
                            break
                        }
                        if (at < startLocked()) {
                            at = alignUp(startLocked())
                            continue
                        }
                        if (failed) return -1
                        val left = deadline - System.nanoTime()
                        if (left <= 0) return 0
                        try {
                            changed.awaitNanos(left)
                        } catch (e: InterruptedException) {
                            Thread.currentThread().interrupt()
                            throw InterruptedIOException()
                        }
                    }
                }
                val n = readFrom(chunk, buf, off, room)
                if (n < 0) {
                    lock.withLock { done = true }
                    return -1
                }
                at += n
                streamAt = at
                return n
            }
        }

        /** Reads from [chunk] at [position]; -1 when the storage cannot give the data. */
        private fun readFrom(chunk: Chunk, buf: ByteArray, off: Int, room: Int): Int {
            try {
                repeat(2) {
                    val s = streamFor(chunk)
                    val n = s.read(buf, off, room)
                    if (n > 0) return n
                    // A stream opened while the file was still growing can report its end early: open it again once.
                    dropStream()
                }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw InterruptedIOException()
            } catch (e: InterruptedIOException) {
                throw e
            } catch (e: CancellationException) {
                throw InterruptedIOException()
            } catch (_: Exception) {
                // The storage is gone or refuses the read: the reader sees the end of the data.
            }
            dropStream()
            return -1
        }

        private fun streamFor(chunk: Chunk): InputStream {
            stream?.let { if (streamChunk === chunk && streamAt == at) return it }
            dropStream()
            val s = runBlocking { storage.openRead(chunk.name, at - chunk.start) }
            // A close from another thread meanwhile has already looked for a stream and found none.
            val keep = lock.withLock {
                if (done) false else { stream = s; streamChunk = chunk; streamAt = at; true }
            }
            if (!keep) {
                quietly { s.close() }
                throw IOException(READER_CLOSED)
            }
            return s
        }

        private fun dropStream() {
            val s = lock.withLock {
                stream.also {
                    stream = null
                    streamChunk = null
                    streamAt = -1
                }
            }
            s?.let { quietly { it.close() } }
        }

        override fun close() {
            lock.withLock {
                held?.let { it.pins-- }
                held = null
                done = true
                changed.signalAll()
            }
            dropStream()
        }
    }

    companion object {
        private const val NO_STREAM = "No open chunk" // not UI text
        private const val BUFFER_CLOSED = "Buffer closed" // not UI text
        private const val READER_CLOSED = "Reader closed" // not UI text

        /** Deletes whatever a buffer left in [folder] when the app stopped without closing it. */
        suspend fun sweep(storage: RecordingStorage, folder: String) = withContext(NonCancellable) {
            if (!removeFolder(storage, folder)) {
                quietly { storage.listNames(folder).forEach { storage.delete("$folder/$it") } }
            }
        }

        /** Removes [folder] in one go; false when that did not work, and the files are then removed one by one. */
        private suspend fun removeFolder(storage: RecordingStorage, folder: String): Boolean =
            try {
                storage.deleteFolder(folder)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
    }
}

/** Runs [block]; a failure is not reported (the next start tries again), but cancellation goes on. */
private inline fun quietly(block: () -> Unit) {
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // Best effort: the space is taken back by the sweep at the next start.
    }
}
