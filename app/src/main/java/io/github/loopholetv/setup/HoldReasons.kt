package io.github.loopholetv.setup

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * Why this TV is not taking other TVs' setup and link requests right now. Each reason is switched on and off by its
 * own owner and never by another's, so one clearing its reason cannot lift another's hold. Requests are refused
 * while any reason is on. Safe to read and change from any thread.
 *
 * [initial] reasons are on from the start: the Kids reason is, until the profile in use is known, so a request that
 * arrives while the app is still starting is refused instead of reaching a Kids profile.
 */
class HoldReasons(initial: Set<Reason> = emptySet()) {
    enum class Reason {
        /** The activity is in a picture-in-picture window, where the request screens cannot show. */
        PIP,

        /** The "who is watching" page is showing, and nothing may start before a profile is chosen. */
        PICKER,

        /** A Kids profile is in use; its owner sets it. */
        KIDS,
    }

    private val on = MutableStateFlow(initial)

    /** Whether any reason is on. */
    val held: Boolean get() = on.value.isNotEmpty()

    fun has(reason: Reason): Boolean = reason in on.value

    fun set(reason: Reason, on: Boolean) {
        this.on.update { if (on) it + reason else it - reason }
    }

    override fun toString() = "HoldReasons(count=${on.value.size})"
}
