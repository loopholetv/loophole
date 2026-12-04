package io.github.loopholetv.pause

import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.record.storage.RecordingStorage
import io.github.loopholetv.record.storage.StorageResult
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Files in memory, with a byte quota that makes writes fail part-way and a switch that makes everything fail. */
private class FakeStorage(var quota: Long = Long.MAX_VALUE) : RecordingStorage {
    class Blob { @Volatile var data = ByteArray(0); @Volatile var length = 0 }

    val files = ConcurrentHashMap<String, Blob>()
    val folders = mutableSetOf<String>()
    @Volatile var broken = false

    /** Streams handed out and not closed yet. */
    val openWriters = java.util.concurrent.atomic.AtomicInteger()
    val openReaders = java.util.concurrent.atomic.AtomicInteger()

    /** When set, the next [openAppend] / [openRead] tells [entered] and waits for [release] before going on. */
    @Volatile var appendGate: Gate? = null
    @Volatile var readGate: Gate? = null

    class Gate {
        val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        suspend fun pass() {
            entered.complete(Unit)
            release.await()
        }
    }

    override val id = "fake"
    override val label = UiText.Raw("Fake")
    override suspend fun test() = StorageResult.Ok
    override suspend fun freeBytes(): Long? = null

    private fun used() = files.values.sumOf { it.length.toLong() }

    override suspend fun openAppend(name: String): OutputStream {
        appendGate?.let { appendGate = null; it.pass() }
        if (broken) throw IOException("gone")
        val blob = files.getOrPut(name) { Blob() }
        openWriters.incrementAndGet()
        name.substringBeforeLast('/', "").takeIf { it.isNotEmpty() }?.let { synchronized(folders) { folders += it } }
        return object : OutputStream() {
            private var closed = false
            override fun close() {
                if (!closed) { closed = true; openWriters.decrementAndGet() }
            }
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
            override fun write(b: ByteArray, off: Int, len: Int) {
                if (broken) throw IOException("gone")
                synchronized(blob) {
                    val room = (quota - used()).coerceAtLeast(0)
                    val n = minOf(len.toLong(), room).toInt()
                    if (blob.data.size < blob.length + n) blob.data = blob.data.copyOf(maxOf(blob.data.size * 2, blob.length + n))
                    System.arraycopy(b, off, blob.data, blob.length, n)
                    blob.length += n
                    if (n < len) throw IOException("no space")
                }
            }
        }
    }

    override suspend fun size(name: String): Long? = files[name]?.length?.toLong()

    override suspend fun openRead(name: String, offset: Long): InputStream {
        readGate?.let { readGate = null; it.pass() }
        if (broken) throw IOException("gone")
        val blob = files[name] ?: throw IOException("missing")
        openReaders.incrementAndGet()
        return object : InputStream() {
            var pos = offset.toInt()
            private var closed = false
            override fun close() {
                if (!closed) { closed = true; openReaders.decrementAndGet() }
            }
            override fun read(): Int = throw UnsupportedOperationException()
            override fun read(b: ByteArray, off: Int, len: Int): Int = synchronized(blob) {
                if (broken) throw IOException("gone")
                if (pos >= blob.length) return -1
                val n = minOf(len, blob.length - pos)
                System.arraycopy(blob.data, pos, b, off, n)
                pos += n
                n
            }
        }
    }

    override suspend fun delete(name: String): Boolean {
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        return files.remove(name) != null
    }

    override suspend fun listNames(folder: String): List<String> =
        files.keys.filter { it.startsWith("$folder/") }.map { it.removePrefix("$folder/") }

    override suspend fun deleteFolder(folder: String): Boolean {
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        files.keys.filter { it.startsWith("$folder/") }.forEach { files.remove(it) }
        return synchronized(folders) { folders.remove(folder) }
    }
}

class DiskTsBufferTest {
    private val storage = FakeStorage()
    private var now = 1_000_000L
    private val folder = "pause-buffer"

    private fun buffer(
        windowMs: Long = Long.MAX_VALUE / 4,
        maxBytes: Long = Long.MAX_VALUE,
        chunkBytes: Int = 1000,
        store: FakeStorage = storage,
        readWaitMs: Long = 30,
    ) = DiskTsBuffer(store, folder, windowMs, { maxBytes }, { now }, chunkBytes, readWaitMs = readWaitMs)

    /** Byte `i` of the test stream: a sync byte at the start of every 188-byte packet, a pattern elsewhere. */
    private fun at(i: Long): Byte = if (i % 188 == 0L) 0x47 else (i % 251).toByte()

