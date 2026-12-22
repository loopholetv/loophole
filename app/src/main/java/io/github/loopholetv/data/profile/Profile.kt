package io.github.loopholetv.data.profile

import io.github.loopholetv.data.db.ProfileEntity

/**
 * A live profile. A null [name] is the original profile before it was renamed; the screens show a text from
 * resources for it. The name is the user's data, so [toString] leaves it out.
 */
data class Profile(
    val id: ProfileId,
    val name: String?,
    val colour: Int,
    val kids: Boolean,
    /** Wall-clock milliseconds when it was made (0 for the original); orders the lists. */
    val createdAt: Long,
) {
    override fun toString() = "Profile(kids=$kids)"
}

/** The live profile this row describes, or null for a tombstone or a row whose id is not valid. */
internal fun ProfileEntity.toProfile(): Profile? {
    if (deleted) return null
    val profileId = ProfileId.parse(id) ?: return null
    return Profile(profileId, name, colour, kids, createdAt)
}

/**
 * Whether the active profile is a Kids profile right now: its flag, but only with a PIN on this TV (without one
 * there is nothing to hide and nothing to ask for), and the original is never Kids while every live profile is Kids.
 */
fun effectiveKids(profiles: List<ProfileEntity>, activeId: ProfileId, hasPin: Boolean): Boolean {
    if (!hasPin) return false
    val live = profiles.filter { !it.deleted }
    val active = live.firstOrNull { it.id == activeId.value } ?: return false
    if (!active.kids) return false
    if (activeId == ProfileId.MAIN && live.none { !it.kids }) return false
    return true
}
