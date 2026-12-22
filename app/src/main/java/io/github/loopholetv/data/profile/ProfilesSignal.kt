package io.github.loopholetv.data.profile

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import java.util.concurrent.atomic.AtomicLong

/**
 * Says that a profile was changed on this TV, so the sync service sends the change on. Many signals in a row
 * are one: whoever listens reads what is new from the table.
 */
class ProfilesSignal {
    private val channel = Channel<Unit>(Channel.CONFLATED)

    private val counter = AtomicLong()

    /** Grows with every [fire]: a peer that was sent the profiles at a lower number has not seen the latest change. */
    val version: Long get() = counter.get()

    /** Safe from any thread, and never blocks. */
    fun fire() {
        counter.incrementAndGet()
        channel.trySend(Unit)
    }

    val changes: Flow<Unit> get() = channel.receiveAsFlow()
}
