package io.github.loopholetv.data.repo

import androidx.room.withTransaction
import io.github.loopholetv.data.db.AppDatabase
import io.github.loopholetv.data.db.ChannelEntity
import io.github.loopholetv.data.db.ChannelRef
import io.github.loopholetv.data.db.SyncMarkEntity
import io.github.loopholetv.data.db.ref
import io.github.loopholetv.sync.MarkMerge
import io.github.loopholetv.sync.MarkWriter
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.time.Instant

/**
 * Favourite channels, kept by (playlistId, key) so they survive playlist refreshes. Every add and remove goes
 * through here, in one transaction with its sync mark, whether or not this TV is linked.
 * Deleting a playlist or a channel leaving its playlist removes no favourite on purpose: no removal is marked.
 */
class FavouritesRepository(
    private val db: AppDatabase,
    private val marks: MarkWriter? = null,
    private val clock: () -> Instant = Instant::now,
) {
    private val dao = db.favouriteDao()

    /** Every stored favourite (also those whose channel is currently absent). */
    val refs: Flow<Set<ChannelRef>> = dao.refs().map { it.toSet() }

    /** Favourites whose channel is present. */
    val count: Flow<Int> = dao.count()

    suspend fun isFavourite(c: ChannelEntity): Boolean = dao.contains(c.playlistId, c.key)

    /** Adds [c] (at the end) or removes it; returns whether it is a favourite now. */
    suspend fun toggle(c: ChannelEntity): Boolean = db.withTransaction {
        val tag = if (marks != null) marks.tagOf(c.playlistId) else null
        if (dao.contains(c.playlistId, c.key)) {
            dao.remove(c.playlistId, c.key)
            marks?.stampFavourite(c, tag, present = false)
            false
        } else {
            dao.add(c.ref, clock())
            marks?.stampFavourite(c, tag, present = true)
            true
        }
    }

    /**
     * Stores a mark that came from another TV, with its own stamp (it is never stamped again here), and applies
     * it in the same transaction: a present mark adds the favourite at the end, a removal deletes it. [target] is
     * the local channel it resolved to, null when it matched none (the mark then waits to be retried). [writeRow]
     * false stores the mark without touching the row. [alias] is the same fact under this TV's own tag and key, stored
     * with the same stamp when the item was found by name or title, so that what was just applied is accounted
     * for and is never stamped again as this TV's own change. Silent, and nothing is sent on from here. False when the
     * mark was dropped (older than the stored one, or not admissible at [nowMs]).
     */
    suspend fun applyRemote(mark: SyncMarkEntity, target: ChannelRef?, writeRow: Boolean, nowMs: Long, alias: SyncMarkEntity? = null): Boolean = db.withTransaction {
        if (!db.syncMarkDao().putIfNewer(mark.copy(unresolved = target == null), nowMs)) return@withTransaction false
        if (target != null && writeRow) {
            writeMarked(mark.present, target)
            alias?.let { db.syncMarkDao().putIfNewer(it, nowMs) }
        }
        true
    }

    /**
     * Applies a stored mark that was waiting for a local item and now resolves to [target]. False when the mark
     * was replaced meanwhile (the newer one is what counts) or already applied.
     */
    suspend fun applyWaiting(mark: SyncMarkEntity, target: ChannelRef, writeRow: Boolean, nowMs: Long, alias: SyncMarkEntity? = null): Boolean = db.withTransaction {
        val markDao = db.syncMarkDao()
        val current = markDao.get(mark.kind, mark.tag, mark.itemKey)
        if (current == null || !current.unresolved || MarkMerge.compare(current, mark) != 0) return@withTransaction false
        if (writeRow) {
            writeMarked(mark.present, target)
            alias?.let { markDao.putIfNewer(it, nowMs) }
        }
        markDao.settle(mark.kind, mark.tag, mark.itemKey)
        true
    }

    private suspend fun writeMarked(present: Boolean, target: ChannelRef) {
        if (present) dao.add(target, clock()) else dao.remove(target.playlistId, target.key)
    }

    /** Moves [c] one place earlier (direction < 0) or later; false at either end. */
    suspend fun move(c: ChannelEntity, direction: Int): Boolean = dao.move(c.ref, direction)
}
