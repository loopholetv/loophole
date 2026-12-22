package io.github.loopholetv.data.repo

import io.github.loopholetv.data.db.AppDatabase
import io.github.loopholetv.data.db.ChannelEntity
import io.github.loopholetv.data.db.ref
import io.github.loopholetv.data.profile.ProfileId
import kotlinx.coroutines.flow.Flow
import java.time.Instant

/** How many recently watched channels are kept. */
const val HISTORY_SIZE = 30

/** Each profile's recently watched channels, newest first, kept by (playlistId, key) across refreshes. */
class HistoryRepository(db: AppDatabase, private val clock: () -> Instant = Instant::now) {
    private val dao = db.historyDao()

    suspend fun record(profile: ProfileId, c: ChannelEntity) = dao.record(profile.value, c.ref, clock(), HISTORY_SIZE)

    fun recent(profile: ProfileId, limit: Int = HISTORY_SIZE): Flow<List<ChannelEntity>> =
        dao.recent(profile.value, limit)

    /** The most recently watched channel of [profile] still present (null when none). */
    suspend fun latest(profile: ProfileId): ChannelEntity? = dao.latest(profile.value)
}
