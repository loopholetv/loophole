package io.github.loopholetv.i18n

import androidx.annotation.StringRes
import io.github.loopholetv.R

private const val KB = 1024L
private const val MB = KB * 1024
private const val GB = MB * 1024

/** "212 GB", "4.5 GB", "630 MB": whole numbers from 10 GB up, one decimal below; digits and decimal mark as in [Texts.locale]. */
fun formatByteSize(t: Texts, bytes: Long): String = when {
    bytes >= 10 * GB -> sized(t, R.string.format_size_gb, Math.round(bytes.toDouble() / GB))
    bytes >= GB -> t.get(R.string.format_size_gb, String.format(t.locale, "%.1f", bytes.toDouble() / GB))
    bytes >= MB -> sized(t, R.string.format_size_mb, Math.round(bytes.toDouble() / MB))
    else -> sized(t, R.string.format_size_kb, Math.round(bytes.toDouble() / KB))
}

private fun sized(t: Texts, @StringRes id: Int, whole: Long): String = t.get(id, String.format(t.locale, "%d", whole))
