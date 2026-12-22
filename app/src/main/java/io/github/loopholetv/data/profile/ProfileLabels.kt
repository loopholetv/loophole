package io.github.loopholetv.data.profile

/** What profiles are called on screen, worked out from the profiles alone. */
object ProfileLabels {
    /** What an unnamed original answers to when there is no localised label to compare with. */
    private const val ORIGINAL_FALLBACK = "main"

    /**
     * Which live profiles share their name, compared as [ProfileName.normalise] does, with another live profile.
     * Profiles with different Kids flags are never merged, so two can end up with one name; the one made later
     * (by [Profile.createdAt], then by id) is flagged, and the screens show it as "name (2)" on this TV. Nothing is
     * stored: the flag is worked out again from the list. [originalLabel] is what an unnamed original is called.
     */
    fun withDuplicateSuffix(profiles: List<Profile>, originalLabel: String = ORIGINAL_FALLBACK): Map<ProfileId, Boolean> {
        val ordered = profiles.sortedWith(compareBy<Profile> { it.createdAt }.thenBy { it.id.value })
        val seen = HashSet<String>()
        val flags = LinkedHashMap<ProfileId, Boolean>()
        for (p in ordered) {
            flags[p.id] = !seen.add(ProfileName.normalise(p.name ?: originalLabel))
        }
        return profiles.associate { it.id to flags.getValue(it.id) }
    }
}
