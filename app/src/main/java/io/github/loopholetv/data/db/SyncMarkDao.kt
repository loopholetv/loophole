package io.github.loopholetv.data.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import io.github.loopholetv.sync.MarkKey
import io.github.loopholetv.sync.MarkMerge
import io.github.loopholetv.sync.SyncKind
import io.github.loopholetv.sync.key

@Dao
abstract class SyncMarkDao {
    @Query("SELECT * FROM sync_marks WHERE kind = :kind AND profileId = :profileId AND tag = :tag AND itemKey = :itemKey")
    protected abstract suspend fun row(kind: SyncKind, profileId: String, tag: String, itemKey: String): SyncMarkEntity?

    /** The mark for exactly this item and profile. */
    open suspend fun get(key: MarkKey): SyncMarkEntity? = row(key.kind, key.profileId, key.tag, key.itemKey)

    @Upsert protected abstract suspend fun upsertRow(m: SyncMarkEntity)

    @Query("SELECT MAX(seq) FROM sync_marks")
    abstract suspend fun maxSeq(): Long?

    /** Stores [m] with the next arrival sequence, replacing any mark for the same item. */
    @Transaction
    open suspend fun put(m: SyncMarkEntity) {
        upsertRow(m.copy(seq = (maxSeq() ?: 0L) + 1))
    }

    /**
     * The merge entry point for marks from other TVs. Stores [m] only when it is admissible at [nowMs]
     * (see [MarkMerge.admissible]) and wins against the stored mark (or there is none); returns false when
     * it was dropped for either reason.
     */
    @Transaction
    open suspend fun putIfNewer(m: SyncMarkEntity, nowMs: Long): Boolean {
        if (!MarkMerge.admissible(m, nowMs)) return false
        if (!MarkMerge.wins(m, get(m.key()))) return false
        put(m)
        return true
    }

    /**
     * Marks that arrived here after sequence [seq], in arrival order, at most [limit]. Paging by arrival rather
     * than stamp means a relayed mark with an older stamp is still after a peer's cursor.
     */
    @Query("SELECT * FROM sync_marks WHERE seq > :seq ORDER BY seq LIMIT :limit")
    abstract suspend fun above(seq: Long, limit: Int): List<SyncMarkEntity>

    /**
     * Fills hints a present mark lacks, leaving its stamp and arrival number alone: a local enrichment that
     * changes nothing about which TV's mark wins.
     */
    @Query(
        """UPDATE sync_marks SET name = COALESCE(name, :name), `group` = COALESCE(`group`, :group),
           guideId = COALESCE(guideId, :guideId), year = COALESCE(year, :year)
           WHERE kind = :kind AND profileId = :profileId AND tag = :tag AND itemKey = :itemKey AND present = 1
           AND ((name IS NULL AND :name IS NOT NULL) OR (`group` IS NULL AND :group IS NOT NULL)
                OR (guideId IS NULL AND :guideId IS NOT NULL) OR (year IS NULL AND :year IS NOT NULL))""",
    )
    protected abstract suspend fun fillHintsRow(
        kind: SyncKind, profileId: String, tag: String, itemKey: String,
        name: String?, group: String?, guideId: String?, year: Int?,
    )

    /** Fills the hints of the one mark [key] names; a different profile's mark for the same item is left alone. */
    open suspend fun fillHints(key: MarkKey, name: String?, group: String?, guideId: String?, year: Int?) =
        fillHintsRow(key.kind, key.profileId, key.tag, key.itemKey, name, group, guideId, year)

    @Query("SELECT MAX(stamp) FROM sync_marks")
    abstract suspend fun maxStamp(): Long?

    /**
     * Forgets removal marks stamped before [stamp]; present marks are never purged. The row holding the highest
     * arrival sequence is always kept, so sequences are never reused and a peer's cursor stays valid.
     */
    @Query(
        "DELETE FROM sync_marks WHERE present = 0 AND stamp < :stamp " +
            "AND seq < (SELECT MAX(seq) FROM sync_marks)",
    )
    abstract suspend fun purgeRemovedBefore(stamp: Long): Int

    @Query("SELECT COUNT(*) FROM sync_marks")
    abstract suspend fun count(): Int

    /** Every mark held for [profileId], waiting ones included, in arrival order. */
    @Query("SELECT * FROM sync_marks WHERE profileId = :profileId ORDER BY seq")
    abstract suspend fun marksOf(profileId: String): List<SyncMarkEntity>

    /**
     * Forgets the marks held for [profileId]. The row with the highest arrival sequence stays even then, so
     * sequences are never reused and a peer's cursor stays valid; it names a profile that no longer exists here, so
     * it is dropped wherever it goes.
     */
    @Query(
        "DELETE FROM sync_marks WHERE profileId = :profileId " +
            "AND seq < (SELECT MAX(seq) FROM sync_marks)",
    )
    abstract suspend fun deleteMarksOf(profileId: String): Int

    /** Every present mark, in arrival order. */
    @Query("SELECT * FROM sync_marks WHERE present = 1 ORDER BY seq")
    abstract suspend fun presentMarks(): List<SyncMarkEntity>

    /** Forgets every removal mark. Present marks are untouched. */
    @Query("DELETE FROM sync_marks WHERE present = 0")
    abstract suspend fun deleteRemovals(): Int

    /** Marks from other TVs that matched nothing here yet, in arrival order after [afterSeq], at most [limit]. */
    @Query("SELECT * FROM sync_marks WHERE unresolved = 1 AND seq > :afterSeq ORDER BY seq LIMIT :limit")
    abstract suspend fun unresolvedAfter(afterSeq: Long, limit: Int): List<SyncMarkEntity>

    /** How many marks are waiting for a local item. */
    @Query("SELECT COUNT(*) FROM sync_marks WHERE unresolved = 1")
    abstract fun unresolvedCount(): Flow<Int>

    /** Ends the waiting of one mark once it was applied. Its stamp and arrival number are left alone. */
    @Query(
        "UPDATE sync_marks SET unresolved = 0 WHERE kind = :kind AND profileId = :profileId AND tag = :tag " +
            "AND itemKey = :itemKey AND unresolved = 1",
    )
    protected abstract suspend fun settleRow(kind: SyncKind, profileId: String, tag: String, itemKey: String)

    open suspend fun settle(key: MarkKey) = settleRow(key.kind, key.profileId, key.tag, key.itemKey)
}
