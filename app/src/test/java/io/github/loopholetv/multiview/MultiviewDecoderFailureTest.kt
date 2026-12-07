package io.github.loopholetv.multiview

import android.app.Application
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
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
class MultiviewDecoderFailureTest {

    private fun rig(cap: Int = 4, body: suspend TestScope.(GridRig) -> Unit) = runTest { body(GridRig(this, cap)) }

    private fun message(status: TileStatus): UiText = (status as TileStatus.Message).text

    @Test fun aFailedTileLeavesTheOthersPlaying() = rig { r ->
        r.enter(3)
        r.factory.players[2].fireError(decoderError())
        runCurrent()
        assertEquals(listOf(TileStatus.Playing, TileStatus.Playing), r.statuses.take(2))
        assertEquals(UiText.Res(R.string.multiview_no_more_pictures), message(r.statuses[2]))
        assertFalse(r.factory.players[0].released)
        assertFalse(r.factory.players[1].released)
        assertTrue(r.factory.players[2].released)
    }

    @Test fun decoderFailureLowersTheCapToKMinusOne() = rig { r ->
        r.enter(2)
        r.addRecording(5)
        // The fourth picture fails as its decoder starts: four held a decoder, three were working.
        r.factory.script += Outcome.Fail(decoderError())
        r.controller.add(r.live(3))
        runCurrent()
        assertEquals(3, r.decoders.cap)
        assertEquals(3, r.controller.ui.value.maxPictures)
        assertTrue(r.statuses[3] is TileStatus.Message)
    }

    @Test fun aFirstTileFailureKeepsTheCapAtOne() = rig { r ->
        r.factory.script += Outcome.Fail(decoderError())
        r.enter(1)
        assertEquals(1, r.decoders.cap)
        assertEquals(UiText.Res(R.string.multiview_channel_not_supported), message(r.statuses.single()))
    }

    @Test fun formatUnsupportedDoesNotLowerTheCap() = rig { r ->
        r.enter(2)
        r.factory.players[1].fireError(formatUnsupportedError())
        runCurrent()
        assertEquals(4, r.decoders.cap)
        assertEquals(UiText.Res(R.string.multiview_format_unsupported), message(r.statuses[1]))
        assertEquals(TileStatus.Playing, r.statuses[0])
    }

    @Test fun aVideoFormatOnlyASoftwareDecoderCanShowIsAChannelTheTvCannotShowInMultiview() = rig { r ->
        r.softwareDecoders += MimeTypes.VIDEO_H265
        r.enter(2)
        r.factory.players[1].fireError(rendererFormatError(PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED, MimeTypes.VIDEO_H265))
        runCurrent()
        assertEquals(4, r.decoders.cap)
        assertEquals(UiText.Res(R.string.multiview_channel_not_supported), message(r.statuses[1]))
    }

    @Test fun softwareOnlyCodecShowsTheChannelMessageAndPlaysFullScreen() = rig { r ->
        r.enter(3)
        r.factory.players[2].fireError(noDecoderError())
        runCurrent()
        assertEquals(UiText.Res(R.string.multiview_channel_not_supported), message(r.statuses[2]))
        // Nothing about the device was learned: the first two pictures work.
        assertEquals(4, r.decoders.cap)
        assertEquals(listOf(TileStatus.Playing, TileStatus.Playing), r.statuses.take(2))
        // Full screen is the player's own path: the grid made no connection for it.
        assertEquals(0, r.provider.openNow(r.host) - 2)
    }

    @Test fun reclaimOfAnEarlierTileCountsTheSame() = rig { r ->
        r.enter(3)
        r.factory.players[0].fireError(decoderError())
        runCurrent()
        assertEquals(2, r.decoders.cap)
        assertTrue(r.statuses[0] is TileStatus.Message)
        assertEquals(listOf(TileStatus.Playing, TileStatus.Playing), r.statuses.drop(1))
    }

    @Test fun silentTileFailsLikeADecoderError() = rig { r ->
        r.factory.script += Outcome.ReadyNoFrame
        r.factory.script += Outcome.Ready
        r.enter(2)
        advance(PlayerPicture.NO_FRAME_MS - 1)
        assertEquals(TileStatus.Playing, r.statuses[0])
        advance(1)
        assertEquals(UiText.Res(R.string.multiview_no_more_pictures), message(r.statuses[0]))
        assertEquals(1, r.decoders.cap)
        assertEquals(TileStatus.Playing, r.statuses[1])
        assertTrue(r.factory.players[0].released)
    }

