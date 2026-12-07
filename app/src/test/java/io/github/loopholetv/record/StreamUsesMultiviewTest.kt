package io.github.loopholetv.record

import androidx.media3.common.Player
import io.github.loopholetv.cast.CastControls
import io.github.loopholetv.cast.CastState
import io.github.loopholetv.cast.StopReason
import io.github.loopholetv.data.db.ChannelEntity
import io.github.loopholetv.data.db.RecordingReason
import io.github.loopholetv.player.Playback
import io.github.loopholetv.player.PlaybackState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class StreamUsesMultiviewTest {
    private val idle = object : Playback {
        override val player: Player get() = error("not used")
        override val state: StateFlow<PlaybackState> = MutableStateFlow(PlaybackState.Idle)
        override fun play(channel: ChannelEntity) = Unit
        override fun stop() = Unit
    }
    private val cast = object : CastControls {
        override val state: StateFlow<CastState> = MutableStateFlow(CastState.Off)
        override fun startCasting() = Unit
        override fun stopCasting(reason: StopReason) = Unit
    }
    private val runs = MutableStateFlow<Map<Long, ActiveRecording>>(emptyMap())
    private val runner = object : RecordingRuns {
        override val active = runs
        override var runGate: suspend (id: Long, fromArchive: Boolean) -> Unit = { _, _ -> }
        override suspend fun begin(id: Long, fromArchive: Boolean) = Unit
        override suspend fun stop(id: Long, reason: RecordingReason) = Unit
        override suspend fun recover() = Unit
    }

    @Test fun tilesAreListedBesideRecordings() = runTest {
        runs.value = mapOf(1L to ActiveRecording(1, 10, 10, "a.example.test", "f", "s", true))
        val tiles = listOf(StreamUse("a.example.test", Use.MULTIVIEW, 11), StreamUse("b.example.test", Use.MULTIVIEW, 12))
        val now = StreamUses(idle, cast, runner, hostOfChannel = { null }, tiles = { tiles }).current()
        assertEquals(listOf(Use.RECORDING, Use.MULTIVIEW, Use.MULTIVIEW), now.map { it.what })
        assertEquals(listOf<Long?>(10, 11, 12), now.map { it.channelId })
    }

    @Test fun defaultTilesAreEmpty() = runTest {
        assertEquals(emptyList<StreamUse>(), StreamUses(idle, cast, runner, hostOfChannel = { null }).current())
    }

    @Test fun noPlayerEntryWhileOnlyTilesPlay() = runTest {
        val tiles = listOf(StreamUse("a.example.test", Use.MULTIVIEW, 11))
        val now = StreamUses(idle, cast, runner, hostOfChannel = { "a.example.test" }, tiles = { tiles }).current()
        assertEquals(listOf(Use.MULTIVIEW), now.map { it.what })
    }
}
