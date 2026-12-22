package io.github.loopholetv.sync

import io.github.loopholetv.data.db.ProfileDao

/** Where a mark for a profile goes on this TV. Ids are private, so none is shown. */
sealed interface ProfileTarget {
    /** The profile exists here. */
    data class Live(val id: String) : ProfileTarget {
        override fun toString() = "Live" // not UI text
    }

    /** The profile was merged into [winner]: the mark applies there, under its own stamp. */
    data class Redirect(val winner: String) : ProfileTarget {
        override fun toString() = "Redirect" // not UI text
    }

    /** The profile was deleted, or is not known here: the mark is dropped. */
    data object Dropped : ProfileTarget
}

/** Decides what an incoming mark's profile means on this TV. */
fun interface ProfileResolver {
    suspend fun resolve(profileId: String): ProfileTarget
}

/** [ProfileResolver] over the `profiles` table: live rows are live, merged losers lead to their winner, anything else is dropped. */
class DbProfileResolver(private val profiles: ProfileDao) : ProfileResolver {
    override suspend fun resolve(profileId: String): ProfileTarget {
        var row = profiles.get(profileId) ?: return ProfileTarget.Dropped
        if (!row.deleted) return ProfileTarget.Live(row.id)
        // A winner may itself have been merged later: follow the chain, but never loop.
        repeat(MAX_HOPS) {
            val next = row.mergedInto ?: return ProfileTarget.Dropped
            row = profiles.get(next) ?: return ProfileTarget.Dropped
            if (!row.deleted) return ProfileTarget.Redirect(row.id)
        }
        return ProfileTarget.Dropped
    }

    private companion object {
        const val MAX_HOPS = 8
    }
}
