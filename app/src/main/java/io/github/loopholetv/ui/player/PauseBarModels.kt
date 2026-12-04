package io.github.loopholetv.ui.player

import io.github.loopholetv.R
import io.github.loopholetv.i18n.UiText
import java.time.Duration

/** Behind live by no more than this counts as at the live edge, so the Live button has nothing to do. */
const val PAUSE_LIVE_TOLERANCE_MS = 5_000L

private const val MINUTE_MS = 60_000L

/**
 * What the bar of a channel kept for pausing shows. The bar's range is the kept part: its left end is the
 * oldest saved point, its right end is live. [positionFraction] is where the picture is on it (1 at live),
 * [liveEnabled] says whether Live has somewhere to go, and [label] is "N min behind live" (or "Live").
 */
data class PauseBarUi(
    val bufferedMs: Long,
    val behindLiveMs: Long,
    val positionFraction: Float,
    val liveEnabled: Boolean,
    val label: UiText,
)

/** The bar for [bufferedMs] kept and a picture [behindLiveMs] behind live; further back than the buffer holds counts as its oldest point. */
fun pauseBarUi(bufferedMs: Long, behindLiveMs: Long): PauseBarUi {
    val kept = bufferedMs.coerceAtLeast(0L)
    val behind = behindLiveMs.coerceIn(0L, kept)
    val enabled = behind > PAUSE_LIVE_TOLERANCE_MS
    return PauseBarUi(
        bufferedMs = kept,
        behindLiveMs = behind,
        positionFraction = if (kept == 0L) 1f else (1f - behind.toFloat() / kept).coerceIn(0f, 1f),
        liveEnabled = enabled,
        label = if (enabled) UiText.Plural(R.plurals.pause_behind_live, minutesBehind(behind)) else UiText.Res(R.string.player_transport_live_action),
    )
}

/** Whole minutes behind live, a part of a minute counting as the next, so a picture that is behind never reads 0. */
private fun minutesBehind(behindMs: Long): Int = ((behindMs + MINUTE_MS - 1) / MINUTE_MS).toInt().coerceAtLeast(1)

/**
 * This bar in the shape the catch-up bar draws, so the same bar, buttons and keys serve both. [pendingBehindMs]
 * is where a seek key being held would land.
 */
fun PauseBarUi.toCatchupBar(paused: Boolean, pendingBehindMs: Long? = null): CatchupBarUi {
    val pending = pendingBehindMs?.coerceIn(0L, bufferedMs)
    return CatchupBarUi(
        title = label,
        times = "",
        elapsed = if (liveEnabled) signedDurationText(Duration.ofMillis(-behindLiveMs)) else "",
        total = durationText(Duration.ofMillis(bufferedMs)),
        fraction = positionFraction,
        liveFraction = 1f,
        pendingFraction = pending?.let { if (bufferedMs == 0L) 1f else 1f - it.toFloat() / bufferedMs },
        pendingLabel = pending?.let { signedDurationText(Duration.ofMillis(behindLiveMs - it)) },
        paused = paused,
        behindLive = liveEnabled,
        buffered = true,
    )
}
