package io.github.loopholetv.multiview

import android.app.Application
import android.net.Uri
import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.source.UnrecognizedInputFormatException
import io.github.loopholetv.R
import io.github.loopholetv.data.db.ChannelEntity
import io.github.loopholetv.data.db.channel
import io.github.loopholetv.i18n.UiText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Moves virtual time on and runs everything due by then, including what is due exactly at its end. */
private suspend fun TestScope.tick(ms: Long) {
    testScheduler.advanceTimeBy(ms)
    testScheduler.runCurrent()
}

@OptIn(ExperimentalCoroutinesApi::class)
@Config(application = Application::class)
@RunWith(RobolectricTestRunner::class)
class TileTest {
    private val playlist = 1L
    private val channel: ChannelEntity = channel(playlist, "key", 1, name = "Channel Name").copy(id = 7)

    private inner class Rig(val test: TestScope) {
        val provider = CountingProvider()
        val resolver = FakeResolver()
        val factory = FakeTilePlayerFactory(provider, test.backgroundScope)
        val host = resolver.hostOf(playlist)
        var evictions = 0
        val changes = mutableListOf<TileStatus>()
        var freedCount = 0
        var refusedCalls = 0
        var decoderFailures = 0
        var otherHasRendered = false
        var evictFails: Exception? = null
        var hookFails: Exception? = null

        val hooks = object : TileHooks {
            override fun changed(tile: Picture) {
                changes += tile.status
            }

            override fun freed(tile: Picture) {
                freedCount++
            }

            override suspend fun providerRefused(tile: Tile) {
                refusedCalls++
                hookFails?.let { throw it }
            }

            override fun decoderFailed(tile: Picture, noDecoder: Boolean): Int {
                decoderFailures++
                return R.string.multiview_no_more_pictures
            }

            override fun formatUnsupported(tile: Picture, mime: String?): Int = R.string.multiview_format_unsupported

            override fun firstFrame(tile: Picture) = Unit

            override fun anotherRendered(tile: Picture): Boolean = otherHasRendered
        }

        fun tile(): Tile = Tile(
            id = 1,
            source = TileSource.Live(channel.id, playlist),
            scope = test.backgroundScope,
            resolver = resolver,
            playerFactory = factory,
            evictIdle = {
                kotlinx.coroutines.yield()
                evictions++
                evictFails?.let { throw it }
            },
            clockMs = { test.testScheduler.currentTime },
            hooks = hooks,
        )

        fun refuseEverything(code: Int) {
            provider.realLimit[host] = 0
            factory.refusalCode = code
        }
    }

    private fun rig(body: suspend TestScope.(Rig) -> Unit) = runTest { body(Rig(this)) }

    @Test fun connectingThenPlayingOnReady() = rig { r ->
        r.factory.default = Outcome.Hang
        val tile = r.tile()
        tile.begin(channel)
        runCurrent()
        assertEquals(TileStatus.Connecting, tile.status)
        r.factory.players.single().fireReady()
        assertEquals(TileStatus.Playing, tile.status)
        assertTrue(tile.settled.isCompleted)
        assertEquals(1, r.provider.openNow(r.host))
    }

    @Test fun aLateResolveOfARemovedTileIsDropped() = rig { r ->
        val gate = CompletableDeferred<Unit>()
        r.resolver.gates[channel.id] = gate
        val tile = r.tile()
        tile.begin(channel)
        runCurrent()
        tile.release()
        gate.complete(Unit)
        runCurrent()
        tick(60_000)
        assertTrue(r.factory.players.isEmpty())
        assertEquals(0, r.provider.totalOpens)
    }

    @Test fun releaseIsIdempotent() = rig { r ->
        val tile = r.tile()
        tile.begin(channel)
        runCurrent()
        assertEquals(1, r.provider.openNow(r.host))
        tile.release()
        tile.release()
        assertEquals(0, r.provider.openNow(r.host))
        assertEquals(1, r.provider.closes.getValue(r.host))
        assertEquals(1, r.freedCount)
    }

    @Test fun aReleasedTileNeverOpensAgain() = rig { r ->
        val tile = r.tile()
        tile.release()
        tile.begin(channel)
        runCurrent()
        tick(60_000)
        assertTrue(r.factory.players.isEmpty())
        assertEquals(0, r.provider.totalOpens)
        assertEquals(0, r.resolver.resolves)
    }

