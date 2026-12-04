package io.github.loopholetv.sync

import io.github.loopholetv.data.db.LockDao
import io.github.loopholetv.data.db.SyncMarkEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

/** Emits whenever the set of locked channels, films, categories, groups or shows changes. Only equality of successive values matters. */
fun LockDao.lockSignature(): Flow<Any> =
    combine(lockedChannels(), lockedGroups(), lockedShows()) { channels, groups, shows -> listOf(channels.toSet(), groups.toSet(), shows.toSet()) }

/**
 * Decides which marks may leave this TV. A mark that is about a locked item here is never sent, whoever stamped it
 * and whether it says present or removed: not by key, and not by name either (a mark from another TV that names a
 * locked channel only by its title is still that channel). The PIN being entered right now changes nothing, and a lock
 * put on after something was shared does not take it back: nothing is stamped or sent for it.
 *
 * "About a locked item" is decided over every item the mark could mean, not just the one this TV would pick, so an
 * ambiguous mark is withheld when any candidate is locked. A mark that matches nothing here is sent: it cannot be
 * locked here.
 */
class SyncLockFilter(
    private val lock: LockDao,
    private val resolver: MarkResolver,
) {
    /** [marks] without those about locked items, in their order; [index] is the one [ResolutionIndex.load] reads. */
    suspend fun sendable(marks: List<SyncMarkEntity>, index: ResolutionIndex): List<SyncMarkEntity> =
        marks.filterNot { locked(it, index) }

    private suspend fun locked(mark: SyncMarkEntity, index: ResolutionIndex): Boolean {
        // The playlists that carry the mark's own tag, turned on or not: a lock outlives the playlist being off.
        for (playlistId in index.playlistsWithTag(mark.tag)) {
            if (lockedItem(mark.kind, playlistId, mark.itemKey)) return true
        }
        return resolver.candidates(mark, index).any { lockedItem(mark.kind, it.playlistId, it.key) }
    }

    private suspend fun lockedItem(kind: SyncKind, playlistId: Long, key: String): Boolean = when (kind) {
        SyncKind.FAVOURITE -> lock.channelLocked(playlistId, key)
        SyncKind.MY_FILM -> lock.filmLocked(playlistId, key)
        SyncKind.MY_SHOW -> lock.showLocked(playlistId, key)
    }
}