    @Test fun aSilentTileWithNoOtherRenderedFrameIsNotFailed() = rig { r ->
        r.factory.script += Outcome.ReadyNoFrame
        r.enter(1)
        advance(60_000)
        assertEquals(TileStatus.Playing, r.statuses.single())
        assertEquals(4, r.decoders.cap)
    }

    @Test fun aLateFrameOfAnotherTileFailsAnAlreadySilentOne() = rig { r ->
        r.factory.script += Outcome.ReadyNoFrame
        r.factory.script += Outcome.Hang
        r.enter(2)
        advance(12_000)
        assertEquals(TileStatus.Playing, r.statuses[0])
        r.factory.players[1].fireReady()
        r.factory.players[1].fireFirstFrame()
        runCurrent()
        assertTrue(r.statuses[0] is TileStatus.Message)
        assertEquals(TileStatus.Playing, r.statuses[1])
    }

    @Test fun anAudioOnlyChannelIsNeverBlamedForNoFrame() = rig { r ->
        r.factory.script += Outcome.ReadyNoFrame
        r.factory.script += Outcome.Ready
        r.enter(2)
        r.factory.players[0].hasVideo = false
        advance(60_000)
        assertEquals(listOf(TileStatus.Playing, TileStatus.Playing), r.statuses)
        assertEquals(4, r.decoders.cap)
    }

    @Test fun noRetryLoopForDecoderFailures() = rig { r ->
        r.factory.default = Outcome.Fail(decoderError())
        r.enter(1)
        advance(120_000)
        assertEquals(1, r.factory.players.size)
        assertEquals(1, r.resolver.resolves)
        assertEquals(1, r.provider.opensOf(r.host))
    }

    @Test fun theFailedTileIsReleasedAndHoldsNoConnection() = rig { r ->
        r.enter(3)
        assertEquals(3, r.provider.openNow(r.host))
        r.factory.players[1].fireError(decoderError())
        runCurrent()
        assertEquals(2, r.provider.openNow(r.host))
        assertEquals(2, r.controller.uses().size)
        assertEquals(1, r.provider.closes.getValue(r.host))
        // Its slot is free again: the grid may open another picture on the host.
        assertEquals(3, r.provider.maxOf(r.host))
    }

    @Test fun afterTheCapIsLearnedTheAddTileSaysUpToK() = rig { r ->
        r.enter(3)
        r.factory.players[2].fireError(decoderError())
        runCurrent()
        val ui = r.controller.ui.value
        assertEquals(2, ui.maxPictures)
        assertFalse(ui.canAdd)
        assertEquals(UiText.Plural(R.plurals.multiview_up_to_pictures, 2), ui.addNotice)
        val claimsBefore = r.claims.claims
        r.controller.add(r.live(4))
        runCurrent()
        assertEquals(claimsBefore, r.claims.claims)
    }

    @Test fun aCapOfOneSaysOnePictureOnly() = rig(cap = 1) { r ->
        r.enter(1)
        val ui = r.controller.ui.value
        assertFalse(ui.canAdd)
        assertEquals(UiText.Res(R.string.multiview_one_picture_only), ui.addNotice)
    }

    @Test fun capFromTheEstimateStopsAddingBeforeATileFails() = rig(cap = 2) { r ->
        r.enter(2)
        val ui = r.controller.ui.value
        assertFalse(ui.canAdd)
        assertEquals(UiText.Plural(R.plurals.multiview_up_to_pictures, 2), ui.addNotice)
        r.controller.add(r.live(3))
        runCurrent()
        assertEquals(2, r.claims.claims)
        assertEquals(2, r.factory.players.size)
    }

    @Test fun theAddTileOffersAPictureWhileThereIsRoom() = rig { r ->
        r.enter(2)
        val ui = r.controller.ui.value
        assertTrue(ui.canAdd)
        assertNull(ui.addNotice)
    }

    @Test fun aMessageTileOffersThePickerAndItsCellCanBeReplacedWhenTheCapAllows() = rig(cap = 3) { r ->
        r.factory.script += Outcome.Ready
        r.factory.script += Outcome.Fail(refusalError(404))
        r.enter(2)
        val status = r.statuses[1] as TileStatus.Message
        assertTrue(status.offersPicker)
        r.controller.replace(1, r.live(3))
        runCurrent()
        assertEquals(r.live(3), r.controller.ui.value.tiles[1].source)
        assertEquals(TileStatus.Playing, r.statuses[1])
    }

