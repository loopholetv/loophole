package io.github.loopholetv.multiview

import android.app.Application
import io.github.loopholetv.R
import io.github.loopholetv.i18n.UiText
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@Config(application = Application::class)
@RunWith(RobolectricTestRunner::class)
class RecordingTileTest {

    private fun rig(cap: Int = 4, limit: Int = 4, body: suspend TestScope.(GridRig) -> Unit) = runTest {
        body(GridRig(this, cap, limit))
    }

    private val GridRig.recordingPlayer: FakeTilePlayer get() = factory.players.last()

    @Test fun recordingPlaysFromTheLoopbackAddressWithNoClaim() = rig { r ->
        r.enter(1)
        val claimsBefore = r.claims.claims
        val opensBefore = r.provider.totalOpens
        r.addRecording(5)
        assertEquals(claimsBefore, r.claims.claims)
        assertEquals(opensBefore, r.provider.totalOpens)
        assertEquals(1, r.resolver.resolves)
        assertEquals(listOf("http://127.0.0.1:4000/r/secrettoken/file/5"), r.recordingPlayer.recordingOpens.map { it.first })
        assertEquals(TileStatus.Playing, r.statuses[1])
        assertTrue(r.controller.ui.value.tiles[1].recording)
        assertEquals(1, r.controller.uses().size)
    }

    @Test fun startsWhereItWasLeft() = rig { r ->
        r.enter(1)
        r.addRecording(5, recordingInfo(positionMs = 120_000, finishedLengthMs = 600_000))
        assertEquals(120_000L, r.recordingPlayer.recordingOpens.single().second)
    }

    @Test fun startsAtTheBeginningWithin30SecondsOfTheEnd() = rig { r ->
        r.enter(1)
        r.addRecording(5, recordingInfo(positionMs = 571_000, finishedLengthMs = 600_000))
        assertEquals(0L, r.recordingPlayer.recordingOpens.single().second)
    }

    @Test fun justOutside30SecondsOfTheEndStartsWhereItWasLeft() = rig { r ->
        r.enter(1)
        r.addRecording(5, recordingInfo(positionMs = 569_000, finishedLengthMs = 600_000))
        assertEquals(569_000L, r.recordingPlayer.recordingOpens.single().second)
    }

    @Test fun inProgressNeverOpenedStartsAtTheBeginning() = rig { r ->
        r.enter(1)
        r.addRecording(5, recordingInfo(positionMs = 0, inProgress = true))
        assertEquals(0L, r.recordingPlayer.recordingOpens.single().second)
        assertTrue(r.controller.ui.value.tiles[1].inProgress)
    }

    @Test fun inProgressOpenedBeforeResumesWhereItWasLeft() = rig { r ->
        r.enter(1)
        r.addRecording(5, recordingInfo(positionMs = 90_000, inProgress = true))
        assertEquals(90_000L, r.recordingPlayer.recordingOpens.single().second)
    }

    @Test fun neverWritesPositionsExceptWhenGoingFullScreen() = rig { r ->
        r.enter(1)
        r.addRecording(5, recordingInfo(positionMs = 10_000))
        advance(120_000)
        assertTrue(r.recordings.saved.isEmpty())
        val position = r.controller.positionForFullScreen(1)
        assertEquals(130_000L, position)
        assertEquals(listOf(5L to 130_000L), r.recordings.saved)
        // A live picture has no position to save.
        assertNull(r.controller.positionForFullScreen(0))
        assertEquals(1, r.recordings.saved.size)
    }

    @Test fun finishedFileShowsRecordingFinishedAndKeepsTheFrame() = rig { r ->
        r.enter(1)
        r.addRecording(5)
        val player = r.recordingPlayer
        player.fireEnded()
        runCurrent()
        assertEquals(TileStatus.Ended(UiText.Res(R.string.multiview_recording_finished)), r.statuses[1])
        assertFalse(player.released)
        advance(60_000)
        assertFalse(player.released)
        assertEquals(1, r.factory.players.count { it.recordingOpens.isNotEmpty() })
    }

