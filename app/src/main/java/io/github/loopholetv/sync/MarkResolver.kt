package io.github.loopholetv.sync

import io.github.loopholetv.data.db.SyncMarkEntity
import io.github.loopholetv.record.channelNameKey

/** What a mark from another TV means here. */
sealed interface Resolution {
    /** The one local channel, film or show it is about. */
    data class Item(val playlistId: Long, val key: String) : Resolution {
        /** Keys are the user's data. */
        override fun toString() = "Item(playlistId=$playlistId)"
    }

    /** Nothing here matches. */
    data object NoMatch : Resolution

    /** Several items of one playlist match, so none is taken. */
    data object Ambiguous : Resolution
}

/**
 * Finds the local item a mark is about, only when exactly one candidate fits:
 * 1. a turned-on playlist with the mark's tag that holds the mark's key;
 * 2. otherwise, for a channel, its guide id and then its exact normalised name, under the same-channel rule
 *    (two guide ids that differ are never one channel; names count only when a side has no guide id); for a
 *    film or show, the exact normalised title, and the year when both sides have one.
 * With several playlists the first (in this TV's order) that has any candidate decides; several candidates in
 * that playlist give [Resolution.Ambiguous]. Nothing looser is ever tried.
 */
class MarkResolver {
    fun resolve(mark: SyncMarkEntity, index: ResolutionIndex): Resolution {
        index.byTagKey(mark.kind, mark.tag, mark.itemKey)?.let { return Resolution.Item(it, mark.itemKey) }
        return if (mark.kind == SyncKind.FAVOURITE) channel(mark, index) else title(mark, index)
    }

    /**
     * Every local item the mark could be about, found as [resolve] finds it but without choosing: the item it names
     * itself, or all the name, guide id or title matches in every playlist. For checks that must hold whichever
     * candidate turned out to be meant, such as a lock.
     */
    fun candidates(mark: SyncMarkEntity, index: ResolutionIndex): List<Resolution.Item> {
        index.byTagKey(mark.kind, mark.tag, mark.itemKey)?.let { return listOf(Resolution.Item(it, mark.itemKey)) }
        val found = if (mark.kind == SyncKind.FAVOURITE) channelCandidates(mark, index) else titleCandidates(mark, index)
        return found.map { Resolution.Item(it.playlistId, it.key) }
    }

    private fun channel(mark: SyncMarkEntity, index: ResolutionIndex): Resolution = pick(channelCandidates(mark, index), index)

    private fun title(mark: SyncMarkEntity, index: ResolutionIndex): Resolution = pick(titleCandidates(mark, index), index)

    private fun channelCandidates(mark: SyncMarkEntity, index: ResolutionIndex): List<IndexedItem> {
        val guide = normalGuideId(mark.guideId)
        if (guide != null) {
            val byGuide = index.byGuideId(guide)
            if (byGuide.isNotEmpty()) return byGuide
        }
        val nameKey = mark.name?.let(::channelNameKey)?.takeIf { it.isNotEmpty() } ?: return emptyList()
        return index.byNameKey(nameKey).filter { guide == null || it.guideId == null || it.guideId == guide }
    }

    private fun titleCandidates(mark: SyncMarkEntity, index: ResolutionIndex): List<IndexedItem> {
        val key = mark.name?.let(::titleKey)?.takeIf { it.isNotEmpty() } ?: return emptyList()
        val year = mark.year
        return index.byTitleKey(mark.kind, key).filter { year == null || it.year == null || it.year == year }
    }

    private fun pick(candidates: List<IndexedItem>, index: ResolutionIndex): Resolution {
        if (candidates.isEmpty()) return Resolution.NoMatch
        val first = candidates.minOf { index.rankOf(it.playlistId) }
        val inFirst = candidates.filter { index.rankOf(it.playlistId) == first }
        return if (inFirst.size == 1) Resolution.Item(inFirst[0].playlistId, inFirst[0].key) else Resolution.Ambiguous
    }
}
