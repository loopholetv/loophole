package io.github.loopholetv.sync

import io.github.loopholetv.data.profile.ProfileId

/**
 * One profile as a linked TV tells it: the whole record, stamped with when and by which TV it last changed.
 * A deleted record is a tombstone; [into] names the profile a merged one was folded into. The name is the user's
 * data, so [toString] shows the flags only.
 */
data class ProfileRecord(
    val id: ProfileId,
    val name: String?,
    val colour: Int,
    val kids: Boolean,
    val deleted: Boolean,
    val into: ProfileId?,
    val stamp: Long,
    val node: String,
) {
    override fun toString() = "ProfileRecord(kids=$kids, deleted=$deleted)"
}
