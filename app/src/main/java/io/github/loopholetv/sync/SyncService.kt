package io.github.loopholetv.sync

import io.github.loopholetv.cast.CastAnnounce
import io.github.loopholetv.cast.CastPeer
import io.github.loopholetv.data.db.SyncMarkDao
import io.github.loopholetv.data.profile.ProfilesSignal
import io.github.loopholetv.link.LinkGroup
import io.github.loopholetv.link.groupTag
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** How an attempt to bring one linked TV in step ended. */
enum class SyncOutcome {
    /** Everything either side had to send was sent and applied. */
    DONE,

    /** Sync is switched off on this TV: nothing was sent or applied. */
    SYNC_OFF_HERE,

    /** The other TV has sync switched off. */
    PEER_SYNC_OFF,

    /** The other TV refused this TV's protocol version (409), or answered in a newer one than this TV reads; it is left alone for a long while. */
    PEER_NEEDS_UPDATE,

    /** The other TV says it is not in this group (a hint, as anyone can send it). */
    PEER_NOT_LINKED,

    /** No sealed answer came. */
    UNREACHABLE,

    /** An answer that cannot be used, or a refusal. */
    FAILED,

    /** Not a TV this one syncs with: no group, another group, or a TV that predates sync. Nothing was sent. */
    NOT_ELIGIBLE,
}

/** The waits and limits of [SyncService], in milliseconds. */
data class SyncTuning(
    /** News of a local change waits this long, so a burst of changes is one message. */
    val debounceMs: Long = 300,
    /** The wait after a first failure; it doubles up to [backoffMaxMs]. */
    val backoffMinMs: Long = 5_000,
    val backoffMaxMs: Long = 300_000,
    /** How long a TV that says it is Off, or not in the group, is left alone. */
    val offWaitMs: Long = 30_000,
    /** How long a TV that needs a newer version is left alone. */
    val newerWaitMs: Long = 600_000,
    /** The pause between the messages of one exchange: the other TV only issues a few challenges a second. */
    val roundPauseMs: Long = 500,
    val purgeEveryMs: Long = 24L * 3600 * 1000,
)

/**
 * Keeps favourites and My list in step with the other TVs of this TV's group. It never shows anything.
 *
 * When a linked TV appears (and at start, and when sync is switched on), the two TVs exchange marks until neither has
 * more than a page to send; the point each has reached in the other's arrival order is remembered per TV, in memory
 * only (losing it only means resending). A local change is then sent to every TV that is in step. A TV that cannot
 * be reached is tried again on a later announce, after a wait that doubles each time. With sync off nothing is sent
 * or applied (marks are still written). Only TVs that announce the same group tag and a sync version are contacted;
 * a TV that does not announce one is never sent anything. Nothing here logs a mark, tag, key or name.
 */