    private fun data(from: Long, len: Int) = ByteArray(len) { at(from + it) }

    private fun DiskTsBuffer.write(from: Long, len: Int) = runBlocking { append(data(from, len), 0, len) }

    private fun BufferReader.take(n: Int): ByteArray {
        val out = ByteArray(n)
        var got = 0
        while (got < n) {
            val r = read(out, got, n - got)
            if (r <= 0) break
            got += r
        }
        return out.copyOf(got)
    }

    private fun chunkFile(i: Int) = "$folder/buf-$i.ts"

    @Test fun cutsInto16MbChunks() = runBlocking {
        val b = DiskTsBuffer(storage, folder, Long.MAX_VALUE / 4, { Long.MAX_VALUE }, { now })
        val mib = ByteArray(1 shl 20)
        repeat(40) { assertTrue(b.append(mib, 0, mib.size)) }
        assertEquals(setOf(chunkFile(0), chunkFile(1), chunkFile(2)), storage.files.keys)
        assertEquals(16L shl 20, storage.size(chunkFile(0)))
        assertEquals(16L shl 20, storage.size(chunkFile(1)))
        assertEquals(8L shl 20, storage.size(chunkFile(2)))
    }

    @Test fun addressesByAbsoluteByte() = runBlocking {
        val b = buffer()
        var at = 0L
        for (n in listOf(700, 1300, 500)) {
            assertTrue(b.append(data(at, n), 0, n))
            at += n
        }
        assertEquals(0L, b.startByte())
        assertEquals(2500L, b.endByte())
        val r = b.openRead(188 * 7)
        assertArrayEquals(data(188 * 7, 1000), r.take(1000))
        assertEquals(188L * 7 + 1000, r.position)
        r.close()
        val whole = b.openRead(0)
        assertArrayEquals(data(0, 2500), whole.take(2500))
        assertEquals(3, storage.files.size)
    }

    @Test fun trimsOldestWhenOlderThanTheWindow() = runBlocking {
        val b = buffer(windowMs = 10_000)
        var at = 0L
        repeat(60) {
            assertTrue(b.append(data(at, 500), 0, 500))
            at += 500
            now += 1_000
        }
        val start = b.startByte()
        assertTrue(start > 0)
        assertEquals(30_000L, b.endByte())
        assertNull(storage.size(chunkFile(0)))
        assertEquals(b.endByte() - b.startByte(), storage.files.values.sumOf { it.length.toLong() })
        assertTrue("buffered ${b.bufferedMs()}", b.bufferedMs() in 10_000..14_000)
    }

    @Test fun trimsOldestWhenOverTheSizeCap() = runBlocking {
        val b = buffer(maxBytes = 5000)
        var at = 0L
        repeat(40) {
            assertTrue(b.append(data(at, 500), 0, 500))
            at += 500
        }
        assertTrue(b.startByte() > 0)
        assertTrue(b.endByte() - b.startByte() <= 5000 + 1000)
        assertNull(storage.size(chunkFile(0)))
    }

    @Test fun neverDeletesAChunkAReaderHolds() = runBlocking {
        val b = buffer(maxBytes = 3000)
        assertTrue(b.append(data(0, 1000), 0, 1000))
        val r = b.openRead(0)
        assertArrayEquals(data(0, 100), r.take(100))
        var at = 1000L
        repeat(18) {
            assertTrue(b.append(data(at, 500), 0, 500))
            at += 500
        }
        assertEquals(1000L, storage.size(chunkFile(0)))
        assertEquals(0L, b.startByte())
        assertArrayEquals(data(100, 50), r.take(50))
        r.close()
    }

    @Test fun readerIsMovedForwardAndToldPauseLimitReached() = runBlocking {
        val b = buffer(maxBytes = 3000)
        assertTrue(b.append(data(0, 1000), 0, 1000))
        var r = b.openRead(0)
        assertNull(b.readerOverrun())
        var at = 1000L
        repeat(18) {
            assertTrue(b.append(data(at, 500), 0, 500))
            at += 500
        }
        val to = b.readerOverrun()
        assertNotNull(to)
        assertEquals(7144L, to)
        r.close()
        r = b.openRead(to!!)
        assertTrue(b.append(data(at, 500), 0, 500))
        at += 500
        assertNull(storage.size(chunkFile(0)))
        assertEquals(7000L, b.startByte())
        assertEquals(7144L, r.position)
        assertArrayEquals(data(7144, 188), r.take(188))
        r.close()
        assertTrue(b.append(data(at, 500), 0, 500))
        assertNull(b.readerOverrun())
    }

