package io.github.loopholetv.sync

import androidx.room.InvalidationTracker
import androidx.room.withTransaction
import io.github.loopholetv.data.db.AppDatabase
import io.github.loopholetv.data.db.ChannelEntity
import io.github.loopholetv.data.db.SyncMarkEntity
import io.github.loopholetv.data.profile.ProfileId
import io.github.loopholetv.data.vod.TitleKind

/** What another TV can use to find the same item when its keys differ. */
data class MarkHints(
    val name: String? = null,
    val group: String? = null,
    val guideId: String? = null,
    val year: Int? = null,
)

/** One mark to write for [profile]: [tag] is null for an item of a playlist that never syncs, which is skipped. */
data class MarkInput(
    val kind: SyncKind,
    val profile: ProfileId,
    val tag: String?,
    val key: String,
    val present: Boolean,
    val hints: MarkHints = MarkHints(),
)

/**
 * Writes the sync mark that goes with a favourite or My list change. Callers run it inside the same Room
 * transaction as the row change, so a row and its mark are stored together or not at all. Marks are written
 * whether or not this TV is linked, so what is stored always agrees with what other TVs are later told. [ready]
 * waits until this TV's id is known. Every mark takes its stamp from [clock].
 */
class MarkWriter(
    private val db: AppDatabase,
    private val clock: SyncClock,
    private val ready: suspend () -> Unit = {},
    /** Called once the transaction that stored a mark has committed: it must only note that there is news. */
    private val onStamp: () -> Unit = {},
) {
    // A mark is stored inside its caller's transaction; the news goes out only once that transaction has committed,
    // which is when the committed table holds a local mark above the last one announced.
    private val announcer = StampAnnouncer(maxLocalSeq = ::committedLocalSeq, fire = onStamp)

    init {
        db.invalidationTracker.addObserver(object : InvalidationTracker.Observer("sync_marks") {
            override fun onInvalidated(tables: Set<String>) = announcer.invalidated()
        })
    }

    /** The highest arrival number among the marks this TV made, as the database holds it now. */
    private fun committedLocalSeq(): Long? =
        db.openHelper.readableDatabase.query("SELECT MAX(seq) FROM sync_marks WHERE stampNode = ?", arrayOf(clock.node())).use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
        }

    /** The sync tag of [playlistId], or null when it has none (a local file, or no such playlist). */
    suspend fun tagOf(playlistId: Long): String? = db.playlistDao().byId(playlistId)?.let(::syncTag)

    suspend fun stampFavourite(profile: ProfileId, c: ChannelEntity, tag: String?, present: Boolean) {
        if (tag == null) return
        put(MarkInput(SyncKind.FAVOURITE, profile, tag, c.key, present, MarkHints(c.name, c.groupTitle, c.tvgId)))
    }

    /** [hints] are read from the film or show row when left null. */
    suspend fun stampMyList(profile: ProfileId, kind: TitleKind, playlistId: Long, key: String, hints: MarkHints? = null, present: Boolean) {
        val tag = tagOf(playlistId) ?: return
        put(MarkInput(kind.syncKind(), profile, tag, key, present, hints ?: myListHints(kind, playlistId, key)))
    }

    /** Marks items an import added, stamped now. Items without a tag are skipped. */
    suspend fun stampAdded(items: List<MarkInput>) {
        for (i in items) if (i.tag != null) put(i)
    }

    /**
     * A favourite moved to [key] by a re-key: every profile that holds it gets a present mark of its own; the old
     * key's marks are left alone.
     */
    suspend fun stampMovedFavourite(playlistId: Long, key: String) {
        val holders = db.favouriteDao().profilesHolding(playlistId, key).mapNotNull(ProfileId::parse)
        if (holders.isEmpty()) return
        val tag = tagOf(playlistId) ?: return
        val hints = db.channelDao().byKey(playlistId, key)?.let { MarkHints(it.name, it.groupTitle, it.tvgId) } ?: MarkHints()
        for (profile in holders) put(MarkInput(SyncKind.FAVOURITE, profile, tag, key, true, hints))
    }

    /** A film's My list entry moved to [key] by a re-key, as [stampMovedFavourite]. */
    suspend fun stampMovedFilm(playlistId: Long, key: String) {
        val holders = db.vodLibraryDao().profilesHoldingTitle(TitleKind.FILM, playlistId, key).mapNotNull(ProfileId::parse)
        if (holders.isEmpty()) return
        val tag = tagOf(playlistId) ?: return
        val hints = myListHints(TitleKind.FILM, playlistId, key)
        for (profile in holders) put(MarkInput(SyncKind.MY_FILM, profile, tag, key, true, hints))
    }

    /**
     * Brings the marks in line with the rows, at start and when this TV joins a group. For every favourite and My
     * list entry of every profile whose playlist has a tag:
     * - no mark: a present mark stamped with the entry's own added time, so an older mark from another TV still
     *   decides;
     * - a removal mark made by this TV while the row is live (a write that never completed): a fresh present mark;
     * - a present mark without hints: the hints are filled in, stamp and arrival order untouched.
     * A mark whose row is absent is left as it is: the row may belong to a playlist this TV does not have.
     */
    suspend fun backfill() = reconcileAll(fresh = false)

    /**
     * Prepares the marks for this TV entering a group, so that linking removes nothing: every removal mark is forgotten
     * (its only audience is the members of a group this TV is leaving or never had), every present mark is stamped
     * again, and every favourite and My list entry without a mark gets a fresh present one. After the first exchange
     * each item present on either TV is present on both. Removals made after this still travel.
     */
    suspend fun enterGroup() {
        ready()
        db.withTransaction {
            val dao = db.syncMarkDao()
            dao.deleteRemovals()
            for (m in dao.presentMarks()) {
                val s = clock.next()
                dao.put(m.copy(stamp = s.value, stampNode = s.node))
            }
            reconcileAll(fresh = true)
        }
    }

    private suspend fun reconcileAll(fresh: Boolean) {
        ready()
        db.withTransaction {
            val tags = db.setupDao().playlists().mapNotNull { p -> syncTag(p)?.let { p.id to it } }.toMap()
            for (f in db.setupDao().favourites()) {
                val tag = tags[f.playlistId] ?: continue
                val profile = ProfileId.parse(f.profileId) ?: continue
                val hints = db.channelDao().byKey(f.playlistId, f.channelKey)
                    ?.let { MarkHints(it.name, it.groupTitle, it.tvgId) } ?: MarkHints()
                reconcile(MarkInput(SyncKind.FAVOURITE, profile, tag, f.channelKey, true, hints), f.addedAt.toEpochMilli(), fresh)
            }
            for (row in db.vodLibraryDao().allMyListRows()) {
                val tag = tags[row.playlistId] ?: continue
                val profile = ProfileId.parse(row.profileId) ?: continue
                val hints = myListHints(row.kind, row.playlistId, row.key)
                reconcile(MarkInput(row.kind.syncKind(), profile, tag, row.key, true, hints), row.addedAt.toEpochMilli(), fresh)
            }
        }
    }

    private suspend fun reconcile(i: MarkInput, addedAtMs: Long, fresh: Boolean) {
        val dao = db.syncMarkDao()
        val tag = i.tag!!
        val key = MarkKey(i.kind, i.profile.value, tag, i.key)
        val existing = dao.get(key)
        when {
            existing == null -> {
                val nowMs = System.currentTimeMillis()
                if (!fresh && addedAtMs in 1..(nowMs + MAX_SKEW_MS)) {
                    dao.put(entity(i, addedAtMs shl STAMP_SHIFT, clock.node()))
                } else {
                    put(i)
                }
            }
            !existing.present && existing.stampNode == clock.node() -> put(i)
            existing.present -> dao.fillHints(key, i.hints.name, i.hints.group, i.hints.guideId, i.hints.year)
        }
    }

    private suspend fun put(i: MarkInput) {
        ready()
        val s = clock.next()
        db.syncMarkDao().put(entity(i, s.value, s.node))
    }

    private fun entity(i: MarkInput, stamp: Long, node: String) = SyncMarkEntity(
        kind = i.kind, profileId = i.profile.value, tag = i.tag!!, itemKey = i.key, present = i.present, stamp = stamp, stampNode = node,
        name = i.hints.name, group = i.hints.group, guideId = i.hints.guideId, year = i.hints.year,
    )

    /** Plain row reads: a hidden or locked item still gets its hints here; what is sent is filtered elsewhere. */
    private suspend fun myListHints(kind: TitleKind, playlistId: Long, key: String): MarkHints = when (kind) {
        TitleKind.FILM -> db.vodBrowseDao().filmRow(playlistId, key)
            ?.let { MarkHints(it.name, it.category, it.tvgId, it.providerYear) }
        TitleKind.SHOW -> db.vodBrowseDao().showRow(playlistId, key)
            ?.let { MarkHints(it.name, it.groupTitle, it.tvgId, it.year) }
    } ?: MarkHints()
}

private const val STAMP_SHIFT = 16

/** My list's two kinds are separate sync kinds. */
fun TitleKind.syncKind(): SyncKind = when (this) {
    TitleKind.FILM -> SyncKind.MY_FILM
    TitleKind.SHOW -> SyncKind.MY_SHOW
}

/** The kind of title a My list mark is about; a favourite mark is about a channel, not a title. */
fun SyncKind.titleKind(): TitleKind = when (this) {
    SyncKind.MY_FILM -> TitleKind.FILM
    SyncKind.MY_SHOW -> TitleKind.SHOW
    SyncKind.FAVOURITE -> throw IllegalArgumentException("A favourite is not a title") // not UI text
}
