package io.github.loopholetv.data.db

import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow
import java.time.Instant

/**
 * Favourites joined to the visible channels currently present (skipped while their key is absent,
 * or while the channel, its group or its playlist is hidden).
 */
private const val VISIBLE =
    "favourites f JOIN channels c ON c.playlistId = f.playlistId AND c.`key` = f.channelKey AND c.visible = 1"

/**
 * Favourite channels of one profile in the user's order (`position`, then channel id). Every read goes through the
 * join, so a favourite whose channel vanished on refresh is skipped until the key returns. Every method takes the
 * profile first.
 */
@Dao
abstract class FavouriteDao {
    /** Every stored favourite of [profileId] in order, including hidden ones. */
    @Query("SELECT playlistId, channelKey AS `key` FROM favourites WHERE profileId = :profileId ORDER BY position")
    abstract fun refs(profileId: String): Flow<List<ChannelRef>>

    /** Favourites whose channel exists. */
    @Query("SELECT COUNT(*) FROM $VISIBLE WHERE f.profileId = :profileId")
    abstract fun count(profileId: String): Flow<Int>

    @Query("SELECT c.* FROM $VISIBLE WHERE f.profileId = :profileId ORDER BY f.position, c.id")
    abstract fun channels(profileId: String): PagingSource<Int, ChannelEntity>

    /** Appends [ref] after the last favourite of [profileId]; does nothing when it already is one. */
    open suspend fun add(profileId: String, ref: ChannelRef, at: Instant) = insertLast(profileId, ref.playlistId, ref.key, at)

    @Query("DELETE FROM favourites WHERE profileId = :profileId AND playlistId = :playlistId AND channelKey = :channelKey")
    abstract suspend fun remove(profileId: String, playlistId: Long, channelKey: String)

    @Query(
        "SELECT EXISTS(SELECT 1 FROM favourites WHERE profileId = :profileId AND playlistId = :playlistId " +
            "AND channelKey = :channelKey)",
    )
    abstract suspend fun contains(profileId: String, playlistId: Long, channelKey: String): Boolean

    /** The profiles that hold the favourite, for stamping a change under each of them. */
    @Query("SELECT profileId FROM favourites WHERE playlistId = :playlistId AND channelKey = :channelKey ORDER BY profileId")
    abstract suspend fun profilesHolding(playlistId: Long, channelKey: String): List<String>

    /**
     * The favourite after (direction >= 0) or before [current], wrapping around. When [current] is
     * not a favourite: the first (forward) or last (backward) one. Null when none is visible.
     */
    open suspend fun neighbour(profileId: String, current: ChannelEntity, direction: Int): ChannelEntity? {
        val position = positionOf(profileId, current.playlistId, current.key)
            ?: return if (direction >= 0) firstN(profileId, 1).firstOrNull() else last(profileId)
        return if (direction >= 0) {
            afterN(profileId, position, current.id, 1).firstOrNull() ?: firstN(profileId, 1).firstOrNull()
        } else {
            beforeN(profileId, position, current.id, 1).firstOrNull() ?: last(profileId)
        }
    }

    /**
     * Same contract as [ChannelDao.around]: up to [each] favourites before and after [current],
     * without wrapping, with [current] between them. When [current] is not a favourite:
     * `[current] + the first [each]`.
     */
    open suspend fun around(profileId: String, current: ChannelEntity, each: Int): List<ChannelEntity> {
        require(each >= 0) { "each must be >= 0, got $each" } // LIMIT -1 would load every favourite
        val position = positionOf(profileId, current.playlistId, current.key)
            ?: return listOf(current) + firstN(profileId, each)
        return beforeN(profileId, position, current.id, each).reversed() + current +
            afterN(profileId, position, current.id, each)
    }

    /**
     * Swaps [ref]'s position with the adjacent visible favourite in [direction] (< 0 = earlier).
     * False when [ref] is not a favourite or already first / last (no wrap).
     */
    @Transaction
    open suspend fun move(profileId: String, ref: ChannelRef, direction: Int): Boolean {
        val position = positionOf(profileId, ref.playlistId, ref.key) ?: return false
        val other = (if (direction < 0) visibleBefore(profileId, position) else visibleAfter(profileId, position))
            ?: return false
        setPosition(profileId, ref.playlistId, ref.key, other.position)
        setPosition(profileId, other.playlistId, other.channelKey, position)
        return true
    }

    // --- internals ---

    @Query(
        """INSERT OR IGNORE INTO favourites (playlistId, channelKey, profileId, position, addedAt)
           SELECT :playlistId, :channelKey, :profileId, COALESCE(MAX(position), 0) + 1, :at FROM favourites
           WHERE profileId = :profileId""",
    )
    protected abstract suspend fun insertLast(profileId: String, playlistId: Long, channelKey: String, at: Instant)

    @Query(
        "SELECT position FROM favourites WHERE profileId = :profileId AND playlistId = :playlistId " +
            "AND channelKey = :channelKey",
    )
    protected abstract suspend fun positionOf(profileId: String, playlistId: Long, channelKey: String): Long?

    @Query(
        "UPDATE favourites SET position = :position WHERE profileId = :profileId AND playlistId = :playlistId " +
            "AND channelKey = :channelKey",
    )
    protected abstract suspend fun setPosition(profileId: String, playlistId: Long, channelKey: String, position: Long)

    @Query(
        "SELECT f.* FROM $VISIBLE WHERE f.profileId = :profileId AND f.position < :position " +
            "ORDER BY f.position DESC LIMIT 1",
    )
    protected abstract suspend fun visibleBefore(profileId: String, position: Long): FavouriteEntity?

    @Query(
        "SELECT f.* FROM $VISIBLE WHERE f.profileId = :profileId AND f.position > :position " +
            "ORDER BY f.position LIMIT 1",
    )
    protected abstract suspend fun visibleAfter(profileId: String, position: Long): FavouriteEntity?

    @Query(
        """SELECT c.* FROM $VISIBLE WHERE f.profileId = :profileId
           AND (f.position > :position OR (f.position = :position AND c.id > :id))
           ORDER BY f.position, c.id LIMIT :limit""",
    )
    protected abstract suspend fun afterN(profileId: String, position: Long, id: Long, limit: Int): List<ChannelEntity>

    @Query(
        """SELECT c.* FROM $VISIBLE WHERE f.profileId = :profileId
           AND (f.position < :position OR (f.position = :position AND c.id < :id))
           ORDER BY f.position DESC, c.id DESC LIMIT :limit""",
    )
    protected abstract suspend fun beforeN(profileId: String, position: Long, id: Long, limit: Int): List<ChannelEntity>

    @Query("SELECT c.* FROM $VISIBLE WHERE f.profileId = :profileId ORDER BY f.position, c.id LIMIT :limit")
    protected abstract suspend fun firstN(profileId: String, limit: Int): List<ChannelEntity>

    @Query("SELECT c.* FROM $VISIBLE WHERE f.profileId = :profileId ORDER BY f.position DESC, c.id DESC LIMIT 1")
    protected abstract suspend fun last(profileId: String): ChannelEntity?
}
