package io.github.loopholetv.multiview

import androidx.media3.common.C
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.test.utils.FakeTimeline
import io.github.loopholetv.data.settings.BufferPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TileLoadControlTest {

    private val mib = 1024 * 1024

    @Test fun byteTargetIsEightMiBOrLessAndFourTilesFitThirtyTwo() {
        for (heap in listOf(128L, 256L, 512L, 1024L)) {
            for (pictures in 1..4) {
                val target = tileByteTarget(heap * mib, pictures)
                assertTrue("$heap/$pictures", target <= 8 * mib)
                assertTrue("$heap/$pictures", target > 0)
            }
        }
        assertEquals(8 * mib, tileByteTarget(512L * mib, 4))
        assertTrue(4 * tileByteTarget(512L * mib, 4) <= 32 * mib)
    }

    @Test fun smallHeapShrinksTheShare() {
        val roomy = tileByteTarget(512L * mib, 4)
        val tight = tileByteTarget(48L * mib, 4)
        assertTrue(tight < roomy)
        assertTrue(tileByteTarget(48L * mib, 4) < tileByteTarget(48L * mib, 2))
        assertTrue(tight >= 2 * mib)
    }

    @Test fun noPicturesCountsAsOne() {
        assertEquals(tileByteTarget(256L * mib, 1), tileByteTarget(256L * mib, 0))
    }

    private fun parameters(bufferedMs: Long, rebuffering: Boolean): LoadControl.Parameters {
        val timeline: Timeline = FakeTimeline()
        return LoadControl.Parameters(
        PlayerId.UNSET,
        timeline,
        MediaSource.MediaPeriodId(timeline.getUidOfPeriod(0)),
        /* playbackPositionUs = */ 0,
        /* bufferedDurationUs = */ bufferedMs * 1000,
        /* playbackSpeed = */ 1f,
        /* playWhenReady = */ true,
        rebuffering,
        /* targetLiveOffsetUs = */ C.TIME_UNSET,
        /* lastRebufferRealtimeMs = */ C.TIME_UNSET,
        )
    }

    @Test fun timingsAreTheSmallPreset() {
        val control = tileLoadControl(8 * mib)
        control.onPrepared(PlayerId.UNSET)
        val small = BufferPreset.SMALL
        assertFalse(control.shouldStartPlayback(parameters((small.startMs - 1).toLong(), false)))
        assertTrue(control.shouldStartPlayback(parameters(small.startMs.toLong(), false)))
        assertFalse(control.shouldStartPlayback(parameters((small.afterRebufferMs - 1).toLong(), true)))
        assertTrue(control.shouldStartPlayback(parameters(small.afterRebufferMs.toLong(), true)))
        assertEquals(0L, control.getBackBufferDurationUs(PlayerId.UNSET))
    }
}