    @Test fun busyRefusalRetriesHalfASecondOneAndTwoThenShowsTheMessage() = rig { r ->
        r.refuseEverything(458)
        val tile = r.tile()
        tile.begin(channel)
        runCurrent()
        assertEquals(1, r.provider.opensOf(r.host))
        tick(499)
        assertEquals(1, r.provider.opensOf(r.host))
        assertEquals(TileStatus.Connecting, tile.status)
        tick(1)
        assertEquals(2, r.provider.opensOf(r.host))
        tick(999)
        assertEquals(2, r.provider.opensOf(r.host))
        tick(1)
        assertEquals(3, r.provider.opensOf(r.host))
        tick(1_999)
        assertEquals(3, r.provider.opensOf(r.host))
        assertEquals(TileStatus.Connecting, tile.status)
        tick(1)
        assertEquals(4, r.provider.opensOf(r.host))
        assertEquals(TileStatus.Message(UiText.Res(R.string.multiview_provider_refused)), tile.status)
        assertEquals(1, r.refusedCalls)
        assertEquals(0, r.provider.maxOf(r.host))
        assertTrue(r.factory.live.isEmpty())
        // Retries reuse the address: only the first open resolved.
        assertEquals(1, r.resolver.resolves)
        assertEquals(1, r.freedCount)
    }

    @Test fun afterBusyRetriesAPortalLinkReResolvesOnceThenRefuses() = rig { r ->
        r.refuseEverything(403)
        r.resolver.remintablePlaylists += playlist
        val tile = r.tile()
        tile.begin(channel)
        tick(60_000)
        // Four busy opens, then exactly one more after a fresh link.
        assertEquals(5, r.provider.opensOf(r.host))
        assertEquals(2, r.resolver.resolves)
        assertEquals(TileStatus.Message(UiText.Res(R.string.multiview_provider_refused)), tile.status)
        assertEquals(1, r.refusedCalls)
    }

    @Test fun aBusyCodeThatIsNotRemintableIsRefusedWithoutAReResolve() = rig { r ->
        r.refuseEverything(403)
        val tile = r.tile()
        tile.begin(channel)
        tick(60_000)
        assertEquals(4, r.provider.opensOf(r.host))
        assertEquals(1, r.resolver.resolves)
        assertEquals(TileStatus.Message(UiText.Res(R.string.multiview_provider_refused)), tile.status)
    }

    @Test fun a404ReResolvesOnceThenShowsTheMappedError() = rig { r ->
        r.resolver.remintablePlaylists += playlist
        r.factory.default = Outcome.Fail(refusalError(404))
        val tile = r.tile()
        tile.begin(channel)
        tick(60_000)
        assertEquals(2, r.resolver.resolves)
        assertEquals(2, r.factory.players.sumOf { it.openedHosts.size })
        assertEquals(TileStatus.Message(UiText.Res(R.string.multiview_error_not_found)), tile.status)
        assertEquals(0, r.refusedCalls)
    }

    @Test fun a404WithNothingToReMintShowsTheMappedErrorAtOnce() = rig { r ->
        r.factory.default = Outcome.Fail(refusalError(404))
        val tile = r.tile()
        tile.begin(channel)
        tick(60_000)
        assertEquals(1, r.resolver.resolves)
        assertEquals(TileStatus.Message(UiText.Res(R.string.multiview_error_not_found)), tile.status)
    }

    @Test fun aReconnectNeverHoldsTwoConnectionsForOneTile() = rig { r ->
        // A stream that never delivers: reconnected after the stall wait, each time after closing the old one.
        r.resolver.remintablePlaylists += playlist
        r.factory.default = Outcome.Hang
        val tile = r.tile()
        tile.begin(channel)
        tick(Tile.STALL_AFTER_MS + 1_000)
        runCurrent()
        assertEquals(2, r.provider.opensOf(r.host))
        assertEquals(1, r.provider.maxOf(r.host))
        // A link that expires while it plays is re-minted after the old connection is closed.
        r.factory.players.last().fireReady()
        r.factory.players.last().fireError(refusalError(410))
        tick(1_000)
        assertEquals(3, r.provider.opensOf(r.host))
        assertEquals(1, r.provider.maxOf(r.host))
        assertEquals(1, r.factory.live.size)
    }

