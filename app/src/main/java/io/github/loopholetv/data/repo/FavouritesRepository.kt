package io.github.loopholetv.data.repo

import androidx.room.withTransaction
import io.github.loopholetv.data.db.AppDatabase
import io.github.loopholetv.data.db.ChannelEntity
import io.github.loopholetv.data.db.ChannelRef
import io.github.loopholetv.data.db.SyncMarkEntity
import io.github.loopholetv.data.db.ref
import io.github.loopholetv.data.profile.ProfileId
import io.github.loopholetv.sync.MarkMerge
import io.github.loopholetv.sync.MarkWriter
import io.github.loopholetv.sync.key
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

    /** Every stored favourite of [profile] (also those whose channel is currently absent). */
    fun refs(profile: ProfileId): Flow<Set<ChannelRef>> = dao.refs(profile.value).map { it.toSet() }

    /** [profile]'s favourites whose channel is present. */
    fun count(profile: ProfileId): Flow<Int> = dao.count(profile.value)

    suspend fun isFavourite(profile: ProfileId, c: ChannelEntity): Boolean =
        dao.contains(profile.value, c.playlistId, c.key)

    /**
     * Adds [c] (at the end) or removes it for [profile]; returns whether it is a favourite now. The change is
     * stamped for sync under [profile].
     */
    suspend fun toggle(profile: ProfileId, c: ChannelEntity): Boolean = db.withTransaction {
        val tag = marks?.tagOf(c.playlistId)
        if (dao.contains(profile.value, c.playlistId, c.key)) {
            dao.remove(profile.value, c.playlistId, c.key)
            marks?.stampFavourite(profile, c, tag, present = false)
            false
        } else {
            dao.add(profile.value, c.ref, clock())
            marks?.stampFavourite(profile, c, tag, present = true)
            true
        }
    }

    /**
     * Stores a mark that came from another TV, with its own stamp (it is never stamped again here), and applies
     * it in the same transaction: a present mark adds the favourite at the end of the mark's own profile, a removal
     * deletes it from there, whoever is watching. [target] is
     * the local channel it resolved to, null when it matched none (the mark then waits to be retried). [writeRow]
     * false stores the mark without touching the row. [alias] is the same fact under this TV's own tag and key, stored
     * with the same stamp when the item was found by name or title, so that what was just applied is accounted
     * for and is never stamped again as this TV's own change. Silent, and nothing is sent on from here. False when the
     * mark was dropped (older than the stored one, or not admissible at [nowMs]).
     */
    suspend fun applyRemote(mark: SyncMarkEntity, target: ChannelRef?, writeRow: Boolean, nowMs: Long, alias: SyncMarkEntity? = null): Boolean = db.withTransaction {
        if (!db.syncMarkDao().putIfNewer(mark.copy(unresolved = target == null), nowMs)) return@withTransaction false
        if (target != null && writeRow) {
            writeMarked(mark, target)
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
        val current = markDao.get(mark.key())
        if (current == null || !current.unresolved || MarkMerge.compare(current, mark) != 0) return@withTransaction false
        if (writeRow) {
            writeMarked(mark, target)
            alias?.let { markDao.putIfNewer(it, nowMs) }
        }
        markDao.settle(mark.key())
        true
    }

    private suspend fun writeMarked(mark: SyncMarkEntity, target: ChannelRef) {
        if (mark.present) dao.add(mark.profileId, target, clock()) else dao.remove(mark.profileId, target.playlistId, target.key)
    }

    /** Moves [c] one place earlier (direction < 0) or later in [profile]'s order; false at either end. */
    suspend fun move(profile: ProfileId, c: ChannelEntity, direction: Int): Boolean =
        dao.move(profile.value, c.ref, direction)
}
