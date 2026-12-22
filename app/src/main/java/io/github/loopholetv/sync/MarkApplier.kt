package io.github.loopholetv.sync

import androidx.room.withTransaction
import io.github.loopholetv.data.db.AppDatabase
import io.github.loopholetv.data.db.ChannelRef
import io.github.loopholetv.data.db.KeyRef
import io.github.loopholetv.data.db.SyncMarkEntity
import io.github.loopholetv.data.repo.FavouritesRepository
import io.github.loopholetv.data.vod.VodLibraryRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * What [MarkApplier.apply] did with a batch of marks: [applied] were stored and matched a local item,
 * [unresolved] were stored and wait for one, [ignored] were dropped (older than what is held, or not admissible).
 */
data class ApplyResult(val applied: Int, val unresolved: Int, val ignored: Int)

/**
 * Applies marks that came from other TVs to this TV's favourites and My list. A mark is stored with the stamp and
 * TV it arrived with (never stamped again, never sent on from here) and applied to the one local item it resolves
 * to, through the repositories' own write path, in the same transaction. The row is written for the profile the
 * mark names, never for the one being watched: a mark for a deleted or unknown profile is dropped, and one for a
 * profile that was merged into another goes to the winner under its own stamp. Nothing is shown: the applier knows no
 * screen. A mark that matches nothing is kept and tried again by [retryUnresolved].
 *
 * Marks go in batches of [BATCH] per transaction, over one index of the local items.
 */
class MarkApplier(
    private val db: AppDatabase,
    private val resolver: MarkResolver,
    private val favourites: FavouritesRepository,
    private val library: VodLibraryRepository,
    private val profiles: ProfileResolver = DbProfileResolver(db.profileDao()),
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    /** Applying and retrying never overlap. */
    private val lock = Mutex()

    suspend fun apply(marks: List<SyncMarkEntity>): ApplyResult = lock.withLock {
        if (marks.isEmpty()) return@withLock ApplyResult(0, 0, 0)
        withContext(Dispatchers.Default) { applyBatches(marks) }
    }

    private suspend fun applyBatches(marks: List<SyncMarkEntity>): ApplyResult {
        val index = ResolutionIndex.load(db)
        var applied = 0
        var unresolved = 0
        var ignored = 0
        for (batch in marks.chunked(BATCH)) {
            val now = nowMs()
            db.withTransaction {
                val known = HashMap<String, ProfileTarget>()
                for (incoming in batch) {
                    val mark = when (val target = known.getOrPut(incoming.profileId) { profiles.resolve(incoming.profileId) }) {
                        is ProfileTarget.Live -> incoming
                        is ProfileTarget.Redirect -> incoming.copy(profileId = target.winner)
                        ProfileTarget.Dropped -> {
                            ignored++
                            continue
                        }
                    }
                    val item = resolver.resolve(mark, index) as? Resolution.Item
                    val stored = store(mark, item, index, now)
                    when {
                        !stored -> ignored++
                        item == null -> unresolved++
                        else -> applied++
                    }
                }
            }
        }
        return ApplyResult(applied, unresolved, ignored)
    }

    /**
     * Tries every stored mark that matched nothing, after a playlist was updated or added; those that now
     * resolve are applied. Returns how many were. Cheap when nothing waits.
     */
    suspend fun retryUnresolved(): Int = lock.withLock { withContext(Dispatchers.Default) { retryWaiting() } }

    private suspend fun retryWaiting(): Int {
        var after = 0L
        var settled = 0
        var index: ResolutionIndex? = null
        while (true) {
            val page = db.syncMarkDao().unresolvedAfter(after, BATCH)
            if (page.isEmpty()) break
            if (index == null && db.setupDao().playlists().none { it.enabled && syncTag(it) != null }) return 0
            val local = index ?: ResolutionIndex.load(db).also { index = it }
            val now = nowMs()
            db.withTransaction {
                val known = HashMap<String, ProfileTarget>()
                for (mark in page) {
                    // Only a profile that still exists here gets its row; a merged or deleted one is the profiles' own upkeep.
                    if (known.getOrPut(mark.profileId) { profiles.resolve(mark.profileId) } !is ProfileTarget.Live) continue
                    val item = resolver.resolve(mark, local) as? Resolution.Item ?: continue
                    if (settle(mark, item, local, now)) settled++
                }
            }
            after = page.last().seq
        }
        return settled
    }

    private suspend fun store(mark: SyncMarkEntity, item: Resolution.Item?, index: ResolutionIndex, now: Long): Boolean {
        val write = item == null || !newerLocalMark(mark, item, index)
        val alias = item?.let { aliasFor(mark, it, index) }
        return if (mark.kind == SyncKind.FAVOURITE) {
            favourites.applyRemote(mark, item?.let { ChannelRef(it.playlistId, it.key) }, write, now, alias)
        } else {
            library.applyRemote(mark, item?.let { KeyRef(it.playlistId, it.key) }, write, now, alias)
        }
    }

    private suspend fun settle(mark: SyncMarkEntity, item: Resolution.Item, index: ResolutionIndex, now: Long): Boolean {
        val write = !newerLocalMark(mark, item, index)
        return if (mark.kind == SyncKind.FAVOURITE) {
            favourites.applyWaiting(mark, ChannelRef(item.playlistId, item.key), write, now, aliasFor(mark, item, index))
        } else {
            library.applyWaiting(mark, KeyRef(item.playlistId, item.key), write, now, aliasFor(mark, item, index))
        }
    }

    /**
     * The same fact under this TV's own tag and key, for an item found by name or title: stored with the mark's
     * stamp and TV, so the row just written is accounted for and the start-up reconcile never stamps it as this
     * TV's own change. Null when the mark names the item itself.
     */
    private fun aliasFor(mark: SyncMarkEntity, item: Resolution.Item, index: ResolutionIndex): SyncMarkEntity? {
        val tag = index.tagOf(item.playlistId) ?: return null
        if (tag == mark.tag && item.key == mark.itemKey) return null
        return mark.copy(tag = tag, itemKey = item.key, unresolved = false, seq = 0)
    }

    /**
     * Whether this TV already holds a later mark of its own for the item [mark] resolved to by name or title, so
     * an older fact from another TV does not undo it. A mark that names the item itself is decided by the merge.
     */
    private suspend fun newerLocalMark(mark: SyncMarkEntity, item: Resolution.Item, index: ResolutionIndex): Boolean {
        val tag = index.tagOf(item.playlistId) ?: return false
        if (tag == mark.tag && item.key == mark.itemKey) return false
        val own = db.syncMarkDao().get(MarkKey(mark.kind, mark.profileId, tag, item.key)) ?: return false
        return MarkMerge.compare(own, mark) > 0
    }

    private companion object {
        const val BATCH = 500
    }
}
