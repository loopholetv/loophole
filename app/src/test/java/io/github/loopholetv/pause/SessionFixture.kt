package io.github.loopholetv.pause

import io.github.loopholetv.cast.CastHostTest
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking

/**
 * A [PauseSession] over an in-memory buffer whose clock the test moves, for tests of what plays or shows
 * a buffered channel. Nothing here talks to a provider or serves a port.
 */
internal class SessionFixture(
    windowMs: Long = 3_600_000L,
    chunkBytes: Int = 188 * 100,
    id: String = "0123456789abcdef0123456789abcdef",
) {
    val clock = AtomicLong(0L)
    val storage = MemoryStorage()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    val buffer = DiskTsBuffer(
        storage, PAUSE_FOLDER, windowMs, { Long.MAX_VALUE }, { clock.get() }, chunkBytes = chunkBytes, readWaitMs = 50,
    )
    val session = PauseSession(id, buffer, { "http://127.0.0.1:9/pause/$id" }, scope, { false }, { it.shutdown() }, {}, tickMs = 600_000)

    /** Appends [packets] transport-stream packets at the current time of [clock]. */
    fun append(packets: Int, from: Int = 0): Boolean {
        val bytes = CastHostTest.ts(packets, from)
        return runBlocking { buffer.append(bytes, 0, bytes.size) }
    }

    /** Fills the buffer so it holds [minutes] minutes, then publishes the state. */
    fun fill(minutes: Int) {
        append(100)
        clock.addAndGet(minutes * 60_000L)
        append(100, from = 100)
        session.refresh()
    }

    fun close() {
        runBlocking { session.shutdown() }
        scope.cancel()
    }
}
