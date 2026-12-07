package io.github.loopholetv.multiview

import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import io.github.loopholetv.data.db.ChannelEntity
import io.github.loopholetv.player.ResolvedStream
import io.github.loopholetv.player.StreamResolver
import io.github.loopholetv.record.StreamUse
import io.github.loopholetv.record.TileClaim
import io.github.loopholetv.record.Use
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.withContext
import java.net.URI
import kotlin.coroutines.ContinuationInterceptor

/**
 * What a provider sees: connections opened and closed per host, how many are open now and the most that were
 * open at once. A host with a real limit refuses an open beyond it, as a provider does.
 */
class CountingProvider {
    val opens = mutableMapOf<String, Int>()
    val closes = mutableMapOf<String, Int>()
    val refused = mutableMapOf<String, Int>()
    private val now = mutableMapOf<String, Int>()
    val max = mutableMapOf<String, Int>()

    /** How many connections each host really gives; a host not listed gives any number. */
    val realLimit = mutableMapOf<String, Int>()

    fun openNow(host: String): Int = now[host] ?: 0

    fun opensOf(host: String): Int = opens[host] ?: 0

    fun maxOf(host: String): Int = max[host] ?: 0

    /** Counts an attempt to connect; false when the provider refuses it (nothing is then held). */
    fun open(host: String): Boolean {
        opens[host] = opensOf(host) + 1
        if (openNow(host) >= (realLimit[host] ?: Int.MAX_VALUE)) {
            refused[host] = (refused[host] ?: 0) + 1
            return false
        }
        now[host] = openNow(host) + 1
        max[host] = maxOf(maxOf(host), openNow(host))
        return true
    }

    fun close(host: String) {
        closes[host] = (closes[host] ?: 0) + 1
        now[host] = (openNow(host) - 1).coerceAtLeast(0)
    }

    val totalOpens: Int get() = opens.values.sum()
}

/** A busy refusal as the player reports it, carrying a marker where an address would be. */
fun refusalError(code: Int, marker: String = "refusal"): PlaybackException = PlaybackException(
    "request to https://$marker.example.test/x failed",
    HttpDataSource.InvalidResponseCodeException(code, null, null, emptyMap(), DataSpec(android.net.Uri.parse("https://$marker.example.test/x")), ByteArray(0)),
    PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
)

fun networkError(): PlaybackException = PlaybackException(null, null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)

