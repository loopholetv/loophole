package io.github.loopholetv.multiview

import android.app.Application
import io.github.loopholetv.R
import io.github.loopholetv.i18n.UiText
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@Config(application = Application::class)
@RunWith(RobolectricTestRunner::class)
class ConvertToRecordingTest {

    private fun rig(count: Int, limit: Int = 4, body: suspend TestScope.(GridRig) -> Unit) = runTest {
        val r = GridRig(this, limit = limit)
        r.enter(count)
        body(r)
    }

    @Test fun theTileBecomesARecordingPictureOnTheGrowingFile() = rig(2) { r ->
        r.controller.convertToRecording(1, 9)
        advance(10)
        // Nothing is playable yet: the picture waits where the live one was, holding no connection.
        val waiting = r.controller.ui.value.tiles[0]
        assertEquals(TileSource.Recording(9), waiting.source)
        assertEquals(TileStatus.Connecting, waiting.status)
        r.recordings.row(9).value = recordingInfo(inProgress = true)
        advance(10)
        val shown = r.controller.ui.value.tiles[0]
        assertEquals(TileStatus.Playing, shown.status)
        assertEquals(1, r.factory.players.last().recordingOpens.size)
        assertEquals(2, r.controller.ui.value.tiles.size)
    }

    @Test fun focusAndSoundStay() = rig(2) { r ->
        assertEquals(0, r.controller.ui.value.focus)
        assertEquals(0, r.controller.ui.value.soundTile)
        r.controller.convertToRecording(1, 9)
        r.recordings.row(9).value = recordingInfo(inProgress = true)
        advance(1_000)
        assertEquals(0, r.controller.ui.value.focus)
        assertEquals(0, r.controller.ui.value.soundTile)
        assertEquals(listOf(true, false), r.controller.ui.value.tiles.map { it.hasSound })
    }

    @Test fun aTileThatWasNotFocusedKeepsTheFocusElsewhere() = rig(3) { r ->
        r.controller.focus(2)
        advance(MultiviewController.SOUND_REST_MS)
        r.controller.convertToRecording(2, 9)
        r.recordings.row(9).value = recordingInfo(inProgress = true)
        advance(1_000)
        assertEquals(2, r.controller.ui.value.focus)
        assertEquals(2, r.controller.ui.value.soundTile)
        assertEquals(TileSource.Recording(9), r.controller.ui.value.tiles[1].source)
    }

    @Test fun recBadgeShows() = rig(2) { r ->
        r.controller.convertToRecording(1, 9)
        r.recordings.row(9).value = recordingInfo(inProgress = true)
        advance(10)
        val tile = r.controller.ui.value.tiles[0]
        assertTrue(tile.recording)
        assertTrue(tile.inProgress)
    }

    @Test fun theLiveConnectionIsReleasedBeforeTheRecorderOpens() = rig(2, limit = 2) { r ->
        assertEquals(2, r.provider.openNow(r.host))
        r.controller.convertToRecording(1, 9)
        // What the recorder will ask next: the provider sees one connection fewer, and the idle ones were cleared.
        assertEquals(1, r.provider.openNow(r.host))
        assertEquals(1, r.controller.uses().size)
        assertEquals("evictTile", r.events.last())
        assertEquals(1, r.provider.closes.getValue(r.host))
    }

    @Test fun ifTheRecordingFailsToStartTheTileIsClosedNotReopenedBehindTheRecorder() = rig(1) { r ->
        val opens = r.provider.totalOpens
        val players = r.factory.players.size
        r.controller.convertToRecording(1, 9)
        advance(60_000)
        assertEquals(
            TileStatus.Closed(UiText.Res(R.string.multiview_closed_for_recording)),
            r.controller.ui.value.tiles[0].status,
        )
        assertEquals(opens, r.provider.totalOpens)
        assertEquals(players, r.factory.players.size)
        assertEquals(1, r.provider.maxOf(r.host))
        assertEquals(0, r.provider.openNow(r.host))
    }

    @Test fun aRecordingAlreadyInTheGridIsNotShownTwice() = rig(2) { r ->
        r.addRecording(9, recordingInfo(inProgress = true))
        r.controller.convertToRecording(1, 9)
        advance(10)
        assertEquals(1, r.controller.ui.value.tiles.count { it.source == TileSource.Recording(9) })
        assertFalse(r.controller.liveTileOn(1))
    }

    @Test fun noLiveTileOnTheChannelDoesNothing() = rig(2) { r ->
        assertFalse(r.controller.liveTileOn(7))
        r.controller.convertToRecording(7, 9)
        assertEquals(2, r.controller.ui.value.tiles.size)
        assertTrue(r.controller.liveTileOn(2))
    }
}
