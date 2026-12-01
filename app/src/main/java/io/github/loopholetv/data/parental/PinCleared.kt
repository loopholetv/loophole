package io.github.loopholetv.data.parental

/**
 * Proof that this TV's PIN isn't in the way: it has none, or it was entered and is still good, or a
 * phone session has been cleared by the PIN. A backup carries every playlist login and the PIN hash,
 * so saving or restoring one needs this proof; it is only made here.
 *
 * Obtain one with [clearedForTv] on the TV, or from the phone server's `pinCleared` for a phone's
 * request. Get it when acting and don't keep it.
 */
class PinCleared internal constructor() {
    override fun toString() = "PinCleared"
}

/** A proof for the TV's own screens: non-null only while there is no PIN or it has been entered. */
fun ParentalLock.clearedForTv(): PinCleared? = when (state.value) {
    LockState.NoPin, is LockState.Unlocked -> PinCleared()
    LockState.Locked -> null
}
