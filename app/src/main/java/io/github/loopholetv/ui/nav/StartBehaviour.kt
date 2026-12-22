package io.github.loopholetv.ui.nav

import io.github.loopholetv.data.db.ChannelEntity
import io.github.loopholetv.AppContainer
import io.github.loopholetv.data.db.ChannelScope
import io.github.loopholetv.data.db.channelScopeFromArg
import io.github.loopholetv.data.db.isChannelLocked
import io.github.loopholetv.data.profile.ProfileId

/** Channel (and zapping scope) to open full screen at app start. */
data class StartPlayback(val channelId: Long, val scope: ChannelScope)

/**
 * Null when the setting is off or there is no (surviving, visible) history; otherwise the
 * latest channel in the remembered scope, or in All channels when that scope no longer contains it.
 * [resolveScope] turns a saved scope into a usable one first (a legacy `"g:<title>"` group is
 * found by title), since `contains` is false for an unresolved group. A channel that [isLocked] (and
 * the PIN is not entered) opens the guide too.
 */
suspend fun resolveStartPlayback(
    enabled: Boolean,
    latest: suspend () -> ChannelEntity?,
    lastScope: ChannelScope,
    contains: suspend (ChannelEntity, ChannelScope) -> Boolean,
    resolveScope: suspend (ChannelScope) -> ChannelScope = { it },
    isLocked: suspend (ChannelEntity) -> Boolean = { false },
): StartPlayback? {
    if (!enabled) return null
    val channel = latest() ?: return null
    // A locked channel is as good as gone: the guide opens instead.
    if (isLocked(channel)) return null
    val resolved = resolveScope(lastScope)
    val scope = if (contains(channel, resolved)) resolved else ChannelScope.All
    return StartPlayback(channel.id, scope)
}

/**
 * [resolveStartPlayback] for one profile: the latest channel is that profile's history and the scope check
 * names it too. The caller picks the profile once, so a start never mixes two profiles' lists.
 */
suspend fun resolveStart(
    profile: ProfileId,
    enabled: Boolean,
    latest: suspend (ProfileId) -> ChannelEntity?,
    lastScope: ChannelScope,
    contains: suspend (ProfileId, ChannelEntity, ChannelScope) -> Boolean,
    resolveScope: suspend (ChannelScope) -> ChannelScope = { it },
    isLocked: suspend (ChannelEntity) -> Boolean = { false },
): StartPlayback? = resolveStartPlayback(
    enabled, { latest(profile) }, lastScope, { ch, sc -> contains(profile, ch, sc) }, resolveScope, isLocked,
)

/**
 * Whether the app opens on "Who's watching?": on a fresh start (not a recreated activity) with two or more live
 * profiles, or with Kids left without the PIN, even when one profile is all that is left (a restart never gets
 * anybody out of Kids). With one profile and no such exit nothing changes from the app without profiles.
 */
fun showsProfilePicker(fresh: Boolean, liveProfiles: Int, kidsAtExit: Boolean = false): Boolean =
    fresh && (liveProfiles >= 2 || kidsAtExit)

/**
 * The start channel of [profile] for this app start: the latest channel of that profile's history in the
 * remembered scope, when "start on the last channel" is on and the channel is not locked.
 */
suspend fun resolveStartFor(c: AppContainer, profile: ProfileId): StartPlayback? {
    val s = c.settingsStore.current()
    return resolveStart(
        profile,
        s.lastChannelOnStart, c.history::latest, channelScopeFromArg(s.lastGuideScope),
        c.scopedChannels::contains,
        c.scopedChannels::resolve,
        isLocked = { ch -> !c.parentalLock.isUnlocked && c.db.lockDao().isChannelLocked(ch.playlistId, ch.key) },
    )
}

/**
 * The start channel, used at most once: the first [take] empties it whatever the route. Taken
 * when the guide first composes; if the no-playlist fallback has already left the guide it is
 * dropped, so a playlist added later can never open a stale channel. When a profile has to be
 * chosen first the slot starts empty and the choice [fill]s it, once.
 */
class StartSlot(initial: StartPlayback?) {
    private var pending: StartPlayback? = initial
    private var filled = false

    /** Sets the channel to start on after a profile was chosen; only the first call counts. */
    fun fill(playback: StartPlayback?) {
        if (filled) return
        filled = true
        pending = playback
    }

    fun take(currentRoute: String?): StartPlayback? {
        val p = pending
        pending = null
        return p?.takeIf { currentRoute == Routes.GUIDE }
    }
}
