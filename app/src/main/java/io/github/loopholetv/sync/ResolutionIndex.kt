package io.github.loopholetv.sync

import io.github.loopholetv.data.db.AppDatabase
import io.github.loopholetv.data.db.ChannelIndexRow
import io.github.loopholetv.data.db.PlaylistEntity
import io.github.loopholetv.data.db.TitleIndexRow
import io.github.loopholetv.record.channelNameKey
import java.util.Locale

/** A local channel, film or show a mark may resolve to. [guideId] is lower case; [year] is a film's or show's. */
class IndexedItem(val playlistId: Long, val key: String, val guideId: String?, val year: Int?) {
    /** Keys are the user's data. */
    override fun toString() = "IndexedItem(playlistId=$playlistId)"
}

/** Normalised title: lower case letters and digits only, so punctuation and spacing never matter. */
fun titleKey(title: String): String = title.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }

/** A mark's guide id as compared: trimmed and lower case, null when blank. */
internal fun normalGuideId(id: String?): String? = id?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }

/**
 * Every local channel, film and show a mark could resolve to, read once: lookups by playlist tag and key, guide
 * id, normalised name and normalised title (with year). Resolving thousands of marks costs one scan of the
 * rows, not a query per mark.
 *
 * Only turned-on playlists that take part in sync (they have a tag) are indexed, in the order given, which is
 * this TV's own order; rows of any other playlist are skipped.
 */
class ResolutionIndex(
    playlists: List<PlaylistEntity>,
    channels: Sequence<ChannelIndexRow>,
    films: Sequence<TitleIndexRow>,
    shows: Sequence<TitleIndexRow>,
) {
    private class Kind {
        val keys = HashMap<Long, HashSet<String>>()
        val byName = HashMap<String, ArrayList<IndexedItem>>()
    }

    private val rank = HashMap<Long, Int>()
    private val tags = HashMap<Long, String>()
    private val playlistsByTag = HashMap<String, ArrayList<Long>>()
    private val everyPlaylistByTag = HashMap<String, ArrayList<Long>>()
    private val channelKind = Kind()
    private val filmKind = Kind()
    private val showKind = Kind()
    private val guides = HashMap<String, ArrayList<IndexedItem>>()

    init {
        for (p in playlists) {
            val own = syncTag(p) ?: continue
            everyPlaylistByTag.getOrPut(own) { ArrayList() }.add(p.id)
            if (!p.enabled) continue
            val tag = own
            rank[p.id] = rank.size
            tags[p.id] = tag
            playlistsByTag.getOrPut(tag) { ArrayList() }.add(p.id)
        }
        for (r in channels) {
            if (r.playlistId !in rank) continue
            val guide = normalGuideId(r.guideId)
            val item = IndexedItem(r.playlistId, r.key, guide, null)
            add(channelKind, channelNameKey(r.name), item)
            if (guide != null) guides.getOrPut(guide) { ArrayList() }.add(item)
        }
        for (r in films) addTitle(filmKind, r)
        for (r in shows) addTitle(showKind, r)
    }

    private fun addTitle(kind: Kind, r: TitleIndexRow) {
        if (r.playlistId !in rank) return
        add(kind, titleKey(r.name), IndexedItem(r.playlistId, r.key, null, r.year))
    }

    private fun add(kind: Kind, nameKey: String, item: IndexedItem) {
        kind.keys.getOrPut(item.playlistId) { HashSet() }.add(item.key)
        if (nameKey.isNotEmpty()) kind.byName.getOrPut(nameKey) { ArrayList() }.add(item)
    }

    private fun of(kind: SyncKind) = when (kind) {
        SyncKind.FAVOURITE -> channelKind
        SyncKind.MY_FILM -> filmKind
        SyncKind.MY_SHOW -> showKind
    }

    /** The playlist's sync tag, null when it is not indexed. */
    fun tagOf(playlistId: Long): String? = tags[playlistId]

    /** Every playlist with this tag, turned on or not: what a lock check needs, since a lock outlives a playlist being off. */
    fun playlistsWithTag(tag: String): List<Long> = everyPlaylistByTag[tag].orEmpty()

    /** Where this TV's own order puts the playlist (0 is first). */
    fun rankOf(playlistId: Long): Int = rank.getValue(playlistId)

    /** The first playlist, in this TV's order, with this tag that holds an item with this key. */
    fun byTagKey(kind: SyncKind, tag: String, key: String): Long? {
        val held = of(kind).keys
        return playlistsByTag[tag]?.firstOrNull { held[it]?.contains(key) == true }
    }

    /** Channels with this guide id (as [normalGuideId] writes it). */
    fun byGuideId(guideId: String): List<IndexedItem> = guides[guideId].orEmpty()

    /** Channels whose [channelNameKey] is [nameKey]. */
    fun byNameKey(nameKey: String): List<IndexedItem> = channelKind.byName[nameKey].orEmpty()

    /** Films or shows (by [kind]) whose [titleKey] is [key]. */
    fun byTitleKey(kind: SyncKind, key: String): List<IndexedItem> {
        require(kind != SyncKind.FAVOURITE) { "Channels have names, not titles" } // not UI text
        return of(kind).byName[key].orEmpty()
    }

    companion object {
        /** Reads the playlists and the rows of the turned-on ones that sync, one query per playlist and kind. */
        suspend fun load(db: AppDatabase): ResolutionIndex {
            val playlists = db.setupDao().playlists()
            val syncing = playlists.filter { it.enabled && syncTag(it) != null }.map { it.id }
            val channels = syncing.map { db.channelDao().channelIndexRows(it) }
            val films = syncing.map { db.vodBrowseDao().filmIndexRows(it) }
            val shows = syncing.map { db.vodBrowseDao().showIndexRows(it) }
            return ResolutionIndex(playlists, channels.asSequence().flatten(), films.asSequence().flatten(), shows.asSequence().flatten())
        }
    }
}
