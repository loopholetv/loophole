package io.github.loopholetv.multiview

/** Whether one more picture may hold a provider connection, and when not, who holds the room. */
sealed interface GateResult {
    data object Granted : GateResult

    /**
     * No room. [limit] is the limit that applied (the lower of the playlist's and the one learned),
     * [byRecordings] and [byTiles] what holds it ([byOthers]: a player, cast or preview still holding a stream), [learned] that the provider's refusal set it, and
     * [limitIsDefault] that the playlist has no limit of its own and no account limit.
     */
    data class AtLimit(
        val limit: Int,
        val byRecordings: Int,
        val byTiles: Int,
        val learned: Boolean,
        val limitIsDefault: Boolean,
        val byOthers: Int = 0,
    ) : GateResult
}

object ConnectionGate {
    /**
     * Granted while [recordings] plus [tiles] plus [others] (streams of a player, cast or preview that
     * still hold the provider) are below the lower of [limit] and [learned].
     */
    fun decide(limit: Int, learned: Int?, recordings: Int, tiles: Int, limitIsDefault: Boolean, others: Int = 0): GateResult {
        val effective = minOf(limit, learned ?: limit)
        if (recordings + tiles + others < effective) return GateResult.Granted
        return GateResult.AtLimit(effective, recordings, tiles, learned != null && learned < limit, limitIsDefault, others)
    }
}

/**
 * What providers taught this session about how many connections they really give, per host. An entry
 * remembers the playlist limit in force when it was learned and is dropped once that limit differs, so
 * editing Connections allowed starts again from the setting (a change seen by [forget] clears it at once).
 */
class LearnedLimits {
    private class Entry(val value: Int, val playlistLimit: Int)

    private val entries = HashMap<String, Entry>()

    @Synchronized
    fun learn(host: String, held: Int, playlistLimit: Int) {
        entries[host] = Entry(held.coerceAtLeast(1), playlistLimit)
    }

    @Synchronized
    fun valueFor(host: String, playlistLimit: Int): Int? {
        val e = entries[host] ?: return null
        if (e.playlistLimit != playlistLimit) {
            entries.remove(host)
            return null
        }
        return e.value
    }

    /** Forgets what was learned about [host], after its playlist limit was seen to change. */
    @Synchronized
    fun forget(host: String) {
        entries.remove(host)
    }

    @Synchronized
    fun clear() = entries.clear()

    @Synchronized
    override fun toString(): String = "LearnedLimits(hosts=${entries.size})"
}
