package io.github.loopholetv.sync

import io.github.loopholetv.data.db.SyncMarkEntity

/**
 * What a sync mark is about and for whom: the kind, the profile it belongs to, the playlist's tag and the item's
 * key. Two marks with the same item but a different profile are different marks. Tags and keys are the user's
 * data and the profile is a private choice, so only the kind is shown.
 */
data class MarkKey(val kind: SyncKind, val profileId: String, val tag: String, val itemKey: String) {
    override fun toString() = "MarkKey(kind=$kind)" // not UI text
}

/** The identity of this mark. */
fun SyncMarkEntity.key(): MarkKey = MarkKey(kind, profileId, tag, itemKey)
