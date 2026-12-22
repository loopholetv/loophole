package io.github.loopholetv.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import io.github.loopholetv.sync.SyncKind

/**
 * Whether one item is present or removed for one profile, with the stamp of the change and the TV that made it.
 * Keyed by the profile, the playlist's identity tag and the item's key, not by local ids, so it means the same on every TV. No foreign
 * key: a mark outlives its row. The hints help another TV find the same item when its keys differ.
 *
 * [seq] is local: it grows on every insert or winning update on this TV and is never sent. Peers keep a
 * per-peer cursor over it, so a mark relayed from a third TV with an older stamp is still sent on.
 */
@Entity(
    tableName = "sync_marks",
    primaryKeys = ["kind", "profileId", "tag", "itemKey"],
    indices = [Index("stamp"), Index("seq")],
)
data class SyncMarkEntity(
    val kind: SyncKind,
    /** The profile the item is marked for; a mark from a TV that sends none is for the original profile, `main`. */
    val profileId: String,
    val tag: String,
    val itemKey: String,
    val present: Boolean,
    val stamp: Long,
    val stampNode: String,
    val name: String? = null,
    val group: String? = null,
    val guideId: String? = null,
    val year: Int? = null,
    val seq: Long = 0,
    /** Set on a mark from another TV that matched no local item yet: it is tried again after each playlist update. */
    @ColumnInfo(defaultValue = "0") val unresolved: Boolean = false,
) {
    /** Keys, tags, names and profiles are the user's data: only the kind and the state are shown. */
    override fun toString() = "SyncMarkEntity(kind=$kind, present=$present)"
}