    @Test fun everyReopenReleasesTheOldPlayerBeforeBuildingTheNext() = rig { r ->
        r.factory.default = Outcome.Fail(networkError())
        val tile = r.tile()
        tile.begin(channel)
        tick(60_000)
        val flow = r.factory.events.filter { it == "create" || it == "open" || it == "release" }
        assertEquals(
            listOf("create", "open", "release", "create", "open", "release", "create", "open", "release"),
            flow,
        )
        assertTrue(tile.status is TileStatus.Message)
    }

    @Test fun aSilentStreamFreesItsSlotWhenTheTriesAreSpent() = rig { r ->
        r.factory.default = Outcome.Hang
        val tile = r.tile()
        tile.begin(channel)
        tick(120_000)
        assertEquals(TileStatus.Message(UiText.Res(R.string.multiview_picture_not_started)), tile.status)
        assertEquals(1, r.freedCount)
        assertEquals(0, r.provider.openNow(r.host))
        assertTrue(r.factory.live.isEmpty())
        assertEquals(3, r.provider.opensOf(r.host))
        assertEquals(1, r.provider.maxOf(r.host))
    }

    @Test fun aSlowFirstConnectWithinTheDeadlineIsNotTouched() = rig { r ->
        r.factory.default = Outcome.Hang
        val tile = r.tile()
        tile.begin(channel)
        tick(10_000)
        assertEquals(TileStatus.Connecting, tile.status)
        r.factory.players.single().fireReady()
        tick(120_000)
        assertEquals(TileStatus.Playing, tile.status)
        assertEquals(1, r.provider.opensOf(r.host))
        assertEquals(0, r.freedCount)
    }

    @Test fun aPictureThatPlayedThenBuffersForTenSecondsIsNotReconnected() = rig { r ->
        r.factory.default = Outcome.Hang
        val tile = r.tile()
        tile.begin(channel)
        runCurrent()
        r.factory.players.single().fireReady()
        tick(10_000)
        tick(120_000)
        assertEquals(1, r.provider.opensOf(r.host))
        assertEquals(TileStatus.Playing, tile.status)
        assertEquals(0, r.freedCount)
    }

    @Test fun aTileReleasedDuringABusyWaitOpensNothingMore() = rig { r ->
        r.refuseEverything(458)
        val tile = r.tile()
        tile.begin(channel)
        runCurrent()
        assertEquals(1, r.provider.opensOf(r.host))
        tile.release()
        tick(60_000)
        assertEquals(1, r.provider.opensOf(r.host))
        assertEquals(1, r.freedCount)
        assertEquals(0, r.refusedCalls)
    }

    @Test fun aThrowingPlayerFactoryFailsTheTileAndFreesTheSlot() = rig { r ->
        r.factory.createFails = IllegalStateException("no decoder")
        val tile = r.tile()
        tile.begin(channel)
        tick(10_000)
        assertEquals(TileStatus.Message(UiText.Res(R.string.multiview_error_cant_open)), tile.status)
        assertEquals(1, r.freedCount)
        assertEquals(0, r.provider.totalOpens)
    }

    @Test fun aThrowingOpenFailsTheTileAndFreesTheSlot() = rig { r ->
        r.factory.openFails = IllegalStateException("bad source")
        val tile = r.tile()
        tile.begin(channel)
        tick(10_000)
        assertEquals(TileStatus.Message(UiText.Res(R.string.multiview_error_cant_open)), tile.status)
        assertEquals(1, r.freedCount)
        assertTrue(r.factory.live.isEmpty())
        assertEquals(0, r.provider.openNow(r.host))
    }

    @Test fun aThrowingEvictionFailsTheTileAndFreesTheSlot() = rig { r ->
        r.evictFails = IllegalStateException("pool")
        val tile = r.tile()
        tile.begin(channel)
        tick(10_000)
        assertEquals(TileStatus.Message(UiText.Res(R.string.multiview_error_cant_open)), tile.status)
        assertEquals(1, r.freedCount)
        assertEquals(0, r.provider.totalOpens)
    }

    @Test fun aThrowingLearnRefusalIsContained() = rig { r ->
        r.hookFails = IllegalStateException("db")
        r.refuseEverything(458)
        val tile = r.tile()
        tile.begin(channel)
        tick(60_000)
        assertEquals(TileStatus.Message(UiText.Res(R.string.multiview_provider_refused)), tile.status)
        assertEquals(1, r.freedCount)
    }

