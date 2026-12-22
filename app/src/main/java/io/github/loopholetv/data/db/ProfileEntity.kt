package io.github.loopholetv.data.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/**
 * One profile: who is watching. The original is `main`, with no name until it is renamed. A deleted row stays as
 * a tombstone so the deletion reaches the other TVs; [mergedInto] is local and names the winner of a same-name
 * merge. [stamp] and [stampNode] order concurrent changes the way sync marks are ordered.
 */
@Entity(tableName = "profiles")
data class ProfileEntity(
    @PrimaryKey val id: String,
    val name: String?,
    val colour: Int,
    val kids: Boolean,
    val deleted: Boolean,
    val stamp: Long,
    val stampNode: String,
    val createdAt: Long,
    val mergedInto: String?,
) {
    /** Ids and names are the user's data: only the flags are shown. */
    override fun toString() = "ProfileEntity(deleted=$deleted, kids=$kids)"
}

@Dao
interface ProfileDao {
    /** Every row, tombstones included, oldest first. */
    @Query("SELECT * FROM profiles ORDER BY createdAt, id")
    fun all(): Flow<List<ProfileEntity>>

    @Query("SELECT * FROM profiles ORDER BY createdAt, id")
    suspend fun allOnce(): List<ProfileEntity>

    @Query("SELECT * FROM profiles WHERE id = :id")
    suspend fun get(id: String): ProfileEntity?

    @Upsert
    suspend fun upsert(row: ProfileEntity)

    /** Adds [row] unless its id is taken; returns the new row id, or -1 when it was not added. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(row: ProfileEntity): Long

    @Query("SELECT COUNT(*) FROM profiles WHERE deleted = 0")
    suspend fun liveCount(): Int

    /** Forgets tombstones stamped before [stamp], except the one for [keep]. */
    @Query("DELETE FROM profiles WHERE deleted = 1 AND stamp < :stamp AND id != :keep")
    suspend fun purgeTombstonesBefore(stamp: Long, keep: String): Int

    @Query("SELECT MAX(stamp) FROM profiles")
    suspend fun maxStamp(): Long?

    /** The original profile's row; does nothing when it exists, so a renamed original is never reset. */
    @Query(
        "INSERT OR IGNORE INTO profiles (id, name, colour, kids, deleted, stamp, stampNode, createdAt, mergedInto) " +
            "VALUES ('main', NULL, 0, 0, 0, 0, '-', 0, NULL)",
    )
    suspend fun insertMainIfAbsent()
}

/** The highest stamp held in the sync marks or the profiles, or null when there is none: what the shared clock stays above. */
suspend fun AppDatabase.highestStamp(): Long? {
    val marks = syncMarkDao().maxStamp()
    val profile = profileDao().maxStamp()
    return if (marks == null) profile else if (profile == null) marks else maxOf(marks, profile)
}
