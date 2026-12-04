package io.github.loopholetv.pause

import io.github.loopholetv.R
import io.github.loopholetv.data.settings.PauseWhere
import io.github.loopholetv.i18n.Texts
import io.github.loopholetv.i18n.formatByteSize
import kotlin.math.min
import kotlin.math.roundToLong

/** How much disk Pause live TV may use, and how far back that reaches at a given bit rate. */
object PauseSpace {
    private const val MIB = 1L shl 20
    private const val GIB = 1L shl 30

    /** The most the buffer ever holds, whatever the disk offers. */
    const val CAP_BYTES = 6L shl 30

    /** A window shorter than this is not worth keeping. */
    const val MIN_MINUTES = 5

    /** A typical live stream, used where the real bit rate is not known yet. */
    const val DEFAULT_MBPS = 8.0

    /**
     * 225 MB per megabit per second for 30 minutes, counted in binary megabytes on purpose: it runs a
     * little high (about 5 %), which suits a cost hint and prints the figures the settings text promises
     * with the app's binary size formatting. Fitting the window uses the true byte rate instead.
     */
    private const val MIB_PER_MBPS_PER_30_MIN = 225L

    private const val MINUTES_PER_ESTIMATE = 30.0

    /** Space left alone on the disk: the TV needs room for its own work, a drive is only for recordings. */
    fun reserveBytes(where: PauseWhere): Long = when (where) {
        PauseWhere.TV -> GIB
        PauseWhere.USB -> 256 * MIB
    }

    /** What the buffer may take of [freeBytes]: all but the reserve, never more than [CAP_BYTES], never negative. */
    fun allowedBytes(freeBytes: Long, where: PauseWhere): Long =
        min(CAP_BYTES, (freeBytes - reserveBytes(where)).coerceAtLeast(0L))

    /** Minutes the buffer can hold at [bytesPerSecond]: the [chosen] window, or less when the space runs out first. */
    fun windowMinutes(chosen: Int, bytesPerSecond: Double, freeBytes: Long, where: PauseWhere): Double {
        if (bytesPerSecond <= 0.0) return chosen.toDouble()
        return min(chosen.toDouble(), allowedBytes(freeBytes, where) / (bytesPerSecond * 60.0))
    }

    /** Whether the space holds at least [MIN_MINUTES]. */
    fun fits(chosen: Int, bytesPerSecond: Double, freeBytes: Long, where: PauseWhere): Boolean =
        windowMinutes(chosen, bytesPerSecond, freeBytes, where) >= MIN_MINUTES

    /** Bytes [minutes] of a stream at [mbps] take on disk. */
    fun estimateBytes(minutes: Int, mbps: Double): Long =
        (MIB_PER_MBPS_PER_30_MIN * MIB * mbps * minutes / MINUTES_PER_ESTIMATE).roundToLong()

    /** "About 1.8 GB for 30 minutes at 8 Mbps. Free: 3.1 GB."; without [freeBytes] the last sentence is left out. */
    fun costLine(t: Texts, minutes: Int, mbps: Double = DEFAULT_MBPS, freeBytes: Long?): String {
        val size = formatByteSize(t, estimateBytes(minutes, mbps))
        val span = t.plural(R.plurals.pause_minutes_value, minutes)
        val rate = if (mbps % 1.0 == 0.0) String.format(t.locale, "%d", mbps.toLong()) else String.format(t.locale, "%.1f", mbps)
        return if (freeBytes == null) {
            t.get(R.string.pause_cost_line, size, span, rate)
        } else {
            t.get(R.string.pause_cost_line_free, size, span, rate, formatByteSize(t, freeBytes))
        }
    }
}
