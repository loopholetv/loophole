package io.github.loopholetv.sync

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel

/**
 * Says that a mark was written on this TV. Many signals in a row are one: whoever listens reads what is new from the
 * table, so nothing but "there is news" needs to be remembered.
 */
class StampSignal {
    private val channel = Channel<Unit>(Channel.CONFLATED)

    /** Safe from any thread, and never blocks. */
    fun fire() {
        channel.trySend(Unit)
    }

    val events: ReceiveChannel<Unit> get() = channel
}

/**
 * Turns "the table changed" into "a local stamp was committed". Room says a table changed after any commit, whoever
 * made it, and possibly while a stamping transaction is still open; so the news is judged from what the table holds:
 * it fires when the highest committed arrival number of a locally made mark ([maxLocalSeq]) is above the last one it
 * fired for. A look that finds nothing new, or one made before the commit, says nothing and loses nothing: the
 * commit's own look finds the mark. A table that cannot be read counts as news, which only costs one idle look.
 */
class StampAnnouncer(private val maxLocalSeq: () -> Long?, private val fire: () -> Unit) {
    private var last = 0L

    @Synchronized fun invalidated() {
        val seq = try {
            maxLocalSeq()
        } catch (_: Exception) {
            fire()
            return
        } ?: return
        if (seq > last) {
            last = seq
            fire()
        }
    }
}
