package io.github.loopholetv.multiview

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.mediacodec.MediaCodecRenderer
import io.github.loopholetv.data.db.ChannelEntity
import io.github.loopholetv.data.db.channel
import io.github.loopholetv.player.Playback
import io.github.loopholetv.player.PlaybackState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.yield

/** Moves virtual time on and runs everything due by then, including what is due exactly at its end. */
suspend fun TestScope.advance(ms: Long) {
    testScheduler.advanceTimeBy(ms)
    testScheduler.runCurrent()
}

class GridPlayback(private val events: MutableList<String>) : Playback {
    override val player: Player get() = error("not used")
    override val state: StateFlow<PlaybackState> = MutableStateFlow(PlaybackState.Idle)
    override fun play(channel: ChannelEntity) = Unit
    override fun stop() {
        events += "stop"
    }

    override suspend fun endBuffer() {
        yield()
        events += "endBuffer"
    }
}

/** Recordings as rows the test edits; every save of a position is noted. */
class FakeRecordingSource : RecordingTileSource {
    private val rows = mutableMapOf<Long, MutableStateFlow<RecordingInfo?>>()
    val saved = mutableListOf<Pair<Long, Long>>()

    fun row(id: Long): MutableStateFlow<RecordingInfo?> = rows.getOrPut(id) { MutableStateFlow(null) }

    override fun observe(id: Long): Flow<RecordingInfo?> = row(id)

    override suspend fun savePosition(id: Long, positionMs: Long) {
        saved += id to positionMs
    }
}

fun recordingInfo(
    positionMs: Long = 0,
    finishedLengthMs: Long? = 600_000,
    inProgress: Boolean = false,
    title: String = "Programme title",
    url: String? = "http://127.0.0.1:4000/r/secrettoken/file/5",
    lock: RecordingLock = RecordingLock(1, "k5", "Name 5"),
) = RecordingInfo(title, url, positionMs, if (inProgress) null else finishedLengthMs, inProgress, lock)

/** The PIN state and lock lookups as the test sets them; every lookup is counted. */
class FakeLocks(private val events: MutableList<String> = mutableListOf()) : TileLocks {
    /** Channel keys that are locked (a channel is locked only while [pin] is true). */
    val lockedKeys = mutableSetOf<String>()

    /** Recording lock identities, by channel key, that are locked. */
    val lockedRecordingKeys = mutableSetOf<String>()

    /** True while the PIN is not entered. */
    val pin = MutableStateFlow(false)
    var failLookups = false
    var lookups = 0

    override val pinLocked: Flow<Boolean> get() = pin

    override suspend fun channelLocked(playlistId: Long, key: String): Boolean {
        lookups++
        events += "lock"
        if (failLookups) throw java.io.IOException("lookup failed")
        return pin.value && key in lockedKeys
    }

    override suspend fun recordingLocked(lock: RecordingLock): Boolean {
        lookups++
        events += "lock"
        if (failLookups) throw java.io.IOException("lookup failed")
        return pin.value && lock.channelKey in lockedRecordingKeys
    }
}

fun decoderError(): PlaybackException = PlaybackException(null, null, PlaybackException.ERROR_CODE_DECODER_INIT_FAILED)

fun formatUnsupportedError(): PlaybackException =
    PlaybackException(null, null, PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED)

private fun format(mime: String): Format = Format.Builder().setSampleMimeType(mime).build()

/** A renderer failure for a video format: no decoder was available for it at all. */
fun noDecoderError(mime: String = MimeTypes.VIDEO_H264): PlaybackException {
    val cause = MediaCodecRenderer.DecoderInitializationException(format(mime), null, false, -49999)
    return ExoPlaybackException.createForRenderer(
        cause, "video", 0, format(mime), androidx.media3.common.C.FORMAT_HANDLED, false,
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
    )
}

fun rendererFormatError(code: Int, mime: String): PlaybackException = ExoPlaybackException.createForRenderer(
    RuntimeException("renderer"), "renderer", 0, format(mime), androidx.media3.common.C.FORMAT_HANDLED, false, code,
)

fun audioDecoderError(): PlaybackException =
    rendererFormatError(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, MimeTypes.AUDIO_AAC)

/** A grid on counting fakes: provider, resolver, claims, players, recordings. */
class GridRig(val test: TestScope, cap: Int = 4, limit: Int = 4, otherHostFrom: Long = Long.MAX_VALUE) {
    val events = mutableListOf<String>()
    val provider = CountingProvider()
    val resolver = FakeResolver()
    val factory = FakeTilePlayerFactory(provider, test.backgroundScope, events = events)
    val claims = TestClaims(hostOf = { resolver.hostOf(it.playlistId) }, events = events)
    val playback = GridPlayback(events)
    val recordings = FakeRecordingSource()
    val locks = FakeLocks(events)

    /** Makes the channel lookup throw, as a failing database would. */
    var channelFails = false
    val softwareDecoders = mutableSetOf<String>()
    val channels: Map<Long, ChannelEntity> = (1L..8L).associateWith { id ->
        channel(if (id >= otherHostFrom) 2 else 1, "k$id", id.toInt(), name = "Name $id").copy(id = id)
    }
    val decoders = DecoderBudget(DecoderEnv(maxInstancesForMime = cap, lowRam = false, heapClassMb = 256, api = 28, coversFullHd30 = null))
    val host = resolver.hostOf(1)
    val controller = MultiviewController(
        scope = test.backgroundScope,
        claims = claims,
        resolver = resolver,
        tileFactory = factory,
        decoderBudget = decoders,
        playback = playback,
        channelOf = {
            if (channelFails) throw java.io.IOException("lookup failed")
            channels[it]
        },
        hostOf = { resolver.hostOf(it.playlistId) },
        evictPlayerIdle = {
            yield()
            events += "evictPlayer"
        },
        evictTileIdle = {
            yield()
            events += "evictTile"
        },
        clockMs = { test.testScheduler.currentTime },
        recordings = recordings,
        softwareDecoderExists = { it in softwareDecoders },
        locks = locks,
    ).also { claims.uses = it::uses }

    init {
        claims.limit[host] = limit
        claims.limit[resolver.hostOf(2)] = limit
    }

    fun live(id: Long) = TileSource.Live(id, channels.getValue(id).playlistId)

    val statuses: List<TileStatus> get() = controller.ui.value.tiles.map { it.status }

    /** Opens channel 1 and adds channels 2 to [count], letting everything settle. */
    suspend fun enter(count: Int) {
        controller.open(channels.getValue(1))
        for (id in 2L..count.toLong()) controller.add(live(id))
        test.runCurrent()
    }

    /** Shows a recording as a row and adds its picture. */
    suspend fun addRecording(id: Long, info: RecordingInfo = recordingInfo()) {
        recordings.row(id).value = info
        controller.add(TileSource.Recording(id))
        test.runCurrent()
    }
}
