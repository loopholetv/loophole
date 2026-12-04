package io.github.loopholetv.ui.player

import java.util.Locale
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.R
import androidx.annotation.StringRes
import io.github.loopholetv.player.catchup.CatchupUi
import io.github.loopholetv.ui.guide.GuideFormat
import java.time.Duration
import java.time.Instant
import kotlin.math.abs

/** The buttons under the catch-up bar, in focus order. */
enum class TransportButton(@StringRes val labelRes: Int) {
    PREVIOUS(R.string.player_transport_previous_action),
    REWIND(R.string.player_transport_rewind_action),
    PLAY_PAUSE(R.string.player_transport_play_pause_action),
    FAST_FORWARD(R.string.player_transport_fast_forward_action),
    NEXT(R.string.player_transport_next_action),
    LIVE(R.string.player_transport_live_action),
}

/** The buttons a channel kept for pausing has: the programme ones need a guide programme to jump between. */
val BUFFERED_BUTTONS: List<TransportButton> =
    listOf(TransportButton.REWIND, TransportButton.PLAY_PAUSE, TransportButton.FAST_FORWARD, TransportButton.LIVE)

/** Everything the catch-up bar draws, already formatted. */
data class CatchupBarUi(
    val title: UiText,
    val times: String,
    val elapsed: String,
    val total: String,
    val fraction: Float,
    /** Where the live edge sits in the programme while it is still airing; null once it has ended. */
    val liveFraction: Float?,
    /** Where a pending seek will land; null when no seek is waiting. */
    val pendingFraction: Float?,
    /** The pending seek relative to the current position, e.g. "−0:30" or "+5:00". */
    val pendingLabel: String?,
    val paused: Boolean,
    val behindLive: Boolean,
    /** A channel kept for pausing, not a replayed programme: no programme buttons, and [title] says how far behind live. */
    val buffered: Boolean = false,
)

/** Playback further back than this from the live edge counts as behind live. */
private val LIVE_TOLERANCE: Duration = Duration.ofSeconds(5)

fun catchupBarUi(c: CatchupUi, format: GuideFormat): CatchupBarUi {
    val p = c.programme
    val totalMs = Duration.between(p.start, p.stop).toMillis().coerceAtLeast(1)
    fun fractionAt(t: Instant) = (Duration.between(p.start, t).toMillis().toFloat() / totalMs).coerceIn(0f, 1f)

    val pending = c.pendingTarget
    return CatchupBarUi(
        title = p.title?.let(UiText::Raw) ?: UiText.Res(R.string.common_no_information),
        times = "${format.time(p.start)}–${format.time(p.stop)}",
        elapsed = durationText(Duration.between(p.start, c.position)),
        total = durationText(Duration.between(p.start, p.stop)),
        fraction = fractionAt(c.position),
        liveFraction = if (c.now < p.stop) fractionAt(c.now) else null,
        pendingFraction = pending?.let(::fractionAt),
        pendingLabel = pending?.let { signedDurationText(Duration.between(c.position, it)) },
        paused = c.paused,
        behindLive = c.live || Duration.between(c.position, c.now) > LIVE_TOLERANCE,
    )
}

/** "12:34" under an hour, "1:02:03" from an hour up; negative durations show as zero. */
fun durationText(d: Duration): String {
    val s = d.seconds.coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    // Bar times always use 0-9, whatever digits the language writes.
    return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, sec) else String.format(Locale.ROOT, "%d:%02d", m, sec) // fixed digits
}

internal fun signedDurationText(d: Duration): String {
    val sign = if (d.isNegative) "−" else "+"
    return sign + durationText(Duration.ofSeconds(abs(d.seconds)))
}