    @Test fun anEndedRecordingStillCountsAgainstTheDecoderCap() = rig(cap = 2) { r ->
        r.enter(1)
        r.addRecording(5)
        r.recordingPlayer.fireEnded()
        runCurrent()
        assertFalse(r.controller.ui.value.canAdd)
        val claimsBefore = r.claims.claims
        r.controller.add(r.live(2))
        runCurrent()
        assertEquals(claimsBefore, r.claims.claims)
    }

    @Test fun growingFileReopensAfterTwoSecondsThenFinishes() = rig { r ->
        r.enter(1)
        r.addRecording(5, recordingInfo(inProgress = true))
        val first = r.recordingPlayer
        advance(30_000)
        val atEnd = first.positionMs()
        first.fireEnded()
        runCurrent()
        // Still a picture while it waits to read again.
        assertEquals(TileStatus.Playing, r.statuses[1])
        advance(1_999)
        assertEquals(1, r.factory.players.count { it.recordingOpens.isNotEmpty() })
        advance(1)
        val second = r.recordingPlayer
        assertTrue(first.released)
        assertEquals(atEnd, second.recordingOpens.single().second)
        // The recording finishes meanwhile; reaching the end now is the end.
        r.recordings.row(5).value = recordingInfo(finishedLengthMs = 700_000, positionMs = 0)
        runCurrent()
        second.fireEnded()
        runCurrent()
        assertEquals(TileStatus.Ended(UiText.Res(R.string.multiview_recording_finished)), r.statuses[1])
        assertFalse(second.released)
        assertFalse(r.controller.ui.value.tiles[1].inProgress)
    }

    @Test fun growingFileGivesUpAfterTheRecordingPlayersOwnLimit() = rig { r ->
        r.enter(1)
        r.factory.newPlayersFrozen = true
        r.addRecording(5, recordingInfo(inProgress = true))
        var opens = 1
        // No progress between the reads: each end is read again until the limit, then it is finished.
        repeat(120) {
            val before = r.factory.players.count { it.recordingOpens.isNotEmpty() }
            r.recordingPlayer.fireEnded()
            advance(2_000)
            val after = r.factory.players.count { it.recordingOpens.isNotEmpty() }
            if (after > before) opens++
            if (r.statuses[1] is TileStatus.Ended) return@repeat
        }
        assertTrue(r.statuses[1] is TileStatus.Ended)
        assertEquals(io.github.loopholetv.ui.recordings.MAX_REPLAYS_WITHOUT_PROGRESS + 1, opens)
    }

    @Test fun deletedRecordingTurnsIntoTheUnavailableMessageAndOkRemovesIt() = rig { r ->
        r.enter(1)
        r.addRecording(5)
        val player = r.recordingPlayer
        r.recordings.row(5).value = null
        runCurrent()
        val status = r.statuses[1] as TileStatus.Message
        assertEquals(UiText.Res(R.string.multiview_recording_gone), status.text)
        assertFalse("OK on it removes the picture, there is nothing to pick", status.offersPicker)
        assertTrue(player.released)
        r.controller.remove(1)
        assertEquals(1, r.controller.ui.value.tiles.size)
    }

    @Test fun aRecordingThatIsGoneWhenAddedIsAMessageAtOnce() = rig { r ->
        r.enter(1)
        r.controller.add(TileSource.Recording(9))
        runCurrent()
        assertEquals(UiText.Res(R.string.multiview_recording_gone), (r.statuses[1] as TileStatus.Message).text)
        assertEquals(1, r.factory.players.size)
    }

    @Test fun recordingTilesCountAgainstTheDecoderCapNotTheConnectionCount() = rig(cap = 2, limit = 1) { r ->
        r.enter(1)
        r.addRecording(5)
        // Two decoders, one connection: the connection count is not what stops a third picture.
        val ui = r.controller.ui.value
        assertFalse(ui.canAdd)
        assertEquals(UiText.Plural(R.plurals.multiview_up_to_pictures, 2), ui.addNotice)
        assertEquals(1, r.controller.uses().size)
    }