/** A player that talks to a [CountingProvider] and is driven by the test. */
class FakeTilePlayer(
    private val provider: CountingProvider,
    private val scope: CoroutineScope,
    private val factory: FakeTilePlayerFactory,
) : TilePlayer {
    override var listener: TilePlayerListener? = null
    override val player: Player? = null

    var released = false
        private set
    private var heldHost: String? = null
    val openedHosts = mutableListOf<String>()
    val openedAsHls = mutableListOf<Boolean>()
    var closeCalls = 0
        private set

    val holdsConnection: Boolean get() = heldHost != null

    /** What the player was told about sound, in order. */
    val soundCalls = mutableListOf<Boolean>()

    /** Whether this player is heard, and holds audio focus, now. */
    var audioFocus = false
        private set
    var audioDisabled = false
        private set
    var paused = false
        private set
    val pauseCalls = mutableListOf<Boolean>()
    val recordingOpens = mutableListOf<Pair<String, Long>>()

    /** Whether the stream has video; an audio-only channel has none. */
    var hasVideo = true

    /** Time as the test's scheduler counts it. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun now(): Long = (scope.coroutineContext[ContinuationInterceptor] as? TestDispatcher)?.scheduler?.currentTime ?: 0L

    private var position = 0L
    private var positionAt = now()

    /** A frozen player's position stops moving, as a stalled stream's does. */
    var frozen = false
        set(value) {
            syncPosition()
            field = value
        }

    private fun syncPosition() {
        val t = now()
        if (!frozen) position += t - positionAt
        positionAt = t
    }

    override fun positionMs(): Long {
        syncPosition()
        return position
    }

    override fun hasVideoTrack(): Boolean = hasVideo

    /** Whether a video track the renderers can show was selected. */
    var supportedVideo = true
    var videoMime: String? = "video/avc"

    /** Whether the player is in READY; a re-buffering one is not. */
    var ready = true

    /** Whether playWhenReady is set; false for a player the system paused. */
    var wantsPlay = true

    override fun hasSupportedVideoTrack(): Boolean = supportedVideo

    override fun videoMimeType(): String? = videoMime

    override fun wantsToPlay(): Boolean = wantsPlay

    override fun isRenderingReady(): Boolean = ready && wantsPlay

    override fun setSound(on: Boolean) {
        soundCalls += on
        audioFocus = on
        factory.noteFocus()
    }

    override fun disableAudio() {
        audioDisabled = true
    }

    /** The video limits this player was given, in order, and whether it had opened anything at the time. */
    val maxVideoCalls = mutableListOf<Pair<Int, Int>>()
    val maxVideoBeforeOpen = mutableListOf<Boolean>()
    private var opens = 0

    override fun setMaxVideo(width: Int, height: Int) {
        maxVideoCalls += width to height
        maxVideoBeforeOpen += (opens == 0)
    }

    override fun setPaused(paused: Boolean) {
        this.paused = paused
        pauseCalls += paused
    }

    override fun openRecording(url: String, startMs: Long) {
        check(!released) { "opened after release" }
        opens++
        factory.events += "open"
        factory.openFails?.let { throw it }
        recordingOpens += url to startMs
        position = startMs
        positionAt = now()
        frozen = factory.newPlayersFrozen
        val outcome = factory.nextOutcome()
        scope.launch {
            when (outcome) {
                is Outcome.Fail -> listener?.onError(outcome.error)
                Outcome.Ready -> {
                    listener?.onReady()
                    listener?.onRenderedFirstFrame()
                }
                Outcome.ReadyNoFrame -> listener?.onReady()
                Outcome.Hang -> Unit
            }
        }
    }

    fun fireEnded() {
        listener?.onEnded()
    }

    override fun open(stream: ResolvedStream, mediaId: String, asHls: Boolean) {
        check(!released) { "opened after release" }
        opens++
        factory.events += "open"
        factory.openFails?.let { throw it }
        val host = URI(stream.url).host
        frozen = factory.newPlayersFrozen
        openedHosts += host
        openedAsHls += asHls
        // A second open without a close holds a second connection, which is what the provider then counts.
        val accepted = provider.open(host)
        if (accepted) heldHost = host
        val outcome = factory.nextOutcome()
        scope.launch {
            when {
                !accepted -> listener?.onError(refusalError(factory.refusalCode))
                outcome is Outcome.Fail -> listener?.onError(outcome.error)
                outcome is Outcome.Ready -> {
                    listener?.onReady()
                    listener?.onRenderedFirstFrame()
                }
                outcome is Outcome.ReadyNoFrame -> listener?.onReady()
                else -> Unit
            }
        }
    }

    /** Releasing closes the connection before it returns, as a real player's release does. */
    override fun release() {
        if (released) return
        factory.events += "release"
        closeCalls++
        heldHost?.let { provider.close(it) }
        heldHost = null
        released = true
        if (releaseFails) throw IllegalStateException("release failed")
    }

    var releaseFails = false

    fun fireReady() {
        listener?.onReady()
    }

    fun fireFirstFrame() {
        listener?.onRenderedFirstFrame()
    }

    fun fireError(error: PlaybackException) {
        listener?.onError(error)
    }
}

sealed interface Outcome {
    /** Becomes Ready and draws a frame. */
    data object Ready : Outcome

    /** Never answers. */
    data object Hang : Outcome

    /** Becomes Ready and never draws a frame. */
    data object ReadyNoFrame : Outcome

    data class Fail(val error: PlaybackException) : Outcome
}

class FakeTilePlayerFactory(
    private val provider: CountingProvider,
    private val scope: CoroutineScope,
    /** Outcomes of the opens in order; once used up, [default] applies. */
    val script: ArrayDeque<Outcome> = ArrayDeque(),
    var default: Outcome = Outcome.Ready,
    var refusalCode: Int = 458,
    val events: MutableList<String> = mutableListOf(),
) : TilePlayerFactory {
    val players = mutableListOf<FakeTilePlayer>()

    /** The most players that held audio focus at the same moment. */
    var maxFocusHolders = 0
        private set

    /** Whether the players created from now on start with a frozen position. */
    var newPlayersFrozen = false

    fun noteFocus() {
        maxFocusHolders = maxOf(maxFocusHolders, players.count { !it.released && it.audioFocus })
    }

    /** When set, building a player or opening on it throws. */
    var createFails: Exception? = null
    var openFails: Exception? = null

    override fun create(): TilePlayer = FakeTilePlayer(provider, scope, this).also {
        events += "create"
        createFails?.let { throw it }
        players += it
    }

    fun nextOutcome(): Outcome = script.removeFirstOrNull() ?: default

    val live: List<FakeTilePlayer> get() = players.filter { !it.released }
}

