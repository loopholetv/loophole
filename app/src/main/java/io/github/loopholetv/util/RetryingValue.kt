package io.github.loopholetv.util

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * A value loaded on first use and then kept. A load that throws is not kept: the next [await] tries again, so a
 * one-off failure does not poison every later caller. Concurrent callers share one load.
 */
class RetryingValue<T : Any>(private val load: suspend () -> T) {
    private val lock = Mutex()

    @Volatile private var value: T? = null

    suspend fun await(): T = value ?: lock.withLock { value ?: load().also { value = it } }
}