    @Test fun aReplacementNeverGoesPastTheCap() = rig(cap = 3) { r ->
        r.enter(3)
        r.factory.players[2].fireError(decoderError())
        runCurrent()
        assertEquals(2, r.decoders.cap)
        // Two pictures play; a new one in the failed cell would be a third decoder.
        r.controller.replace(2, r.live(4))
        runCurrent()
        assertEquals(r.live(3), r.controller.ui.value.tiles[2].source)
        assertTrue(r.statuses[2] is TileStatus.Message)
        // With one of the two gone there is room again.
        r.controller.remove(0)
        r.controller.replace(1, r.live(4))
        runCurrent()
        assertEquals(r.live(4), r.controller.ui.value.tiles[1].source)
    }

    @Test fun anAudioDecoderFailurePlaysThePictureWithoutSoundAndKeepsTheCap() = rig { r ->
        r.enter(2)
        r.factory.players[0].fireError(audioDecoderError())
        runCurrent()
        assertEquals(4, r.decoders.cap)
        // The picture opened again on a fresh player, with its audio off, through the same funnel.
        assertTrue(r.factory.players[0].released)
        val fresh = r.factory.players.last()
        assertTrue(fresh.audioDisabled)
        assertFalse(fresh.audioFocus)
        assertEquals(TileStatus.Playing, r.statuses[0])
        // The sound moved to the picture that can still have it.
        assertEquals(1, r.controller.ui.value.soundTile)
        assertEquals(1, r.provider.openNow(r.host) - 1)
        assertEquals(2, r.provider.maxOf(r.host))
    }

    @Test fun aSecondAudioFailureEndsThePictureWithTheMappedError() = rig { r ->
        r.factory.script += Outcome.Fail(audioDecoderError())
        r.factory.script += Outcome.Fail(audioDecoderError())
        r.enter(1)
        assertTrue(r.statuses.single() is TileStatus.Message)
        assertEquals(2, r.factory.players.size)
        assertEquals(4, r.decoders.cap)
    }

    @Test fun anUnsupportedVideoTrackThatNeverDrawsIsTheChannelMessageAndKeepsTheCap() = rig { r ->
        r.softwareDecoders += "video/avc"
        r.factory.script += Outcome.ReadyNoFrame
        r.factory.script += Outcome.Ready
        r.enter(2)
        r.factory.players[0].supportedVideo = false
        advance(PlayerPicture.NO_FRAME_MS)
        assertEquals(UiText.Res(R.string.multiview_channel_not_supported), message(r.statuses[0]))
        assertEquals(4, r.decoders.cap)
        assertEquals(TileStatus.Playing, r.statuses[1])
        assertTrue(r.factory.players[0].released)
    }

    @Test fun aSupportedVideoTrackThatNeverDrawsIsStillADecoderFailure() = rig { r ->
        r.factory.script += Outcome.ReadyNoFrame
        r.factory.script += Outcome.Ready
        r.enter(2)
        advance(PlayerPicture.NO_FRAME_MS)
        assertEquals(UiText.Res(R.string.multiview_no_more_pictures), message(r.statuses[0]))
        assertEquals(1, r.decoders.cap)
    }

    @Test fun aStreamThatRebuffersAfterItsFirstReadyIsNotBlamedForTheTimeItWaited() = rig { r ->
        r.factory.script += Outcome.ReadyNoFrame
        r.factory.script += Outcome.Ready
        r.enter(2)
        val slow = r.factory.players[0]
        // Ready at once, then 12 s of re-buffering before the first keyframe.
        slow.ready = false
        advance(12_000)
        assertEquals(TileStatus.Playing, r.statuses[0])
        slow.ready = true
        slow.fireReady()
        advance(PlayerPicture.NO_FRAME_MS - 2_000)
        assertEquals(TileStatus.Playing, r.statuses[0])
        slow.fireFirstFrame()
        advance(60_000)
        assertEquals(TileStatus.Playing, r.statuses[0])
        assertEquals(4, r.decoders.cap)
    }

    @Test fun aSystemPausedPlayerIsNotFrozenAndNotSilent() = rig { r ->
        r.factory.script += Outcome.ReadyNoFrame
        r.factory.script += Outcome.Ready
        r.enter(2)
        val paused = r.factory.players[0]
        paused.wantsPlay = false
        paused.frozen = true
        advance(120_000)
        assertEquals(TileStatus.Playing, r.statuses[0])
        assertEquals(2, r.factory.players.size)
    }
}
