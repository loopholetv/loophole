package io.github.loopholetv.data.profile

import androidx.room.withTransaction
import io.github.loopholetv.data.db.AppDatabase
import io.github.loopholetv.data.db.ProfileEntity
import io.github.loopholetv.data.db.SyncMarkDao
import io.github.loopholetv.data.repo.HISTORY_SIZE
import io.github.loopholetv.sync.ProfileTarget
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What one run did, as counts. */
data class MergeReport(val merged: Int, val moved: Int, val removed: Int)

/**
 * Keeps what profiles hold in step with the profile list: profiles that share a name and the Kids flag are merged
 * into the one with the smallest id, what a merged profile held moves to the winner, and what a deleted profile
 * held is removed. Running it again changes nothing.
 *
 * The profile in use is never touched: its own tombstone is stored but its rows stay where they are until it is
 * left (the next run, with another profile in use or at the next start). A run never switches the profile and never
 * writes a Kids flag.
 */
class ProfileMerger(
    private val db: AppDatabase,
    private val repo: ProfileRepository,
    private val nowMs: () -> Long = System::currentTimeMillis,
    /** The profile in use right now, read again for each profile handled so a switch during a run is seen. */
    private val active: () -> ProfileId? = { null },
) {
    /** Runs one at a time: two overlapping runs would move the same rows twice. */
    private val lock = Mutex()

    suspend fun run(activeId: ProfileId?): MergeReport = lock.withLock {
        val merged = repo.mergeSameNames()
        var moved = 0
        var removed = 0
        val rows = repo.rowsNow()
        for (row in rows.filter { it.deleted }) {
            if (row.id == activeId?.value || row.id == active()?.value) continue
            when (val target = repo.resolve(row.id)) {
                is ProfileTarget.Redirect -> if (moveRows(row.id, target.winner)) moved++
                // A winner that is not known here yet may still arrive: the rows wait for it.
                else -> if (endsInDeletion(row, rows) && removeRows(row.id)) removed++
            }
        }
        MergeReport(merged, moved, removed)
    }

    /** Whether the chain from [start] demonstrably ends in a profile deleted without a winner. */
    private fun endsInDeletion(start: ProfileEntity, rows: List<ProfileEntity>): Boolean {
        val byId = rows.associateBy { it.id }
        var row = start
        repeat(MAX_HOPS + 1) {
            val next = row.mergedInto ?: return row.deleted
            row = byId[next] ?: return false
            if (!row.deleted) return false
        }
        return false
    }

    /** Moves the rows and marks of [loser] to [winner]; false when nothing changed. */
    private suspend fun moveRows(loser: String, winner: String): Boolean = db.withTransaction {
        val marks = db.syncMarkDao().marksOf(loser)
        val hadRows = holdsRows(loser)
        if (!hadRows && marks.isEmpty()) return@withTransaction false
        db.profileRowsDao().moveAll(loser, winner, HISTORY_SIZE)
        // The marks go to the winner with the stamps they had: no new stamp, so nothing is said again.
        val now = nowMs()
        var changed = hadRows
        for (mark in marks) if (db.syncMarkDao().putIfNewer(mark.copy(profileId = winner), now)) changed = true
        db.syncMarkDao().deleteMarksOf(loser).let { if (it > 0) changed = true }
        changed
    }

    /**
     * Removes what [id] held; false when nothing changed (the newest mark is always kept, see
     * [SyncMarkDao.deleteMarksOf]).
     */
    private suspend fun removeRows(id: String): Boolean = db.withTransaction {
        val hadRows = holdsRows(id)
        db.profileRowsDao().removeAll(id)
        val cleared = db.syncMarkDao().deleteMarksOf(id) > 0
        hadRows || cleared
    }

    private companion object {
        /** As many hops as the mark resolver follows. */
        const val MAX_HOPS = 8
    }

    private suspend fun holdsRows(id: String): Boolean = db.profileRowsDao().holds(id)
}
