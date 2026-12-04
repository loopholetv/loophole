package io.github.loopholetv.sync

import io.github.loopholetv.data.db.SyncMarkEntity

/** The one merge rule, a total order on marks, so the result is the same whatever order marks arrive in. */
object MarkMerge {
    /**
     * Orders by stamp, then TV id, then content: a removal beats a presence, then the hints compare
     * (nulls first). Equal only when the marks say the same thing.
     */
    fun compare(a: SyncMarkEntity, b: SyncMarkEntity): Int {
        val byStamp = Stamp.compare(Stamp(a.stamp, a.stampNode), Stamp(b.stamp, b.stampNode))
        if (byStamp != 0) return byStamp
        if (a.present != b.present) return if (a.present) -1 else 1
        return compareValues(a.name, b.name).takeIf { it != 0 }
            ?: compareValues(a.group, b.group).takeIf { it != 0 }
            ?: compareValues(a.guideId, b.guideId).takeIf { it != 0 }
            ?: compareValues(a.year, b.year)
    }

    /** True when [incoming] should replace [existing]; an identical mark is not a win. */
    fun wins(incoming: SyncMarkEntity, existing: SyncMarkEntity?): Boolean =
        existing == null || compare(incoming, existing) > 0

    /**
     * Whether an incoming mark may be stored and applied at [nowMs]; callers drop marks that fail.
     * Rejected: a stamp outside `[0, now + one day]` (it would pin this TV's clock), and a removal older than
     * the tombstone window (it is already forgotten everywhere it matters).
     *
     * Accepted resurrection: if this TV has purged its own tombstone and a long-offline peer still holds an
     * older present mark, that mark returns here as present. Only a new removal ends it. The reverse also
     * happens: a receiver that still holds an older present mark drops a stale removal and keeps the item,
     * while the sender has already purged it.
     */
    fun admissible(m: SyncMarkEntity, nowMs: Long): Boolean =
        isPlausibleStamp(m.stamp, nowMs) && (m.present || m.stamp >= tombstoneCutoff(nowMs))
}