    @Test fun writerNeverWaitsForAPausedReader() = runBlocking {
        val b = DiskTsBuffer(storage, folder, Long.MAX_VALUE / 4, { Long.MAX_VALUE }, { now })
        b.append(ByteArray(10), 0, 10)
        val paused = b.openRead(0)
        val mib = ByteArray(1 shl 20)
        withTimeout(10_000) { repeat(100) { assertTrue(b.append(mib, 0, mib.size)) } }
        assertEquals(10L + (100L shl 20), b.endByte())
        paused.close()
    }

    @Test fun timeToByteMapsWithOneSecondSamples() = runBlocking {
        val t0 = now
        val b = buffer()
        var at = 0L
        repeat(20) {
            assertTrue(b.append(data(at, 940), 0, 940))
            at += 940
            now += 500
        }
        now = t0 + 10_000
        assertEquals(18_800L, b.endByte())
        assertEquals(188L * 70, b.timeToByte(3_000))
        assertEquals(188L * 75, b.timeToByte(2_500))
        assertEquals(0L, b.timeToByte(10_000))
        assertEquals(0L, b.timeToByte(10_500))
        assertEquals(b.endByte(), b.timeToByte(0))
        assertEquals(3_000L, b.byteToTimeMs(188L * 70))
        assertEquals(2_500L, b.byteToTimeMs(188L * 75))
        assertNull(b.byteToTimeMs(b.endByte() + 188))
    }

    @Test fun bitrateIsMeasuredAsItGoes() = runBlocking {
        val b = buffer(chunkBytes = 100_000)
        assertEquals(0.0, b.measuredBytesPerSecond(), 0.0)
        val piece = ByteArray(1_000_000)
        repeat(11) {
            assertTrue(b.append(piece, 0, piece.size))
            now += 1_000
        }
        assertEquals(1_000_000.0, b.measuredBytesPerSecond(), 10_000.0)
    }

    @Test fun diskFullShrinksThenStopsAndPlaysLive() = runBlocking {
        val small = FakeStorage(quota = 5_000)
        val b = buffer(store = small)
        var at = 0L
        repeat(30) {
            assertTrue("write $it", b.append(data(at, 1000), 0, 1000))
            at += 1000
            now += 1_000
        }
        assertTrue(small.files.values.sumOf { it.length.toLong() } <= 5_000)
        assertTrue(b.startByte() > 0)
        assertEquals(b.endByte() - b.startByte(), small.files.values.sumOf { it.length.toLong() })
        assertTrue(b.bufferedMs() in 1..10_000)

        small.quota = 0
        assertFalse(b.failed())
        assertFalse(b.append(data(at, 1000), 0, 1000))
        assertTrue(b.failed())
        assertFalse(b.append(data(at, 1000), 0, 1000))
        assertTrue(b.bufferedMs() >= 0)
        assertTrue(b.endByte() >= b.startByte())
        val r = b.openRead(b.startByte())
        assertTrue(r.take(100_000).size.toLong() <= b.endByte() - b.startByte())
        assertEquals(-1, r.read(ByteArray(10), 0, 10))
        r.close()
    }

    @Test fun usbRemovedEndsTheBufferNotThePlayback() = runBlocking {
        val b = buffer()
        assertTrue(b.append(data(0, 3000), 0, 3000))
        val r = b.openRead(0)
        storage.broken = true
        assertFalse(b.append(data(3000, 500), 0, 500))
        assertTrue(b.failed())
        assertEquals(-1, r.read(ByteArray(100), 0, 100))
        r.close()
        b.close()
    }

    @Test fun closeDeletesEverything() = runBlocking {
        val b = buffer()
        assertTrue(b.append(data(0, 2500), 0, 2500))
        val r = b.openRead(0)
        b.close()
        assertTrue(storage.files.isEmpty())
        assertTrue(storage.folders.isEmpty())
        assertEquals(-1, r.read(ByteArray(10), 0, 10))
        assertFalse(b.append(data(0, 10), 0, 10))
        r.close()
    }

    @Test fun leftoversAreSweptAtStart() = runBlocking {
        storage.openAppend("$folder/buf-0.ts").use { it.write(ByteArray(300)) }
        storage.openAppend("$folder/buf-7.ts").use { it.write(ByteArray(300)) }
        storage.openAppend("elsewhere.ts").use { it.write(ByteArray(5)) }
        storage.folders += folder
        DiskTsBuffer.sweep(storage, folder)
        assertEquals(setOf("elsewhere.ts"), storage.files.keys)
        assertFalse(folder in storage.folders)
    }