    @Test fun oneLiveTileOnAOneConnectionAccountPlaysNextToThreeRecordings() = rig(limit = 1) { r ->
        r.provider.realLimit[r.host] = 1
        r.enter(1)
        r.addRecording(5)
        r.addRecording(6)
        r.addRecording(7)
        assertEquals(1, r.provider.totalOpens)
        assertEquals(1, r.provider.maxOf(r.host))
        assertEquals(4, r.factory.live.size)
        assertEquals(List(4) { TileStatus.Playing }, r.statuses)
        assertEquals(1, r.resolver.resolves)
    }

    @Test fun playPauseTogglesOnlyARecordingTile() = rig { r ->
        r.enter(1)
        r.addRecording(5)
        val live = r.factory.players[0]
        val recording = r.recordingPlayer
        r.controller.focus(0)
        r.controller.togglePlayPause()
        assertTrue(live.pauseCalls.isEmpty())
        r.controller.focus(1)
        r.controller.togglePlayPause()
        assertEquals(listOf(true), recording.pauseCalls)
        r.controller.togglePlayPause()
        assertEquals(listOf(true, false), recording.pauseCalls)
        assertTrue(live.pauseCalls.isEmpty())
        r.controller.focus(null)
        r.controller.togglePlayPause()
        assertEquals(2, recording.pauseCalls.size)
    }

    @Test fun aRecordingTileCanHaveTheSound() = rig { r ->
        r.enter(1)
        r.addRecording(5)
        r.controller.focus(1)
        advance(MultiviewController.SOUND_REST_MS)
        assertEquals(1, r.controller.ui.value.soundTile)
        assertTrue(r.recordingPlayer.audioFocus)
        assertFalse(r.factory.players[0].audioFocus)
    }

    @Test fun aFinishedRecordingNoLongerHoldsTheSound() = rig { r ->
        r.enter(1)
        r.addRecording(5)
        r.controller.focus(1)
        advance(MultiviewController.SOUND_REST_MS)
        r.recordingPlayer.fireEnded()
        runCurrent()
        assertEquals(0, r.controller.ui.value.soundTile)
        assertTrue(r.factory.players[0].audioFocus)
    }

    @Test fun aRecordingDecoderFailureCountsTheSameAndFreesItsPlayer() = rig { r ->
        r.enter(2)
        r.addRecording(5)
        val player = r.recordingPlayer
        player.fireError(decoderError())
        runCurrent()
        assertEquals(2, r.decoders.cap)
        assertTrue(player.released)
        assertTrue(r.statuses[2] is TileStatus.Message)
        assertEquals(2, r.provider.openNow(r.host))
    }

    @Test fun releasingARecordingTileFreesItsPlayerAndIsFinal() = rig { r ->
        r.enter(1)
        r.addRecording(5)
        val player = r.recordingPlayer
        r.controller.remove(1)
        assertTrue(player.released)
        r.recordings.row(5).value = recordingInfo(positionMs = 5)
        advance(60_000)
        assertEquals(1, r.factory.players.count { it.recordingOpens.isNotEmpty() })
    }

    @Test fun nothingLoggedHasAFilePath() = rig { r ->
        r.enter(1)
        r.addRecording(5)
        val shown = listOf(
            r.controller.ui.value.toString(),
            r.controller.ui.value.tiles.joinToString { it.toString() },
            recordingInfo().toString(),
        ).joinToString()
        assertFalse(shown.contains("127.0.0.1"))
        assertFalse(shown.contains("secrettoken"))
        assertFalse(shown.contains("Programme title"))
        assertFalse(r.controller.ui.value.tiles[1].status.toString().contains("127.0.0.1"))
    }
}
