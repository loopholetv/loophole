package io.github.loopholetv.data.vod

import androidx.room.withTransaction
import io.github.loopholetv.data.db.AppDatabase
import io.github.loopholetv.data.db.ContinueDismissalEntity
import io.github.loopholetv.data.db.KeyRef
import io.github.loopholetv.data.db.MyListEntity
import io.github.loopholetv.data.db.SyncMarkEntity
import io.github.loopholetv.data.profile.ProfileId
import io.github.loopholetv.sync.MarkMerge
import io.github.loopholetv.sync.MarkWriter
import io.github.loopholetv.sync.key
import io.github.loopholetv.sync.titleKind
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import java.time.Instant

/** The most episode-progress rows read to find the most recent shows. */
private const val RECENT_PROGRESS_ROWS = 200

/**
 * One entry of the Continue watching row. [play] is what to open: the film, or a show's target
 * episode. [key] is the film key or the show key.
 */
data class ContinueCard(
    val title: String,
    val playlistId: Long,
    val key: String,
    val logo: String?,
    val caption: String?,
    val fraction: Float?,
    val play: VodRef,
    val startMs: Long,
    /** The quality tag of a matched title, e.g. "4K". */
    val badge: String? = null,
)

/**
 * My list and Continue watching for the Movies and Series screens. Every My list add and remove goes through
 * here, in one transaction with its sync mark ([marks] writes nothing on a TV that is not linked).
 */