    @Test fun leftoverFileWithTheSameNameIsNotAppendedTo() = runBlocking {
        storage.openAppend(chunkFile(0)).use { it.write(ByteArray(300) { 9 }) }
        val b = buffer()
        assertTrue(b.append(data(0, 400), 0, 400))
        assertEquals(400L, storage.size(chunkFile(0)))
        assertArrayEquals(data(0, 400), b.openRead(0).take(400))
    }

    @Test fun chunkFileNamesCarryNoChannelOrPath() = runBlocking {
        val b = buffer()
        assertTrue(b.append(data(0, 3500), 0, 3500))
        assertEquals(4, storage.files.size)
        storage.files.keys.forEach { assertTrue(it, Regex("pause-buffer/buf-\\d+\\.ts").matches(it)) }
    }

    @Test fun readsStartingMidStreamKeepWholePackets() = runBlocking {
        val b = buffer(maxBytes = 3000)
        assertTrue(b.append(data(0, 3000), 0, 3000))
        val mid = b.openRead(1000)
        assertEquals(940L, mid.position)
        assertEquals(0x47.toByte(), mid.take(1)[0])
        mid.close()
        var at = 3000L
        repeat(10) {
            assertTrue(b.append(data(at, 500), 0, 500))
            at += 500
        }
        val start = b.startByte()
        assertTrue(start > 0)
        val first = b.openRead(start)
        assertEquals(0L, first.position % 188)
        assertTrue(first.position >= start)
        assertEquals(0x47.toByte(), first.take(1)[0])
        first.close()
    }

    @Test fun readerAtTheLiveEdgeWaitsThenGetsNewData() = runBlocking {
        val b = buffer()
        assertTrue(b.append(data(0, 376), 0, 376))
        val r = b.openRead(376)
        assertEquals(0, r.read(ByteArray(10), 0, 10))
        assertTrue(b.append(data(376, 188), 0, 188))
        assertArrayEquals(data(376, 188), r.take(188))
        r.close()
    }

    private fun awaitBlocked(t: Thread) {
        val until = System.nanoTime() + 5_000_000_000L
        while (t.state != Thread.State.TIMED_WAITING && t.state != Thread.State.WAITING) {
            check(System.nanoTime() < until) { "reader never blocked" }
            Thread.yield()
        }
    }

    @Test fun aReaderBlockedAtTheLiveEdgeWakesAtOnceOnAppend() = runBlocking {
        val b = buffer(readWaitMs = 5_000)
        assertTrue(b.append(data(0, 376), 0, 376))
        val r = b.openRead(376)
        var got = -2
        val t = Thread { got = r.read(ByteArray(188), 0, 188) }
        t.start()
        awaitBlocked(t)
        val started = System.nanoTime()
        assertTrue(b.append(data(376, 188), 0, 188))
        t.join(2_000)
        assertFalse("reader still waiting", t.isAlive)
        assertEquals(188, got)
        assertTrue((System.nanoTime() - started) < 2_000_000_000L)
        r.close()
    }

    @Test fun aBlockedReaderWakesOnCloseAndGetsEndOfData() = runBlocking {
        val b = buffer(readWaitMs = 5_000)
        assertTrue(b.append(data(0, 376), 0, 376))
        val r = b.openRead(376)
        var got = -2
        val t = Thread { got = r.read(ByteArray(188), 0, 188) }
        t.start()
        awaitBlocked(t)
        b.close()
        t.join(2_000)
        assertFalse("reader still waiting", t.isAlive)
        assertEquals(-1, got)
    }

    @Test fun aBlockedReaderWakesWhenTheBufferFails() = runBlocking {
        val b = buffer(readWaitMs = 5_000)
        assertTrue(b.append(data(0, 1128), 0, 1128))
        val r = b.openRead(1128)
        var got = -2
        val t = Thread { got = r.read(ByteArray(188), 0, 188) }
        t.start()
        awaitBlocked(t)
        storage.broken = true
        assertFalse(b.append(data(1128, 100), 0, 100))
        t.join(2_000)
        assertFalse(t.isAlive)
        assertEquals(-1, got)
    }