/** Resolves channels to `https://<host>/…`, one host per playlist, and counts what it was asked. */
class FakeResolver : StreamResolver {
    var resolves = 0
    val resolvedChannels = mutableListOf<Long>()
    var keepAlives = 0
    val remintablePlaylists = mutableSetOf<Long>()
    var failWith: Exception? = null

    /** Makes every resolve wait for ever, but cancellably. */
    var hangForever = false
    var marker = "streamsecret"

    /** When set for a channel id, its resolve waits for the gate and ignores cancellation. */
    val gates = mutableMapOf<Long, CompletableDeferred<Unit>>()

    fun hostOf(playlistId: Long) = "p$playlistId.example.test"

    override suspend fun resolve(channel: ChannelEntity): ResolvedStream {
        resolves++
        resolvedChannels += channel.id
        if (hangForever) kotlinx.coroutines.awaitCancellation()
        gates[channel.id]?.let { gate -> withContext(NonCancellable) { gate.await() } }
        failWith?.let { throw it }
        return ResolvedStream("https://${hostOf(channel.playlistId)}/live/${channel.id}.ts?token=$marker", "ua", emptyMap())
    }

    override suspend fun keepAlive(channel: ChannelEntity) {
        keepAlives++
        kotlinx.coroutines.awaitCancellation()
    }

    override suspend fun canRemint(channel: ChannelEntity): Boolean = channel.playlistId in remintablePlaylists
}

/**
 * The count of live pictures per host as the coordinator keeps it: recordings and pictures against a limit, the
 * lowest limit a provider taught, and a note of what was asked. [uses] is the grid's own list.
 */
class TestClaims(
    private val hostOf: (ChannelEntity) -> String,
    val limit: MutableMap<String, Int> = mutableMapOf(),
    val recordings: MutableMap<String, Int> = mutableMapOf(),
    var limitIsDefault: Boolean = false,
    val events: MutableList<String> = mutableListOf(),
) : io.github.loopholetv.multiview.TileClaims {
    lateinit var uses: () -> List<StreamUse>
    val locked = mutableSetOf<Long>()
    val unknown = mutableSetOf<Long>()
    val learned = mutableMapOf<String, Int>()
    var claims = 0
    var learnCalls = 0

    /** How long a claim takes, as a decision made under a lock may. */
    var claimDelayMs = 0L

    override suspend fun claimTile(channel: ChannelEntity, register: suspend () -> Unit): TileClaim {
        claims++
        events += "claim"
        if (claimDelayMs > 0) kotlinx.coroutines.delay(claimDelayMs)
        if (channel.id in locked) return TileClaim.Locked
        if (channel.id in unknown) return TileClaim.UnknownProvider
        val host = hostOf(channel)
        val tiles = uses().count { it.host == host && it.what == Use.MULTIVIEW }
        val result = ConnectionGate.decide(
            limit = limit[host] ?: 1,
            learned = learned[host],
            recordings = recordings[host] ?: 0,
            tiles = tiles,
            limitIsDefault = limitIsDefault,
        )
        return when (result) {
            GateResult.Granted -> {
                register()
                TileClaim.Granted
            }
            is GateResult.AtLimit -> TileClaim.Refused(result)
        }
    }

    var learnFails: Exception? = null

    override suspend fun learnRefusal(channel: ChannelEntity, notOpened: Set<Long>) {
        learnCalls++
        learnFails?.let { throw it }
        val host = hostOf(channel)
        val others = uses().count {
            it.host == host && it.what == Use.MULTIVIEW && it.channelId != channel.id && it.channelId !in notOpened
        }
        learned[host] = (recordings[host] ?: 0) + others
    }
}
