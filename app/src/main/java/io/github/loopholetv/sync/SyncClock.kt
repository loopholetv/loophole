package io.github.loopholetv.sync

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** A change's position in time: a stamp (wall milliseconds shl 16 or a counter) and the TV that made it. */
data class Stamp(val value: Long, val node: String) {
    companion object {
        /** Orders by stamp, then by TV id, so two different changes never tie. */
        fun compare(a: Stamp, b: Stamp): Int {
            val byValue = a.value.compareTo(b.value)
            return if (byValue != 0) byValue else a.node.compareTo(b.node)
        }
    }
}

/** How long a removal mark is kept before it is forgotten. */
const val TOMBSTONE_MS: Long = 90L * 24 * 3600 * 1000

/** The stamp below which removal marks are forgotten at [nowMs]. */
fun tombstoneCutoff(nowMs: Long): Long = (nowMs - TOMBSTONE_MS).coerceAtLeast(0L) shl COUNTER_BITS

private const val COUNTER_BITS = 16

/** How far ahead of this TV's own clock a peer's stamp may be before it is refused. */
const val MAX_SKEW_MS: Long = 24L * 3600 * 1000

/** True when [stamp] lies in `[0, (nowMs + MAX_SKEW_MS) shl 16]`. */
fun isPlausibleStamp(stamp: Long, nowMs: Long): Boolean = stamp in 0L..((nowMs + MAX_SKEW_MS) shl COUNTER_BITS)

/**
 * The stamp below which removals may be purged, or null when there is nothing to purge against. It is bounded
 * by the newest stamp held, so a TV whose clock is far ahead never purges removals younger than the newest
 * change it knows of.
 */
fun purgeCutoff(nowMs: Long, highestStamp: Long?): Long? {
    val highest = highestStamp ?: return null
    return tombstoneCutoff(minOf(nowMs, highest shr COUNTER_BITS))
}

/**
 * A hybrid logical clock: every new stamp is above the wall clock and above every stamp this TV has issued or
 * seen, so a TV whose clock is behind still orders its changes after what it has received. A counter in the
 * low bits separates changes within a millisecond; when it overflows the carry advances the wall part.
 * [highestSeen] reads the highest stamp already stored, so no clock state is kept of its own.
 */
class SyncClock(
    private val nodeId: () -> String,
    private val wallMs: () -> Long,
    private val highestSeen: suspend () -> Long?,
) {
    private val lock = Mutex()
    private var floor = 0L

    /** This TV's id, the node of every stamp it issues. */
    fun node(): String = nodeId()

    suspend fun next(): Stamp = lock.withLock {
        val stored = highestSeen() ?: 0L
        val highest = maxOf(floor, stored)
        check(highest < Long.MAX_VALUE - 1) { "Sync stamps are exhausted" }
        val next = maxOf(wallMs() shl COUNTER_BITS, highest + 1)
        floor = next
        Stamp(next, nodeId())
    }

    /** Raises the floor: later stamps are always above [stamp]. Implausible stamps are ignored. */
    suspend fun observe(stamp: Long) = lock.withLock {
        if (isPlausibleStamp(stamp, wallMs())) floor = maxOf(floor, stamp)
    }
}