class SyncService(
    private val scope: CoroutineScope,
    private val marks: SyncMarkDao,
    private val applier: MarkApplier,
    private val exchange: SyncExchange,
    private val caller: SyncCaller,
    private val peers: StateFlow<List<CastPeer>>,
    private val group: StateFlow<LinkGroup?>,
    private val enabled: StateFlow<Boolean>,
    private val stamps: StampSignal,
    /** Changes whenever the set of locked items changes (see [lockSignature]); marks withheld by a lock are then offered again. */
    private val locks: Flow<Any> = emptyFlow(),
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000 },
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val tuning: SyncTuning = SyncTuning(),
    /** Says that a profile changed here (or a record from another TV was stored), so the change is sent on. */
    private val profilesSignal: ProfilesSignal = ProfilesSignal(),
    /** The highest stamp held in the marks or the profiles: what the purge cut-off is bounded by. */
    private val highestStamp: suspend () -> Long? = { marks.maxStamp() },
) {
    private class PeerState {
        val io = Mutex()
        var sendCursor = 0L
        var pullCursor = 0L

        /** Set when everything must be offered again from the top (a lock changed, or the TV was gone); taken under [io]. */
        var resend = false

        /** Set with [resend] when the other TV's protocol version changed: what it sent from before is fetched again too. */
        var resetPull = false

        /** The protocol version the other TV announced when it was last looked at; 0 before the first look. */
        var peerSync = 0

        /** The [ProfilesSignal.version] last sent to the other TV. */
        var sentProfilesVersion = 0L

        // The fields below are guarded by the state itself.
        var synced = false
        var running = false
        var endpoint: String? = null
        var nextTryAt = 0L
        var failures = 0
        var touched = 0L

        /** Wall time of the last exchange or push that went through; null since the state began. */
        var lastSyncedMs: Long? = null

        /** What the other TV last said about itself (a hint, never persisted); cleared at the next try. */
        var hint: Hint? = null
    }

    private enum class Hint { OFF, NEEDS_UPDATE }

    private class PeerSeen(val hint: Hint? = null, val synced: Boolean = false, val failing: Boolean = false, val lastSyncedMs: Long? = null)

    private val states = LinkedHashMap<String, PeerState>()
    private var groupId: String? = null

    @Volatile private var online: List<CastPeer> = emptyList()
    private val off = MutableStateFlow<Set<String>>(emptySet())

    /** Counts changes of what the Linked TVs page shows, so [status] looks again. */
    private val changes = MutableStateFlow(0)
    @Volatile private var run: CoroutineScope? = null

    /** Ids of TVs that last said they are not in this group: a hint for the Linked TVs page, cleared by the next try's own outcome (see [maybeReconcile]). */
    val offPeers: StateFlow<Set<String>> get() = off

    /**
     * The TVs of this TV's group, in the order the group lists them, with how each is doing; empty without a group.
     * Everything comes from memory: a refusal from another TV is only a hint, and stops showing once the next try has an answer of its own.
     */
    fun status(): Flow<List<LinkedTvStatus>> =
        combine(peers, group, enabled, changes) { list, held, on, _ -> statuses(list, held, on) }.distinctUntilChanged()

    private fun statuses(list: List<CastPeer>, held: LinkGroup?, on: Boolean): List<LinkedTvStatus> {
        if (held == null) return emptyList()
        val tag = groupTag(held.id)
        return held.tvs.map { member ->
            val peer = list.firstOrNull { it.id == member.id && eligible(it, tag) }
            val st = synchronized(states) { states[member.id] }
            val seen = if (st == null) PeerSeen() else synchronized(st) {
                PeerSeen(st.hint, st.synced, st.failures > 0 && !st.running, st.lastSyncedMs)
            }
            val state = when {
                !on -> LinkedTvState.OFF
                peer == null -> LinkedTvState.OFFLINE
                // A hint stays until the next try has an answer of its own.
                seen.hint == Hint.OFF -> LinkedTvState.OFF
                seen.hint == Hint.NEEDS_UPDATE -> LinkedTvState.NEEDS_UPDATE
                seen.synced -> LinkedTvState.IN_STEP
                seen.failing -> LinkedTvState.OFFLINE
                else -> LinkedTvState.CHECKING
            }
            LinkedTvStatus(member.id, peer?.name ?: member.name, state, seen.lastSyncedMs, peer?.sync)
        }
    }

    private fun changed() = changes.update { it + 1 }

    @Synchronized fun start() {
        if (run != null) return
        val own = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))
        run = own
        own.launch { purgeLoop() }
        own.launch { peers.combine(group) { list, _ -> list }.collect { evaluate(it) } }
        own.launch { enabled.collect { if (it) switchedOn() } }
        own.launch { locks.distinctUntilChanged().drop(1).collect { locksChanged() } }
        own.launch {
            while (true) {
                stamps.events.receive()
                delay(tuning.debounceMs)
                flushAll()
            }
        }
        own.launch {
            profilesSignal.changes.collect {
                delay(tuning.debounceMs)
                flushAll()
            }
        }
    }

    @Synchronized fun stop() {
        run?.cancel()
        run = null
    }

    /** Drops removal marks and profile tombstones older than the tombstone window; returns how many marks were dropped. */
    suspend fun purge(): Int {
        exchange.purgeProfiles()
        val cutoff = purgeCutoff(nowMs(), highestStamp()) ?: return 0
        return marks.purgeRemovedBefore(cutoff)
    }

    private suspend fun purgeLoop() {
        while (true) {
            try {
                purge()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Tried again tomorrow.
                logFailure(e)
            }
            delay(tuning.purgeEveryMs)
        }
    }

    // --- Who is there ---------------------------------------------------------------------------

    private fun tag(): String? = group.value?.let { groupTag(it.id) }

    private fun eligible(p: CastPeer, tag: String?) = tag != null && p.sync >= CastAnnounce.MIN_LINK_SYNC && p.grp == tag

    private fun evaluate(list: List<CastPeer>) {
        val held = group.value
        val tag = held?.let { groupTag(it.id) }
        forgetOtherGroup(held)
        val here = list.filter { eligible(it, tag) }
        online = here
        synchronized(states) {
            // A TV that left the table must be brought in step again when it comes back.
            states.forEach { (id, st) ->
                if (here.none { it.id == id }) synchronized(st) {
                    st.synced = false
                    st.resend = true
                }
            }
        }
        changed()
        if (!enabled.value) return
        here.forEach(::maybeReconcile)
    }

    private fun forgetOtherGroup(held: LinkGroup?) {
        synchronized(states) {
            if (groupId == held?.id) return
            groupId = held?.id
            states.clear()
        }
        off.value = emptySet()
    }

    private fun stateOf(id: String): PeerState = synchronized(states) {
        val st = states.getOrPut(id) { PeerState() }
        st.touched = clockMs()
        if (states.size > MAX_STATES) {
            // Announces are unauthenticated: only the quietest idle ones go.
            states.entries.filter { it.value !== st && !it.value.running }.minByOrNull { it.value.touched }?.let { states.remove(it.key) }
        }
        st
    }

    private fun switchedOn() {
        synchronized(states) {
            states.values.forEach { st -> synchronized(st) { st.synced = false; st.nextTryAt = 0; st.failures = 0 } }
        }
        evaluate(peers.value)
    }

    /** What a lock withheld is offered again once the locks change: every TV is sent everything from the top, which only costs bandwidth. */
    private fun locksChanged() {
        synchronized(states) { states.values.forEach { st -> synchronized(st) { st.resend = true } } }
        flushAll()
    }

    /**
     * A lock that changed while an exchange or push was under way leaves the flag set after it ended: the marks the lock
     * withheld are offered now, not at the next local change or announce.
     */
    private fun flushIfResendPending(st: PeerState) {
        if (synchronized(st) { st.resend && st.synced && !st.running }) flushAll()
    }

    /**
     * Notes the protocol version [sync] the other TV announces. A change after the first look means what was withheld
     * from it (or by it) before may be sent now, so everything is offered and fetched again and an exchange is due.
     * Returns whether it changed.
     */
    private fun noteVersion(st: PeerState, sync: Int): Boolean = synchronized(st) {
        if (st.peerSync == sync) return false
        if (st.peerSync != 0) {
            st.resend = true
            st.resetPull = true
            st.synced = false
        }
        st.peerSync = sync
        true
    }

    /** Starts the cursors over when a resend was asked for. Called with [PeerState.io] held. */
    private fun takeResend(st: PeerState, peer: CastPeer) {
        noteVersion(st, peer.sync)
        val (again, pull) = synchronized(st) { Pair(st.resend, st.resetPull).also { st.resend = false; st.resetPull = false } }
        if (again) st.sendCursor = 0
        if (pull) st.pullCursor = 0
    }

    private fun maybeReconcile(p: CastPeer) {
        val st = stateOf(p.id)
        val now = clockMs()
        synchronized(st) {
            noteVersion(st, p.sync)
            val endpoint = "${p.host}:${p.port}"
            if (st.endpoint != endpoint) {
                st.endpoint = endpoint
                st.synced = false
            }
            if (st.synced || st.running || now < st.nextTryAt) return
            st.running = true
        }
        off.value = off.value - p.id
        changed()
        val own = run ?: return synchronized(st) { st.running = false }
        own.launch {
            try {
                val outcome = reconcileWith(p, st)
                record(p.id, st, outcome)
                // A local change made while the exchange ran was not announced to this TV: send it now.
                if (outcome == SyncOutcome.DONE) record(p.id, st, st.io.withLock { safely { push(p, st) } })
            } finally {
                synchronized(st) { st.running = false }
            }
            flushIfResendPending(st)
        }
    }

    // --- Exchange -------------------------------------------------------------------------------

    /**
     * Exchanges marks with [peer] until neither side has a full page left, applying what comes back. Returns how it ended;
     * on anything but [SyncOutcome.DONE] the cursors keep what was reached, so the next try carries on from there.
     */
    suspend fun reconcile(peer: CastPeer): SyncOutcome = reconcileWith(peer, stateOf(peer.id))

    private suspend fun reconcileWith(peer: CastPeer, st: PeerState): SyncOutcome {
        if (!eligible(peer, tag())) return SyncOutcome.NOT_ELIGIBLE
        return st.io.withLock { safely { exchangeRounds(peer, st) } }
    }

    private suspend fun exchangeRounds(peer: CastPeer, st: PeerState): SyncOutcome {
        takeResend(st, peer)
        val version = minOf(CastAnnounce.SYNC_VERSION, peer.sync)
        val profilesAt = profilesSignal.version
        val records = if (version >= 2) exchange.profileRecords() else emptyList()
        repeat(MAX_ROUNDS) { round ->
            if (!enabled.value) return SyncOutcome.SYNC_OFF_HERE
            val out = exchange.outgoing(st.sendCursor, mainOnly = version < 2)
            val sent = SyncWire.encode(version, st.pullCursor, out.marks, records)
            val reply = caller.call(peer, SyncExchange.EXCHANGE_PATH, sent) ?: return SyncOutcome.UNREACHABLE
            refusal(reply)?.let { return it }
            st.sentProfilesVersion = maxOf(st.sentProfilesVersion, profilesAt)
            val message = when (val decoded = SyncWire.decode(reply.body)) {
                is SyncWire.Decoded.Ok -> decoded.message
                is SyncWire.Decoded.Newer -> return SyncOutcome.PEER_NEEDS_UPDATE
                is SyncWire.Decoded.Bad -> return SyncOutcome.FAILED
            }
            // Switched off while the message was on its way: what came back is not applied.
            if (!enabled.value) return SyncOutcome.SYNC_OFF_HERE
            val caughtUp = out.cursor >= (marks.maxSeq() ?: 0L)
            // Profiles first: a mark may name a profile that arrives in the same message.
            exchange.applyProfiles(message.profiles)
            applier.apply(message.marks)
            // Marks just taken from this TV sit above the send cursor now: they are not sent back to it.
            val sentUpTo = if (caughtUp && message.marks.isNotEmpty()) {
                exchange.skipHeard(out.cursor, message.marks.mapTo(HashSet(), SyncExchange::provenance))
            } else {
                out.cursor
            }
            val stalled = message.more && message.since == st.pullCursor && !out.full
            st.sendCursor = sentUpTo
            st.pullCursor = message.since
            if (!out.full && !message.more) return SyncOutcome.DONE
            if (stalled) return SyncOutcome.FAILED
            if (round < MAX_ROUNDS - 1) delay(tuning.roundPauseMs)
        }
        return SyncOutcome.FAILED
    }

    /** What a refusing reply means; null for a 200. */
    private fun refusal(reply: SyncReply): SyncOutcome? = when (reply.code) {
        200 -> null
        // The other TV refused the version this TV sent.
        409 -> SyncOutcome.PEER_NEEDS_UPDATE
        410 -> SyncOutcome.PEER_NOT_LINKED
        403 -> if (String(reply.body, Charsets.UTF_8) == SyncExchange.SYNC_OFF) SyncOutcome.PEER_SYNC_OFF else SyncOutcome.PEER_NOT_LINKED
        else -> SyncOutcome.FAILED
    }

    private suspend fun safely(block: suspend () -> SyncOutcome): SyncOutcome = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logFailure(e)
        SyncOutcome.FAILED
    }

    /** Codes only: the exception's class, never its message, which could carry a mark, key, tag or address. */
    private fun logFailure(e: Exception) {
        android.util.Log.w(TAG, "Sync step failed: ${e.javaClass.simpleName}") // not UI text
    }

    private fun record(id: String, st: PeerState, outcome: SyncOutcome) {
        val now = clockMs()
        synchronized(st) {
            when (outcome) {
                SyncOutcome.DONE -> {
                    st.synced = true
                    st.failures = 0
                    st.nextTryAt = 0
                    st.hint = null
                    st.lastSyncedMs = nowMs()
                }
                SyncOutcome.SYNC_OFF_HERE, SyncOutcome.NOT_ELIGIBLE -> st.synced = false
                SyncOutcome.PEER_SYNC_OFF, SyncOutcome.PEER_NOT_LINKED -> {
                    hold(st, now + tuning.offWaitMs)
                    st.hint = Hint.OFF
                    st.failures = 0
                }
                SyncOutcome.PEER_NEEDS_UPDATE -> {
                    hold(st, now + tuning.newerWaitMs)
                    st.hint = Hint.NEEDS_UPDATE
                    st.failures = 0
                }
                SyncOutcome.UNREACHABLE, SyncOutcome.FAILED -> {
                    // Failing tries replace a stale hint: the TV is simply not answering.
                    st.hint = null
                    st.synced = false
                    st.failures++
                    st.nextTryAt = now + backoff(st.failures)
                }
            }
        }
        if (outcome == SyncOutcome.PEER_NOT_LINKED) off.value = off.value + id
        changed()
    }

    private fun hold(st: PeerState, until: Long) {
        st.synced = false
        st.nextTryAt = until
    }

    private fun backoff(failures: Int): Long {
        val shift = (failures - 1).coerceIn(0, 20)
        return (tuning.backoffMinMs shl shift).coerceAtMost(tuning.backoffMaxMs)
    }

    // --- Live push ------------------------------------------------------------------------------

    /** Sends what was written locally since the last send to every TV that is in step. A TV that is not is sent it by its next exchange. */
    private fun flushAll() {
        if (!enabled.value) return
        val own = run ?: return
        for (p in online) {
            val st = stateOf(p.id)
            if (!synchronized(st) { st.synced && !st.running }) continue
            own.launch {
                record(p.id, st, st.io.withLock { safely { push(p, st) } })
                flushIfResendPending(st)
            }
        }
    }

    private suspend fun push(peer: CastPeer, st: PeerState): SyncOutcome {
        takeResend(st, peer)
        val version = minOf(CastAnnounce.SYNC_VERSION, peer.sync)
        // The version is read before the records, so a change made in between is sent again next time.
        val profilesAt = profilesSignal.version
        var profilesDue = version >= 2 && profilesAt > st.sentProfilesVersion
        repeat(MAX_ROUNDS) {
            if (!enabled.value) return SyncOutcome.SYNC_OFF_HERE
            val out = exchange.outgoing(st.sendCursor, mainOnly = version < 2)
            if (out.cursor == st.sendCursor && !profilesDue) return SyncOutcome.DONE
            if (out.marks.isNotEmpty() || profilesDue) {
                val records = if (version >= 2) exchange.profileRecords() else emptyList()
                val sent = SyncWire.encode(version, 0, out.marks, records)
                val reply = caller.call(peer, SyncExchange.PUSH_PATH, sent) ?: return SyncOutcome.UNREACHABLE
                refusal(reply)?.let { return it }
                if (version >= 2) st.sentProfilesVersion = maxOf(st.sentProfilesVersion, profilesAt)
                profilesDue = false
            }
            st.sendCursor = out.cursor
            if (!out.full) return SyncOutcome.DONE
            delay(tuning.roundPauseMs)
        }
        return SyncOutcome.FAILED
    }

    private companion object {
        const val MAX_ROUNDS = 400
        const val MAX_STATES = 64
        const val TAG = "SyncService"
    }
}
