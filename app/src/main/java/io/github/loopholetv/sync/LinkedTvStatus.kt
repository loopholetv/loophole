package io.github.loopholetv.sync

/** How a linked TV is doing, as far as this TV can tell from what it holds in memory. */
enum class LinkedTvState {
    /** Heard from lately and the last exchange went through. */
    IN_STEP,

    /** Not heard from (Loophole closed or off the network), or not answering. */
    OFFLINE,

    /** Sync is off here, or the other TV said it is off or not in the group (a hint, not proof). */
    OFF,

    /** Heard from, but no exchange has gone through yet (one is under way or about to start). */
    CHECKING,

    /** The other TV speaks another version of sync. */
    NEEDS_UPDATE,
}

/** One TV of this TV's group for the Linked TVs page; [lastSyncedMs] is wall time, or null when none was in step since start. */
data class LinkedTvStatus(
    val id: String,
    val name: String,
    val state: LinkedTvState,
    val lastSyncedMs: Long?,
    /** The sync protocol version the TV announces; null when it is not heard from. */
    val peerSync: Int? = null,
) {
    // The name is the TV's own and can hold anything the person typed: it stays out of logs.
    override fun toString() = "LinkedTvStatus(state=$state)" // not UI text
}
