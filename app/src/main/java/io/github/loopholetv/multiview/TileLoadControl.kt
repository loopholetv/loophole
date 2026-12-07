@file:OptIn(UnstableApi::class)

package io.github.loopholetv.multiview

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import io.github.loopholetv.data.settings.BufferPreset

private const val MIB = 1024 * 1024
private const val MAX_TILE_BYTES = 8 * MIB
private const val MIN_TILE_BYTES = 2 * MIB

/** The part of the heap all tile buffers may use together, as a divisor of the maximum heap. */
private const val HEAP_SHARE_DIVISOR = 4

/**
 * The byte target of one tile's buffer: 8 MiB at most, less when [pictures] tiles would together take more than
 * a quarter of [maxHeapBytes], and never under 2 MiB.
 */
fun tileByteTarget(maxHeapBytes: Long, pictures: Int): Int {
    val perTile = maxHeapBytes / HEAP_SHARE_DIVISOR / maxOf(1, pictures)
    return perTile.coerceIn(MIN_TILE_BYTES.toLong(), MAX_TILE_BYTES.toLong()).toInt()
}

/** A tile's own load control: the small buffer preset's timings and [byteBudget] bytes. */
fun tileLoadControl(byteBudget: Int): LoadControl {
    val timings = BufferPreset.SMALL
    return DefaultLoadControl.Builder()
        .setBufferDurationsMs(timings.minMs, timings.maxMs, timings.startMs, timings.afterRebufferMs)
        .setTargetBufferBytes(byteBudget)
        .setPrioritizeTimeOverSizeThresholds(false)
        .setBackBuffer(/* backBufferDurationMs = */ 0, /* retainBackBufferFromKeyframe = */ false)
        .build()
}
