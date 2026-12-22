package io.github.loopholetv.data.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction

/**
 * What a profile holds in the five state tables, for moving it to another profile when two are merged and for
 * removing it when a profile is deleted. Sync marks are handled by [SyncMarkDao]. Every query names the profiles it
 * acts on. Used inside the caller's transaction.
 */
@Dao
abstract class ProfileRowsDao {
    /**
     * Moves everything [from] holds to [to] and leaves nothing behind. Where both hold the same item the row of [to]
     * stays, except that for progress and history the later watch wins (on equal times [to] stays). Moved favourites
     * go after the ones [to] already has, in their own order.
     */
    @Transaction
    open suspend fun moveAll(from: String, to: String, historyKeep: Int) {
        moveFavourites(from, to, lastFavouritePosition(to))
        removeOlderHistory(from, to)
        moveHistory(from, to)
        trimHistory(to, historyKeep)
        removeOlderProgress(from, to)
        moveProgress(from, to)
        moveMyList(from, to)
        moveDismissed(from, to)
        removeAll(from)
    }

    /** Removes everything [profileId] holds in the five state tables. */
    @Transaction
    open suspend fun removeAll(profileId: String) {
        removeFavourites(profileId)
        removeHistory(profileId)
        removeProgress(profileId)
        removeMyList(profileId)
        removeDismissed(profileId)
    }

    /** Whether [profileId] holds a row in any of the five state tables. */
    @Query(
        """SELECT EXISTS(SELECT 1 FROM favourites WHERE profileId = :profileId)
           OR EXISTS(SELECT 1 FROM history WHERE profileId = :profileId)
           OR EXISTS(SELECT 1 FROM vod_progress WHERE profileId = :profileId)
           OR EXISTS(SELECT 1 FROM vod_my_list WHERE profileId = :profileId)
           OR EXISTS(SELECT 1 FROM vod_continue_dismissed WHERE profileId = :profileId)""",
    )
    abstract suspend fun holds(profileId: String): Boolean

    @Query("SELECT COALESCE(MAX(position), 0) FROM favourites WHERE profileId = :profileId")
    protected abstract suspend fun lastFavouritePosition(profileId: String): Long

    @Query("UPDATE OR IGNORE favourites SET profileId = :to, position = position + :offset WHERE profileId = :from")
    protected abstract suspend fun moveFavourites(from: String, to: String, offset: Long)

    @Query(
        """DELETE FROM history WHERE profileId = :to AND EXISTS (SELECT 1 FROM history l WHERE l.profileId = :from
           AND l.playlistId = history.playlistId AND l.channelKey = history.channelKey AND l.watchedAt > history.watchedAt)""",
    )
    protected abstract suspend fun removeOlderHistory(from: String, to: String)

    @Query("UPDATE OR IGNORE history SET profileId = :to WHERE profileId = :from")
    protected abstract suspend fun moveHistory(from: String, to: String)

    @Query(
        """DELETE FROM history WHERE profileId = :profileId AND rowid NOT IN
           (SELECT rowid FROM history WHERE profileId = :profileId ORDER BY watchedAt DESC LIMIT :keep)""",
    )
    protected abstract suspend fun trimHistory(profileId: String, keep: Int)

    @Query(
        """DELETE FROM vod_progress WHERE profileId = :to AND EXISTS (SELECT 1 FROM vod_progress l
           WHERE l.profileId = :from AND l.kind = vod_progress.kind AND l.playlistId = vod_progress.playlistId
           AND l.`key` = vod_progress.`key` AND l.lastWatchedAt > vod_progress.lastWatchedAt)""",
    )
    protected abstract suspend fun removeOlderProgress(from: String, to: String)

    @Query("UPDATE OR IGNORE vod_progress SET profileId = :to WHERE profileId = :from")
    protected abstract suspend fun moveProgress(from: String, to: String)

    @Query("UPDATE OR IGNORE vod_my_list SET profileId = :to WHERE profileId = :from")
    protected abstract suspend fun moveMyList(from: String, to: String)

    @Query("UPDATE OR IGNORE vod_continue_dismissed SET profileId = :to WHERE profileId = :from")
    protected abstract suspend fun moveDismissed(from: String, to: String)

    @Query("DELETE FROM favourites WHERE profileId = :profileId")
    protected abstract suspend fun removeFavourites(profileId: String)

    @Query("DELETE FROM history WHERE profileId = :profileId")
    protected abstract suspend fun removeHistory(profileId: String)

    @Query("DELETE FROM vod_progress WHERE profileId = :profileId")
    protected abstract suspend fun removeProgress(profileId: String)

    @Query("DELETE FROM vod_my_list WHERE profileId = :profileId")
    protected abstract suspend fun removeMyList(profileId: String)

    @Query("DELETE FROM vod_continue_dismissed WHERE profileId = :profileId")
    protected abstract suspend fun removeDismissed(profileId: String)
}