class VodLibraryRepository(
    private val db: AppDatabase,
    private val repo: VodRepository,
    private val marks: MarkWriter? = null,
    private val clock: () -> Instant,
) {
    private val dao = db.vodLibraryDao()

    fun continueFilms(profile: ProfileId): Flow<List<ContinueCard>> =
        dao.continueFilms(profile.value, NOT_STARTED_MS, CONTINUE_LIMIT).map { rows ->
            rows.map { row ->
                ContinueCard(
                    title = row.card.name,
                    playlistId = row.card.playlistId,
                    key = row.card.key,
                    logo = row.card.logo,
                    caption = null,
                    fraction = fractionOf(row.positionMs, row.durationMs),
                    play = VodRef(VodKind.MOVIE, row.card.playlistId, row.card.key),
                    startMs = row.positionMs.takeIf { it >= NOT_STARTED_MS } ?: 0L,
                    badge = row.card.badge,
                )
            }
        }

    /**
     * Shows with something to continue, most recently watched first. Each show's episodes and
     * progress are read only while the row still has room, so at most the shown cards and the
     * dropped shows are loaded.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun continueShows(profile: ProfileId): Flow<List<ContinueCard>> =
        combine(
            dao.recentEpisodeProgress(profile.value, RECENT_PROGRESS_ROWS),
            dao.observeDismissals(profile.value, TitleKind.SHOW),
        ) { rows, dismissals ->
            val dismissedAt = dismissals.associate { KeyRef(it.playlistId, it.key) to it.dismissedAt }
            // Rows come most recent first, so the first row of a show is its latest watch.
            rows.distinctBy { KeyRef(it.playlistId, it.showKey) }
                .filter { dismissedAt[KeyRef(it.playlistId, it.showKey)]?.let { at -> at >= it.lastWatchedAt } != true }
        }.mapLatest { shows ->
            val cards = ArrayList<ContinueCard>()
            for (s in shows) {
                if (cards.size >= CONTINUE_LIMIT) break
                showCard(profile, s.playlistId, s.showKey)?.let { cards += it }
            }
            cards
        }

    private suspend fun showCard(profile: ProfileId, playlistId: Long, showKey: String): ContinueCard? {
        val show = db.vodBrowseDao().showCard(playlistId, showKey) ?: return null
        val progress = db.vodProgressDao().observeForShow(profile.value, VodKind.EPISODE, playlistId, showKey).first()
            .associateBy { it.key }
        val views = repo.episodesOnce(playlistId, showKey)
            .map { EpisodeView(it.key, it.season, it.episode, it.name, progress[it.key]) }
        val target = continueRowTarget(views) ?: return null
        val p = progress[target.key]
        return ContinueCard(
            title = show.name,
            playlistId = playlistId,
            key = showKey,
            logo = show.logo,
            caption = if (target.season != null && target.episode != null) "S${target.season} E${target.episode}" else target.name,
            fraction = p?.let { fractionOf(it.positionMs, it.durationMs) },
            play = VodRef(VodKind.EPISODE, playlistId, target.key),
            startMs = resumeFrom(p) ?: 0L,
            badge = show.badge,
        )
    }

    fun myListFilms(profile: ProfileId): Flow<List<FilmCard>> = dao.myListFilms(profile.value)

    fun myListShows(profile: ProfileId): Flow<List<ShowCard>> = dao.myListShows(profile.value)

    fun inMyList(profile: ProfileId, kind: TitleKind, playlistId: Long, key: String): Flow<Boolean> =
        dao.observeInList(profile.value, kind, playlistId, key)

    fun myListKeys(profile: ProfileId, kind: TitleKind): Flow<Set<KeyRef>> =
        dao.observeListKeys(profile.value, kind).map { it.toSet() }

    /** Adds or removes a title for [profile]; the change is stamped for sync under [profile]. */
    suspend fun setInMyList(profile: ProfileId, kind: TitleKind, playlistId: Long, key: String, inList: Boolean) =
        db.withTransaction {
            if (inList) {
                dao.add(MyListEntity(profile.value, kind, playlistId, key, clock()))
            } else {
                dao.remove(profile.value, kind, playlistId, key)
            }
            marks?.stampMyList(profile, kind, playlistId, key, present = inList)
        }

    /**
     * Stores a mark that came from another TV, with its own stamp (never stamped again here), and applies it in
     * the same transaction: a present mark adds the film or show to My list, a removal deletes it. [target] is the
     * local title it resolved to, null when it matched none (the mark then waits to be retried). [writeRow] false
     * stores the mark without touching the row. Silent, and nothing is sent on from here. False when the mark was
     * dropped (older than the stored one, or not admissible at [nowMs]).
     */
    suspend fun applyRemote(mark: SyncMarkEntity, target: KeyRef?, writeRow: Boolean, nowMs: Long, alias: SyncMarkEntity? = null): Boolean = db.withTransaction {
        if (!db.syncMarkDao().putIfNewer(mark.copy(unresolved = target == null), nowMs)) return@withTransaction false
        if (target != null && writeRow) {
            writeMarked(mark, target)
            alias?.let { db.syncMarkDao().putIfNewer(it, nowMs) }
        }
        true
    }

    /**
     * Applies a stored mark that was waiting for a local title and now resolves to [target]. False when the mark
     * was replaced meanwhile (the newer one is what counts) or already applied.
     */
    suspend fun applyWaiting(mark: SyncMarkEntity, target: KeyRef, writeRow: Boolean, nowMs: Long, alias: SyncMarkEntity? = null): Boolean = db.withTransaction {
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

    /** An entry already on My list is left alone, so it keeps its place. */
    private suspend fun writeMarked(mark: SyncMarkEntity, target: KeyRef) {
        val kind = mark.kind.titleKind()
        val profile = mark.profileId
        if (!mark.present) {
            dao.remove(profile, kind, target.playlistId, target.key)
        } else if (!dao.isInList(profile, kind, target.playlistId, target.key)) {
            dao.add(MyListEntity(profile, kind, target.playlistId, target.key, clock()))
        }
    }

    suspend fun dismissContinue(profile: ProfileId, kind: TitleKind, playlistId: Long, key: String) {
        dao.dismiss(ContinueDismissalEntity(profile.value, kind, playlistId, key, clock()))
    }

    private fun fractionOf(positionMs: Long, durationMs: Long?): Float? =
        if (durationMs != null && durationMs > 0 && positionMs > 0) positionMs.toFloat() / durationMs else null
}