    @Test fun diskFullWithTheFrontChunkHeldStopsAndKeepsIt() = runBlocking {
        val small = FakeStorage(quota = 3_000)
        val b = buffer(store = small)
        assertTrue(b.append(data(0, 3000), 0, 3000))
        val r = b.openRead(0)
        assertFalse(b.append(data(3000, 1000), 0, 1000))
        assertTrue(b.failed())
        assertEquals(1000L, small.size(chunkFile(0)))
        assertEquals(0L, b.startByte())
        assertArrayEquals(data(0, 1000), r.take(1000))
        r.close()
    }

    @Test fun readerOverrunByAge() = runBlocking {
        val t0 = now
        val b = buffer(windowMs = 10_000)
        assertTrue(b.append(data(0, 500), 0, 500))
        now += 1_000
        val r = b.openRead(0)
        var at = 500L
        repeat(29) {
            assertTrue(b.append(data(at, 500), 0, 500))
            at += 500
            now += 1_000
        }
        assertEquals(0L, b.startByte())
        assertEquals(t0 + 30_000, now)
        assertEquals(10_152L, b.readerOverrun())
        r.close()
        assertNull(b.readerOverrun())
    }

    @Test fun aReaderRacingARollAndATrimSeesEveryByte() = runBlocking {
        val total = 200_000
        val b = buffer(maxBytes = 5_000)
        val r = b.openRead(0)
        val bad = java.util.concurrent.atomic.AtomicInteger()
        val read = java.util.concurrent.atomic.AtomicLong()
        val writerDone = java.util.concurrent.atomic.AtomicBoolean()
        val reader = Thread {
            val buf = ByteArray(300)
            val deadline = System.nanoTime() + 20_000_000_000L
            while (System.nanoTime() < deadline) {
                val n = r.read(buf, 0, buf.size)
                if (n < 0) break
                if (n == 0) { if (writerDone.get() && read.get() == total.toLong()) break else continue }
                for (i in 0 until n) if (buf[i] != at(read.get() + i)) bad.incrementAndGet()
                read.addAndGet(n.toLong())
            }
        }
        reader.start()
        val writer = async(Dispatchers.Default) {
            var at = 0L
            repeat(total / 500) {
                assertTrue(b.append(data(at, 500), 0, 500))
                at += 500
            }
            writerDone.set(true)
        }
        writer.await()
        reader.join(25_000)
        assertFalse(reader.isAlive)
        assertEquals(0, bad.get())
        assertEquals(total.toLong(), read.get())
        r.close()
        assertTrue(b.append(data(total.toLong(), 500), 0, 500))
        assertTrue(b.startByte() > 0)
    }

    @Test fun closeFromACancelledScopeStillRemovesEverything() = runBlocking {
        val b = buffer()
        assertTrue(b.append(data(0, 2500), 0, 2500))
        val job = CoroutineScope(Dispatchers.Default).launch {
            coroutineContext.job.cancel()
            b.close()
        }
        job.join()
        assertTrue(storage.files.isEmpty())
        assertTrue(storage.folders.isEmpty())
    }

    @Test fun sweepFromACancelledScopeStillRemovesTheLeftovers() = runBlocking {
        storage.openAppend(chunkFile(0)).use { it.write(ByteArray(10)) }
        storage.folders += folder
        CoroutineScope(Dispatchers.Default).launch {
            coroutineContext.job.cancel()
            DiskTsBuffer.sweep(storage, folder)
        }.join()
        assertTrue(storage.files.isEmpty())
        assertFalse(folder in storage.folders)
    }

    @Test fun closeDuringAnOpeningAppendLeaksNoStream() = runBlocking {
        val b = buffer()
        val gate = FakeStorage.Gate()
        storage.appendGate = gate
        val result = async(Dispatchers.Default) { b.append(data(0, 100), 0, 100) }
        gate.entered.await()
        b.close()
        gate.release.complete(Unit)
        assertFalse(result.await())
        assertEquals(0, storage.openWriters.get())
        assertTrue(storage.files.isEmpty())
    }

    @Test fun readerClosedWhileOpeningItsStreamLeaksNone() = runBlocking {
        val b = buffer()
        assertTrue(b.append(data(0, 500), 0, 500))
        val r = b.openRead(0)
        val gate = FakeStorage.Gate()
        storage.readGate = gate
        var got = -2
        val t = Thread { got = r.read(ByteArray(100), 0, 100) }
        t.start()
        gate.entered.await()
        r.close()
        gate.release.complete(Unit)
        t.join(5_000)
        assertFalse(t.isAlive)
        assertEquals(-1, got)
        assertEquals(0, storage.openReaders.get())
    }
}
