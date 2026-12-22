package io.github.loopholetv.sync

import io.github.loopholetv.cast.CastPeer
import io.github.loopholetv.cast.CastStatus
import io.github.loopholetv.cast.net.LocalHttpServer
import io.github.loopholetv.data.db.AppDatabase
import io.github.loopholetv.data.db.SyncMarkEntity
import io.github.loopholetv.data.db.addXtreamPlaylist
import io.github.loopholetv.data.db.channel
import io.github.loopholetv.data.db.highestStamp
import io.github.loopholetv.data.profile.ProfileRepository
import io.github.loopholetv.data.profile.ProfilesSignal
import java.security.SecureRandom
import io.github.loopholetv.data.db.inMemoryDb
import io.github.loopholetv.data.db.insertChannels
import io.github.loopholetv.data.profile.ProfileId
import io.github.loopholetv.data.profile.ProfileMerger
import io.github.loopholetv.data.vod.VodLibraryRepository
import io.github.loopholetv.data.vod.VodRepository
import io.github.loopholetv.data.repo.FavouritesRepository
import io.github.loopholetv.link.LinkAuth
import io.github.loopholetv.link.LinkClient
import io.github.loopholetv.link.LinkGroup
import io.github.loopholetv.link.LinkHost
import io.github.loopholetv.link.groupTag
import java.net.InetAddress
import java.time.Instant
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient

internal val testGroup = LinkGroup("group-sync", ByteArray(32) { (it + 5).toByte() }, emptyList())

/** A caller that records every request it is asked to make, then hands it to [delegate]. */
internal class RecordingCaller(var delegate: SyncCaller) : SyncCaller {
    val calls = java.util.Collections.synchronizedList(mutableListOf<Pair<String, ByteArray>>())
    override suspend fun call(peer: CastPeer, path: String, body: ByteArray): SyncReply? {
        calls += path to body
        return delegate.call(peer, path, body)
    }
    fun count(path: String) = calls.count { it.first == path }
}

/** One TV: its own database, writer, applier, link server and client, on loopback. */
internal class SyncTestTv(
    val id: String,
    val group: LinkGroup = testGroup,
    initiallyOn: Boolean = true,
    /** The group this TV answers for; null once it has been unlinked. */
    heldGroup: () -> LinkGroup? = { group },
) {
    val db: AppDatabase = inMemoryDb()
    @Volatile var wallMs = 1_700_000_000_000L
    private val added = AtomicLong(0)
    val on = MutableStateFlow(initiallyOn)
    val signal = StampSignal()
    val clock = SyncClock({ id }, { wallMs }, { db.highestStamp() })
    val profilesSignal = ProfilesSignal()
    val profiles = ProfileRepository(db, clock, { false }, profilesSignal, SecureRandom(), now = { wallMs })
    val writer = MarkWriter(db, clock, onStamp = signal::fire)
    val favourites = FavouritesRepository(db, writer) { Instant.ofEpochMilli(added.incrementAndGet()) }
    val library = VodLibraryRepository(db, VodRepository(db) { Instant.ofEpochMilli(added.get()) }, writer) {
        Instant.ofEpochMilli(added.incrementAndGet())
    }
    val applier = MarkApplier(db, MarkResolver(), favourites, library) { wallMs }
    val filter = SyncLockFilter(db.lockDao(), MarkResolver())
    /** The profile in use on this TV; records that would move it are held back. */
    @Volatile var active: ProfileId = ProfileId.MAIN
    val merger = ProfileMerger(db, profiles, { wallMs }, { active })
    var afterHook: suspend (ProfileId) -> Unit = { merger.run(it) }
    val exchange = SyncExchange(
        db.syncMarkDao(), applier, filter, { ResolutionIndex.load(db) }, { on.value }, profiles, { wallMs },
        activeProfile = { active }, afterProfiles = { afterHook(it) },
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val server = LocalHttpServer(scope, allow = { true }, maxPerRemote = 16)
    private val tick = AtomicLong(0)
    // A clock that moves a second per look, so many requests from one address never meet the rate limit.
    private val auth = LinkAuth(heldGroup, { tick.addAndGet(1_000) }, { id }, { true })
    val port: Int
    val client = LinkClient(OkHttpClient(), group = { group })
    val caller: SyncCaller = LinkSyncCaller(client)

    init {
        val host = LinkHost(auth, isLocal = { true })
        exchange.install(host)
        host.register(server)
        port = server.start(listOf(InetAddress.getByName("127.0.0.1")))
    }

    fun peer(sync: Int = 1, grp: String? = groupTag(group.id), lastSeen: Long = 0) =
        CastPeer(id, "TV $id", "127.0.0.1", port, CastStatus.IDLE, true, null, null, null, lastSeen, sync = sync, grp = grp)

    fun service(
        peers: StateFlow<List<CastPeer>> = MutableStateFlow(emptyList()),
        held: StateFlow<LinkGroup?> = MutableStateFlow<LinkGroup?>(group),
        via: SyncCaller = caller,
        tuning: SyncTuning = SyncTuning(debounceMs = 20, backoffMinMs = 300, backoffMaxMs = 1_200, offWaitMs = 300, newerWaitMs = 600_000, roundPauseMs = 0),
        clockMs: () -> Long = { System.nanoTime() / 1_000_000 },
    ) = SyncService(
        scope, db.syncMarkDao(), applier, exchange, via, peers, held, on, signal,
        locks = db.lockDao().lockSignature(), clockMs = clockMs, nowMs = { wallMs }, tuning = tuning,
        profilesSignal = profilesSignal, highestStamp = db::highestStamp,
    )

    /** The one Xtream playlist this test world shares: the same tag on every TV. */
    suspend fun playlist(): Long = db.addXtreamPlaylist(user = "shared")

    suspend fun tag(playlistId: Long): String = syncTag(db.playlistDao().byId(playlistId)!!)!!

    suspend fun channels(playlistId: Long, vararg keys: String) {
        db.insertChannels(*keys.mapIndexed { i, k -> channel(playlistId, k, i + 1, "Channel $k") }.toTypedArray())
    }

    suspend fun favourite(playlistId: Long, key: String) = favourites.toggle(ProfileId.MAIN, db.channelDao().byKey(playlistId, key)!!)

    suspend fun favouriteKeys(): Set<String> = db.setupDao().favourites().map { it.channelKey }.toSet()

    /** (kind, key) -> present, stamp, node, for comparing two tables. */
    suspend fun table(): Map<String, String> {
        val out = HashMap<String, String>()
        var after = 0L
        while (true) {
            val page = db.syncMarkDao().above(after, 500)
            if (page.isEmpty()) break
            page.forEach { out["${it.kind}|${it.tag}|${it.itemKey}"] = "${it.present}|${it.stamp}|${it.stampNode}" }
            after = page.last().seq
        }
        return out
    }

    fun close() {
        server.stop()
        scope.cancel()
        db.close()
    }
}

internal fun awaitTrue(timeoutMs: Long = 10_000, what: String = "condition", cond: suspend () -> Boolean) = runBlocking {
    val end = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < end) {
        if (cond()) return@runBlocking
        delay(25)
    }
    throw AssertionError("timed out waiting for $what")
}

internal fun markFor(tag: String, key: String, present: Boolean = true, stampMs: Long = 1_699_000_000_000L, node: String = "tv-x", name: String? = null) =
    SyncMarkEntity(SyncKind.FAVOURITE, "main", tag, key, present, stamp = stampAt(stampMs), stampNode = node, name = name)