    @Test fun aThrowingReleaseStillEndsTheTile() = rig { r ->
        val tile = r.tile()
        tile.begin(channel)
        runCurrent()
        r.factory.players.single().releaseFails = true
        tile.release()
        assertEquals(1, r.freedCount)
        assertTrue(tile.released)
    }

    @Test fun retriesAreGivenBackAfterAHealthyRun() = rig { r ->
        r.factory.default = Outcome.Hang
        val tile = r.tile()
        tile.begin(channel)
        runCurrent()
        r.factory.players.last().fireReady()
        tick(Tile.HEALTHY_AFTER_MS + 1)
        r.factory.players.last().fireError(networkError())
        tick(1_000)
        // A drop after a long run is a start failure again: it opened once more.
        assertEquals(2, r.provider.opensOf(r.host))
        assertEquals(TileStatus.Connecting, tile.status)
    }

    @Test fun theSlotIsKeptAcrossReconnects() = rig { r ->
        r.factory.default = Outcome.Hang
        val tile = r.tile()
        tile.begin(channel)
        tick(Tile.STALL_AFTER_MS + 5_000)
        assertEquals(0, r.freedCount)
        assertFalse(tile.released)
    }

    @Test fun startFailureRetriesTwiceThenShowsTheMessage() = rig { r ->
        r.factory.default = Outcome.Fail(networkError())
        val tile = r.tile()
        tile.begin(channel)
        runCurrent()
        assertEquals(1, r.provider.opensOf(r.host))
        tick(999)
        assertEquals(1, r.provider.opensOf(r.host))
        tick(1)
        assertEquals(2, r.provider.opensOf(r.host))
        tick(2_499)
        assertEquals(2, r.provider.opensOf(r.host))
        tick(1)
        assertEquals(3, r.provider.opensOf(r.host))
        assertEquals(TileStatus.Message(UiText.Res(R.string.multiview_error_unreachable)), tile.status)
        assertEquals(0, r.refusedCalls)
        assertTrue(r.factory.live.isEmpty())
        assertEquals(1, r.provider.maxOf(r.host))
        assertEquals(0, r.provider.openNow(r.host))
    }

    @Test fun aStreamThatPlayedLongerThanTheGraceIsNotRetried() = rig { r ->
        r.factory.default = Outcome.Hang
        val tile = r.tile()
        tile.begin(channel)
        runCurrent()
        r.factory.players.single().fireReady()
        tick(Tile.START_GRACE_MS + 1)
        r.factory.players.single().fireError(networkError())
        runCurrent()
        assertEquals(1, r.provider.opensOf(r.host))
        assertEquals(TileStatus.Message(UiText.Res(R.string.multiview_error_unreachable)), tile.status)
    }

    @Test fun messageNeverContainsTheAddress() = rig { r ->
        val marker = "secretmarker"
        r.resolver.marker = marker
        r.factory.default = Outcome.Fail(refusalError(500, marker))
        val tile = r.tile()
        tile.begin(channel)
        tick(60_000)
        val shown = listOf(tile.status.toString(), tile.toString(), tile.name.toString().replace("Channel Name", ""))
        for (text in shown) assertFalse(text, text.contains(marker))
        assertTrue(tile.status is TileStatus.Message)
        assertTrue((tile.status as TileStatus.Message).text is UiText.Res)

        val failing = Rig(this)
        failing.resolver.failWith = IllegalStateException("could not open https://$marker.example.test/x")
        val other = failing.tile()
        other.begin(channel)
        tick(60_000)
        assertEquals(TileStatus.Message(UiText.Res(R.string.multiview_error_cant_open)), other.status)
        assertFalse(other.status.toString().contains(marker))
    }

    @Test fun hlsFallbackHappensOnce() = rig { r ->
        val notRecognised = PlaybackException(
            null,
            UnrecognizedInputFormatException("unknown", Uri.parse("https://x.example.test/y")),
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        )
        r.factory.default = Outcome.Fail(notRecognised)
        val tile = r.tile()
        tile.begin(channel)
        tick(60_000)
        assertEquals(listOf(false, true), r.factory.players.flatMap { it.openedAsHls })
        assertEquals(1, r.provider.maxOf(r.host))
        assertEquals(1, r.resolver.resolves)
        assertTrue(tile.status is TileStatus.Message)
    }

