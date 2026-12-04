package io.github.loopholetv.player

import io.github.loopholetv.R
import io.github.loopholetv.data.catchup.catchup
import io.github.loopholetv.data.db.ChannelEntity
import io.github.loopholetv.data.settings.PlaybackSettings
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.player.catchup.PlayMode

/**
 * Whether [channel] is kept on disk for pausing: Pause live TV is on, the channel plays live without
 * catch-up (which has its own way back in time), full screen (not the guide's preview), this TV is not
 * casting it, and nothing else (a film, a replay, another TV's cast) plays. When false the player works
 * the way it does without the feature, and nothing of the buffer is touched.
 */
fun pauseApplies(settings: PlaybackSettings, channel: ChannelEntity, fullScreen: Boolean, casting: Boolean, mode: PlayMode): Boolean =
    settings.pauseLive && fullScreen && !casting && channel.catchup() == null &&
        (mode is PlayMode.Live || mode is PlayMode.Buffered)

/** Shown once per channel visit when the free space is too small to keep any of it. */
internal val PAUSE_NOT_ENOUGH_SPACE = UiText.Res(R.string.pause_not_enough_space)

/** Shown once per buffer when the disk stopped taking data and the channel goes on from memory. */
internal val PAUSE_OFF_FOR_NOW = UiText.Res(R.string.pause_off_for_now)

/** Shown when a pause outlasted the buffer and playback went on from its oldest saved point. */
internal val PAUSE_LIMIT_REACHED = UiText.Res(R.string.pause_limit_reached)

/** The user asked to pause a channel that is not kept. */
val PAUSE_UNAVAILABLE_HERE = UiText.Res(R.string.pause_unavailable_here)