    @Test fun cancellationIsNotAnError() = rig { r ->
        r.resolver.hangForever = true
        val tile = r.tile()
        tile.begin(channel)
        runCurrent()
        tile.release()
        runCurrent()
        assertEquals(TileStatus.Connecting, tile.status)
        assertTrue(r.changes.none { it is TileStatus.Message })
    }

    @Test fun settlesEightSecondsAfterItBeganToOpen() = rig { r ->
        r.factory.default = Outcome.Hang
        val tile = r.tile()
        tile.begin(channel)
        tick(Tile.SETTLE_AFTER_MS - 1)
        assertFalse(tile.settled.isCompleted)
        tick(1)
        assertTrue(tile.settled.isCompleted)
    }

    @Test fun theIdleConnectionsAreClearedBeforeEveryOpen() = rig { r ->
        r.refuseEverything(458)
        val tile = r.tile()
        tile.begin(channel)
        tick(60_000)
        assertEquals(r.provider.opensOf(r.host), r.evictions)
    }

    @Test fun anEventFromAClosedOpenIsIgnored() = rig { r ->
        r.factory.default = Outcome.Hang
        r.refuseEverything(458)
        val tile = r.tile()
        tile.begin(channel)
        runCurrent()
        val player = r.factory.players.single()
        // During the wait before the next open the old player says it is ready: it must not mark the tile Playing.
        player.fireReady()
        assertEquals(TileStatus.Connecting, tile.status)
        assertFalse(tile.settled.isCompleted)
    }

    // A picture that played and then stopped moving

    @Test fun aFrozenPictureIsReconnectedOnceAfterFifteenSeconds() = rig { r ->
        val tile = r.tile()
        tile.begin(channel)
        runCurrent()
        val first = r.factory.players.single()
        first.frozen = true
        tick(Tile.FREEZE_AFTER_MS - 1)
        assertEquals(1, r.factory.players.size)
        tick(1)
        assertEquals(2, r.factory.players.size)
        assertTrue(first.released)
        assertEquals(TileStatus.Playing, tile.status)
        assertEquals(1, r.provider.maxOf(r.host))
        assertEquals(0, r.freedCount)
    }

    @Test fun aTenSecondBufferingPauseIsNotReconnected() = rig { r ->
        val tile = r.tile()
        tile.begin(channel)
        runCurrent()
        val player = r.factory.players.single()
        player.frozen = true
        tick(10_000)
        player.frozen = false
        tick(120_000)
        assertEquals(1, r.factory.players.size)
        assertEquals(TileStatus.Playing, tile.status)
    }

    @Test fun aSecondFreezeInsideTheHealthyWindowFailsTheTile() = rig { r ->
        val tile = r.tile()
        tile.begin(channel)
        runCurrent()
        r.factory.players.single().frozen = true
        tick(Tile.FREEZE_AFTER_MS)
        val second = r.factory.players.last()
        assertEquals(2, r.factory.players.size)
        second.frozen = true
        tick(Tile.FREEZE_AFTER_MS)
        assertEquals(TileStatus.Message(UiText.Res(R.string.multiview_picture_not_started)), tile.status)
        assertEquals(1, r.freedCount)
        assertTrue(second.released)
        assertEquals(2, r.factory.players.size)
        assertEquals(0, r.provider.openNow(r.host))
    }

    @Test fun afterAHealthyMinuteAFreezeIsReconnectedAgain() = rig { r ->
        val tile = r.tile()
        tile.begin(channel)
        runCurrent()
        r.factory.players.single().frozen = true
        tick(Tile.FREEZE_AFTER_MS)
        tick(Tile.HEALTHY_AFTER_MS + 1_000)
        r.factory.players.last().frozen = true
        tick(Tile.FREEZE_AFTER_MS)
        assertEquals(3, r.factory.players.size)
        assertEquals(TileStatus.Playing, tile.status)
    }

    @Test fun aReconnectAfterAFreezeThatNeverPlaysStillGivesUp() = rig { r ->
        val tile = r.tile()
        tile.begin(channel)
        runCurrent()
        r.factory.players.single().frozen = true
        r.factory.default = Outcome.Hang
        tick(Tile.FREEZE_AFTER_MS)
        tick(180_000)
        assertEquals(TileStatus.Message(UiText.Res(R.string.multiview_picture_not_started)), tile.status)
        assertEquals(1, r.freedCount)
        assertEquals(0, r.provider.openNow(r.host))
        assertTrue(r.factory.live.isEmpty())
    }

    // Nothing is released from inside the player's own callback

    @Test fun thePlayerCallbackReturnsBeforeThePlayerIsReleased() = rig { r ->
        r.factory.default = Outcome.Hang
        val tile = r.tile()
        tile.begin(channel)
        runCurrent()
        val player = r.factory.players.single()
        player.fireError(networkError())
        assertFalse("released inside its own callback", player.released)
        runCurrent()
        assertTrue(player.released)
        assertEquals(TileStatus.Connecting, tile.status)
    }

    @Test fun aDecoderFailureReleasesAfterTheCallbackToo() = rig { r ->
        val tile = r.tile()
        tile.begin(channel)
        runCurrent()
        val player = r.factory.players.single()
        player.fireError(decoderError())
        assertFalse(player.released)
        assertEquals(TileStatus.Playing, tile.status)
        runCurrent()
        assertTrue(player.released)
        assertEquals(1, r.decoderFailures)
        assertEquals(TileStatus.Message(UiText.Res(R.string.multiview_no_more_pictures)), tile.status)
    }

    @Test fun aBusyRefusalReleasesAfterTheCallbackToo() = rig { r ->
        r.factory.default = Outcome.Hang
        val tile = r.tile()
        tile.begin(channel)
        runCurrent()
        val player = r.factory.players.single()
        player.fireError(refusalError(458))
        assertFalse(player.released)
        runCurrent()
        assertTrue(player.released)
    }

    @Test fun anErrorOfAPlayerReleasedBeforeTheNextTurnIsDropped() = rig { r ->
        r.factory.default = Outcome.Hang
        val tile = r.tile()
        tile.begin(channel)
        runCurrent()
        val player = r.factory.players.single()
        player.fireError(decoderError())
        tile.release()
        runCurrent()
        assertEquals(0, r.decoderFailures)
        assertEquals(1, r.freedCount)
    }

    // A picture that is ready and never draws

    @Test fun aSilentPictureFailsWhenAnotherHasDrawn() = rig { r ->
        r.factory.default = Outcome.ReadyNoFrame
        r.otherHasRendered = true
        val tile = r.tile()
        tile.begin(channel)
        runCurrent()
        tick(PlayerPicture.NO_FRAME_MS - 1)
        assertEquals(TileStatus.Playing, tile.status)
        tick(1)
        assertEquals(1, r.decoderFailures)
        assertEquals(TileStatus.Message(UiText.Res(R.string.multiview_no_more_pictures)), tile.status)
        assertEquals(1, r.freedCount)
    }

    @Test fun aSilentPictureIsLeftAloneWhileNoOtherHasDrawn() = rig { r ->
        r.factory.default = Outcome.ReadyNoFrame
        val tile = r.tile()
        tile.begin(channel)
        runCurrent()
        tick(60_000)
        assertEquals(TileStatus.Playing, tile.status)
        assertEquals(0, r.decoderFailures)
    }

    @Test fun aPictureThatDrawsIsNeverSilent() = rig { r ->
        r.otherHasRendered = true
        val tile = r.tile()
        tile.begin(channel)
        runCurrent()
        tick(60_000)
        assertEquals(TileStatus.Playing, tile.status)
        assertEquals(0, r.decoderFailures)
    }

    @Test fun aTileIsMadeMutedAndRemembersItsSoundAcrossReconnects() = rig { r ->
        val tile = r.tile()
        tile.setSound(true)
        tile.begin(channel)
        runCurrent()
        r.factory.players.single().fireError(networkError())
        runCurrent()
        tick(Tile.START_RETRY_DELAYS_MS[0])
        assertEquals(listOf(true), r.factory.players.first().soundCalls)
        assertEquals(listOf(true), r.factory.players.last().soundCalls)
    }

    @Test fun aPictureThePlayerPausedItselfIsNeverReconnectedForIt() = rig { r ->
        val tile = r.tile()
        tile.begin(channel)
        runCurrent()
        val player = r.factory.players.single()
        player.wantsPlay = false
        player.frozen = true
        tick(120_000)
        assertEquals(1, r.factory.players.size)
        assertEquals(TileStatus.Playing, tile.status)
        // Playing again, it can freeze like any other.
        player.wantsPlay = true
        tick(Tile.FREEZE_AFTER_MS + 1_000)
        assertEquals(2, r.factory.players.size)
    }
}
