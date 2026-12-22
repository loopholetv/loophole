package io.github.loopholetv.link

import io.github.loopholetv.R
import io.github.loopholetv.cast.CastAnnounce
import io.github.loopholetv.cast.CastPeer
import io.github.loopholetv.cast.PeerTable
import io.github.loopholetv.cast.net.LocalHttpServer
import io.github.loopholetv.cast.net.isLocalPeer
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.setup.HoldReasons
import java.net.InetAddress
import java.security.SecureRandom
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the link screens and the TVs menu need from linking; [LinkController] is the real one. */
interface LinkView {
    val state: StateFlow<LinkState>

    /** The ceremony running now, as an identity that differs for each; null while none is. */
    val ceremony: Any? get() = null

    /** The tag of the group this TV belongs to (see [groupTag]); null while it belongs to none. */
    val groupTag: StateFlow<String?>

    /** "Link this TV": [peer] shows a code, which this TV then asks for. */
    fun start(peer: CastPeer)

    /** The four digits [peer] shows. */
    fun submitCode(code: String)

    /** Another TV asked to link with this one: the person agrees, and the code is shown. */
    fun showCode()

    /** Another TV asked to link with this one: the person does not want to. */
    fun decline()

    /** Stops the link, or clears its result. */
    fun cancel()
}

/** No linking at all: always [LinkState.Idle], nothing happens. A default for screens. */
object NoLink : LinkView {
    override val state: StateFlow<LinkState> = MutableStateFlow<LinkState>(LinkState.Idle).asStateFlow()
    override val groupTag: StateFlow<String?> = MutableStateFlow<String?>(null).asStateFlow()
    override fun start(peer: CastPeer) {}
    override fun submitCode(code: String) {}
    override fun showCode() {}
    override fun decline() {}
    override fun cancel() {}
}

/**
 * Links two TVs on the home network into one group. The TV being linked shows a 4-digit code; the
 * TV the person stands at ([start]) has it typed in, seals what it knows about groups with it and
 * sends it. Three wrong codes cancel the link (counted on both TVs), a request lasts [lifetimeMs],
 * and either TV can cancel. Whenever this TV ends a link, it tells the other TV.
 *
 * Another TV's request first shows a small prompt ([LinkState.Requested]); only when the person
 * agrees does the code appear. The two TVs make a key exchange of their own for each request (see
 * [LinkExchange]) and the code only confirms it, so a recording of the exchange yields nothing to
 * try codes against.
 *
 * Which group the two share depends on who has one: neither (the TV that typed the code makes
 * one), only the TV that typed the code (its group), only the TV that shows the code (its group),
 * or both (the group of the TV that typed the code; the other leaves its own, and says so first). The
 * group key only ever travels sealed under keys that depend on the exchange, in either direction, and both TVs keep the group before the
 * link shows as done.
 *
 * The routes are not signed by a group, since none exists yet: the code, the request's lifetime,
 * three tries, one link at a time, local addresses and a pace per address protect them. [register]
 * adds them to [server] once. Callable from any thread. Crypto runs on [Dispatchers.IO]. No failure
 * in a link escapes into [scope]: it ends the link instead.
 */
class LinkController(
    scope: CoroutineScope,
    private val server: LocalHttpServer,
    private val table: PeerTable,
    http: okhttp3.OkHttpClient,
    private val store: LinkGroupStore,
    private val selfId: suspend () -> String,
    private val selfName: () -> String,
    /** Monotonic, for the request's lifetime and the pace of asks. */
    clock: () -> Long,
    private val lifetimeMs: Long = LinkRequest.LIFETIME_MS,
    isLocal: (InetAddress) -> Boolean = ::isLocalPeer,
    /** Wall time, only for the "last seen" of the TVs a group lists. */
    private val wallClock: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
    /** How long a code typed too early waits before it is sent again. */
    private val waitRetryMs: Long = WAIT_RETRY_MS,
    /** How much longer than the request the TV that types the code waits. */
    private val senderGraceMs: Long = SENDER_GRACE_MS,
    newCode: () -> String = LinkRequest::newCode,
    holds: HoldReasons = HoldReasons(),
) : LinkView {
    private val client = LinkCeremonyClient(http)
    private val listener = HostListener()
    internal val host = LinkCeremonyHost(
        peerById = ::peer,
        isPeerHost = { h -> table.peers.value.any { it.host == h } },
        clock = clock,
        isLocal = isLocal,
        currentGroup = { store.group.value },
        self = { LinkedTv(selfId(), selfName(), wallClock()) },
        saveGroup = store::save,
        newGroup = ::newGroup,
        wallClock = wallClock,
        listener = listener,
        lifetimeMs = lifetimeMs,
        newCode = newCode,
        holds = holds,
    )
    private val lock get() = host.lock

    /** The link's own work: a failure here ends the link instead of reaching [scope]. */
    private val work = CoroutineScope(
        scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]) +
            CoroutineExceptionHandler { context, _ -> recover(context[Owner]?.slot) },
    )

    /** Fire-and-forget work whose failure changes nothing (telling the other TV). */
    private val quiet = CoroutineScope(
        scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]) + CoroutineExceptionHandler { _, _ -> },
    )

    override val ceremony: Any? get() = synchronized(lock) { host.current() }

    private val _state = MutableStateFlow<LinkState>(LinkState.Idle)
    override val state: StateFlow<LinkState> = _state.asStateFlow()

    override val groupTag: StateFlow<String?> =
        store.group.map { g -> g?.let { groupTag(it.id) } }.stateIn(scope, SharingStarted.Eagerly, store.group.value?.let { groupTag(it.id) })

    /** The link a coroutine works for, so a failure ends that link and no other. */
    private class Owner(val slot: LinkCeremonyHost.Slot) : AbstractCoroutineContextElement(Owner) {
        companion object Key : CoroutineContext.Key<Owner>
    }

    /** The payload being sent; cancelled by [cancel] only before the code is sent. */
    private var sendJob: Job? = null
    private var timer: Job? = null
    private var registered = false

    /** Adds the link routes to the server. Later calls do nothing. */
    fun register() = synchronized(lock) {
        if (registered) return
        registered = true
        host.register(server)
    }

    private fun peer(id: String): CastPeer? = table.peers.value.firstOrNull { it.id == id }

    private fun newGroup(): LinkGroup {
        val id = ByteArray(16).also(random::nextBytes)
        return LinkGroup(LinkPayload.hex(id), ByteArray(KEY_BYTES).also(random::nextBytes), emptyList())
    }

    /** "Link this TV": [peer] shows a code, and this TV asks for it. A TV already in this TV's group is left alone. */
    override fun start(peer: CastPeer): Unit = synchronized(lock) {
        if (host.current() != null) return
        val mine = store.group.value?.let { groupTag(it.id) }
        if (mine != null && peer.grp == mine) return
        if (peer.sync < CastAnnounce.MIN_LINK_SYNC) {
            _state.value = LinkState.Failed(LinkFailure.OLDER_VERSION)
            return
        }
        val s = host.startEntering(peer) ?: return
        _state.value = LinkState.Working
        work.launch(Owner(s)) {
            // Never cancelled: if this TV gave up meanwhile, the answer is still needed to tell the other TV.
            val answer = client.ask(peer, selfId(), s.keyPair!!.public.encoded)
            synchronized(lock) {
                val id = answer.id
                if (host.current() !== s) {
                    if (answer.code == 200 && id != null) tell(peer, id, LinkCeremonyHost.End.CANCELLED)
                    return@launch
                }
                val theirPublic = answer.publicKey
                val theirKey = theirPublic?.let(LinkExchange::decodePublic)
                if (answer.code == 200 && id != null && theirPublic != null && theirKey != null) {
                    s.id = id
                    s.peerPublic = theirKey
                    s.peerPublicBytes = theirPublic
                    _state.value = LinkState.EnteringCode(peer.name, wrongCodes = 0)
                    expireAfter(s, lifetimeMs + senderGraceMs)
                } else {
                    host.end(s, LinkCeremonyHost.End.FAILED)
                    if (answer.code == 200 && id != null) tell(peer, id, LinkCeremonyHost.End.CANCELLED)
                    _state.value = LinkState.Failed(if (answer.code == 200) LinkFailure.CANCELLED else refusal(answer))
                }
            }
        }
        Unit
    }

    /** The person agreed to the request on [LinkState.Requested]: the code shows. */
    override fun showCode(): Unit = synchronized(lock) {
        val s = host.current()?.takeIf { it.role == LinkRole.SHOWS_CODE } ?: return
        val asked = _state.value as? LinkState.Requested ?: return
        if (!host.show(s)) return
        _state.value = LinkState.ShowingCode(asked.peerName, s.request!!.code, s.leavesGroup)
        expireAfter(s, lifetimeMs)
    }

    /** The person does not want the link asked for on [LinkState.Requested]. */
    override fun decline(): Unit = synchronized(lock) {
        val s = host.current()?.takeIf { it.role == LinkRole.SHOWS_CODE && !it.shown } ?: return
        stopTimer()
        host.end(s, LinkCeremonyHost.End.DECLINED)
        s.id?.let { tell(s.peer, it, LinkCeremonyHost.End.DECLINED) }
        _state.value = LinkState.Idle
    }

    /** The code the other TV shows. Anything but four digits is ignored. */
    override fun submitCode(code: String): Unit = synchronized(lock) {
        val asking = _state.value as? LinkState.EnteringCode ?: return
        val s = host.current()?.takeIf { it.role == LinkRole.ENTERS_CODE } ?: return
        val id = s.id ?: return
        if (code.length != LinkRequest.CODE_LENGTH || code.any { it !in '0'..'9' }) return
        if (sendJob?.isActive == true) return
        _state.value = LinkState.Working
        s.attemptInFlight = true
        sendJob = work.launch(Owner(s)) {
            var result = attempt(s, id, code)
            // The other TV's person has not agreed yet: the code stays here and goes again, without an error in between.
            while (result === Result.NotYet) {
                val live = synchronized(lock) {
                    s.attemptInFlight = false
                    when {
                        host.current() !== s -> false
                        s.endAfterAttempt != null -> false.also { endEarly(s, id) }
                        else -> true.also { _state.value = LinkState.Waiting }
                    }
                }
                if (!live) return@launch
                delay(waitRetryMs)
                val again = synchronized(lock) {
                    (host.current() === s && s.endAfterAttempt == null).also { if (it) s.attemptInFlight = true }
                }
                if (!again) return@launch
                result = attempt(s, id, code)
            }
            synchronized(lock) {
                s.attemptInFlight = false
                // A refusal that says why the other TV ended the link keeps its own reason.
                val refusedByEnd = result is Result.Refused && result.answer.code == 410
                if (result !is Result.Linked && !refusedByEnd && s.endAfterAttempt != null && host.current() === s) endEarly(s, id) else settle(s, id, asking, result)
            }
        }
    }

    /** Ends the link the way Back or the end of the time asked for while a send was on its way. */
    private fun endEarly(s: LinkCeremonyHost.Slot, id: String) {
        val reason = s.endAfterAttempt ?: return
        s.endAfterAttempt = null
        host.end(s, reason)
        stopTimer()
        tell(s.peer, id, reason)
        _state.value = if (reason == LinkCeremonyHost.End.EXPIRED) LinkState.Failed(LinkFailure.EXPIRED) else LinkState.Idle
    }

    private sealed interface Result {
        class Linked(val peerName: String) : Result
        class Refused(val answer: LinkCeremonyClient.Answer) : Result

        /** The other TV holds a group that this TV's would replace: it now says so, and a new try goes ahead. */
        data object OtherLeaves : Result

        /** The other TV's person has not agreed to the request yet. */
        data object NotYet : Result
        data object Broken : Result
    }

    /**
     * Confirms the code, sends what this TV knows, opens the answer and keeps the group. The group
     * this TV sends is its own, or a new one when neither TV has one; a TV that has none while the
     * other has sends no group and takes the other's (a TV that finds out only now, from the other
     * TV's answer, tries again that way by itself). Secrets are cleared where this code can; copies
     * the platform made are out of its reach.
     */
    private suspend fun attempt(s: LinkCeremonyHost.Slot, id: String, code: String): Result = withContext(Dispatchers.IO) {
        var result = attemptOnce(s, id, code)
        if (result === Result.OtherLeaves && store.group.value == null) result = attemptOnce(s, id, code)
        result
    }

    private suspend fun attemptOnce(s: LinkCeremonyHost.Slot, id: String, code: String): Result {
        val peer = s.peer
        val me = LinkedTv(selfId(), selfName(), wallClock())
        val mine = store.group.value
        val sending = mine ?: if (peer.grp == null && !s.targetGrouped) newGroup() else null
        val payload = LinkPayload(me.id, me.name, mine?.tvs.orEmpty(), sending?.id, sending?.key)
        val pair = s.keyPair ?: return Result.Broken
        val theirKey = s.peerPublic ?: return Result.Broken
        val ownBytes = pair.public.encoded
        val theirBytes = s.peerPublicBytes ?: return Result.Broken
        val transcript = LinkExchange.transcript(id, ownBytes, theirBytes, me.id, peer.id)
        val z = LinkExchange.secret(pair.private, theirKey) ?: return Result.Broken
        val keys = LinkExchange.derive(z, transcript, code)
        z.fill(0)
        val message = try {
            val plain = payload.encode()
            try {
                LinkExchange.confirmation(keys, LinkExchange.ENTERS, transcript) +
                    LinkExchange.seal(keys.entersToShows, plain, id, LinkExchange.ENTERS, transcript, random)
            } finally {
                plain.fill(0)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return Result.Broken
        }
        val answer = client.group(peer, id, message)
        if (answer.code == 409 && answer.error == LinkCeremonyHost.HAS_GROUP) {
            s.targetGrouped = true
            return Result.OtherLeaves
        }
        if (answer.code == 409 && answer.error == LinkCeremonyHost.WAITING) return Result.NotYet
        if (answer.code != 200) return Result.Refused(answer)
        val body = answer.bytes
        if (body == null || body.size < LinkExchange.CONFIRM_BYTES) return Result.Broken
        // The other TV must prove it knows the code too, before anything it says counts.
        val shown = body.copyOfRange(0, LinkExchange.CONFIRM_BYTES)
        if (!LinkExchange.same(LinkExchange.confirmation(keys, LinkExchange.SHOWS, transcript), shown)) return Result.Broken
        val reply = LinkExchange.open(keys.showsToEnters, body.copyOfRange(LinkExchange.CONFIRM_BYTES, body.size), id, LinkExchange.SHOWS, transcript)
            ?: return Result.Broken
        val theirs = try {
            LinkPayload.decode(reply)
        } finally {
            reply.fill(0)
        } ?: return Result.Broken
        // The answer speaks for the TV that was asked, and for no other.
        if (theirs.id != peer.id) return Result.Broken
        val now = wallClock()
        val other = LinkedTv(theirs.id, theirs.name.ifEmpty { theirs.id }, now)
        val kept = if (sending != null) {
            LinkGroup(sending.id, sending.key, LinkCeremonyHost.merge(sending.tvs + other, me.id))
        } else {
            val groupId = theirs.groupId
            val key = theirs.key
            if (groupId == null || key == null) return Result.Broken
            LinkGroup(groupId, key, LinkCeremonyHost.merge(listOf(other) + theirs.members.map { it.copy(lastSeenMs = now) }, me.id))
        }
        // The other TV has kept the group already: this TV keeps it even if it is told to stop meanwhile.
        withContext(NonCancellable) { store.save(kept) }
        return Result.Linked(peer.name)
    }

    /** What an attempt's result means for this TV. */
    private fun settle(s: LinkCeremonyHost.Slot, id: String, asking: LinkState.EnteringCode, result: Result) {
        if (host.current() !== s) return
        val peer = s.peer
        when (result) {
            is Result.Linked -> {
                host.finish(s)
                stopTimer()
                _state.value = LinkState.Done(result.peerName)
            }
            Result.Broken -> endAndTell(s, id, LinkCeremonyHost.End.CANCELLED, LinkFailure.CANCELLED)
            Result.OtherLeaves -> _state.value = asking.copy(otherLeaves = true)
            // Handled by the loop that sends the code.
            Result.NotYet -> _state.value = LinkState.Waiting
            is Result.Refused -> {
                val answer = result.answer
                when {
                    answer.code == 409 && answer.error == LinkCeremonyHost.WRONG_CODE -> {
                        s.wrongCodes++
                        if (s.wrongCodes >= LinkRequest.MAX_ATTEMPTS) {
                            // Out of tries, whatever the other TV says.
                            endAndTell(s, id, LinkCeremonyHost.End.WRONG_CODES, LinkFailure.WRONG_CODES)
                        } else {
                            _state.value = asking.copy(wrongCodes = s.wrongCodes)
                        }
                    }
                    answer.code == 410 -> {
                        val failure = when (answer.error) {
                            LinkCeremonyHost.End.EXPIRED.wire -> LinkFailure.EXPIRED
                            LinkCeremonyHost.End.WRONG_CODES.wire -> LinkFailure.WRONG_CODES
                            LinkCeremonyHost.End.DECLINED.wire -> LinkFailure.DECLINED
                            else -> LinkFailure.CANCELLED
                        }
                        host.end(s, LinkCeremonyHost.End.CANCELLED)
                        stopTimer()
                        _state.value = LinkState.Failed(failure)
                    }
                    answer.code == 429 -> endAndTell(s, id, LinkCeremonyHost.End.CANCELLED, LinkFailure.THROTTLED)
                    answer.code == 0 -> {
                        host.end(s, LinkCeremonyHost.End.FAILED)
                        stopTimer()
                        tell(peer, id, LinkCeremonyHost.End.CANCELLED)
                        _state.value = LinkState.Failed(LinkFailure.OFFLINE)
                    }
                    else -> endAndTell(s, id, LinkCeremonyHost.End.CANCELLED, LinkFailure.CANCELLED)
                }
            }
        }
    }

    private fun endAndTell(s: LinkCeremonyHost.Slot, id: String, reason: LinkCeremonyHost.End, failure: LinkFailure) {
        host.end(s, reason)
        stopTimer()
        tell(s.peer, id, reason)
        _state.value = LinkState.Failed(failure)
    }

    /**
     * Stops the link: tells the other TV and goes back to [LinkState.Idle] (from a result too). An
     * ask still on its way is left to arrive, and the other TV is told then. Does nothing once the
     * code has been sent, or the right one has arrived: the link is then being made.
     */
    override fun cancel(): Unit = synchronized(lock) {
        val s = host.current()
        if (s != null && s.accepted) return
        if (s != null && s.role == LinkRole.ENTERS_CODE && sendJob?.isActive == true) {
            // A code on its way is never cut off: the other TV may accept it. Between two tries nothing is out, so the tries can stop.
            if (_state.value !== LinkState.Waiting) return
            if (s.attemptInFlight) {
                if (s.endAfterAttempt == null) s.endAfterAttempt = LinkCeremonyHost.End.CANCELLED
                return
            }
            sendJob?.cancel()
        }
        sendJob = null
        stopTimer()
        if (s != null) {
            // Back on a request nobody agreed to is a "not now".
            val reason = if (s.role == LinkRole.SHOWS_CODE && !s.shown) LinkCeremonyHost.End.DECLINED else LinkCeremonyHost.End.CANCELLED
            host.end(s, reason)
            s.id?.let { id -> tell(s.peer, id, reason) }
        }
        _state.value = LinkState.Idle
    }

    /**
     * Forgets the group key and id, so this TV no longer signs or answers for the group; other TVs are told nothing.
     * Nothing else is touched: favourites, My list, marks and playlists stay as they are.
     */
    suspend fun unlink() {
        store.save(null)
    }

    private fun expireAfter(s: LinkCeremonyHost.Slot, ms: Long) {
        stopTimer()
        timer = work.launch(Owner(s)) {
            delay(ms)
            synchronized(lock) {
                // A request nobody answered is a "not now".
                if (s.role == LinkRole.SHOWS_CODE && !s.shown) {
                    if (!host.end(s, LinkCeremonyHost.End.DECLINED)) return@launch
                    _state.value = LinkState.Idle
                    s.id?.let { id -> tell(s.peer, id, LinkCeremonyHost.End.DECLINED) }
                    return@launch
                }
                // A code being sent finishes on its own, within the other TV's own limits.
                if (s.role == LinkRole.ENTERS_CODE && sendJob?.isActive == true) {
                    // A code on its way finishes on its own, and the link then ends if it did not link (even when the answer
                    // is "not yet"); between two tries of a waiting code the time simply runs out.
                    if (s.attemptInFlight) {
                        if (s.endAfterAttempt == null) s.endAfterAttempt = LinkCeremonyHost.End.EXPIRED
                        return@launch
                    }
                    sendJob?.cancel()
                }
                if (!host.end(s, LinkCeremonyHost.End.EXPIRED)) return@launch
                _state.value = LinkState.Failed(LinkFailure.EXPIRED)
                s.id?.let { id -> tell(s.peer, id, LinkCeremonyHost.End.EXPIRED) }
            }
        }
    }

    private fun stopTimer() {
        timer?.cancel()
        timer = null
    }

    /** Best effort: lets [peer] stop showing request [id]. */
    private fun tell(peer: CastPeer, id: String, reason: LinkCeremonyHost.End) {
        quiet.launch { client.cancel(peer, id, reason) }
    }

    /**
     * A coroutine of link [owner] failed unexpectedly: free its slot, tell the other TV, show the
     * failure. A failure from a link that has already ended changes nothing.
     */
    private fun recover(owner: LinkCeremonyHost.Slot?) = synchronized(lock) {
        val s = host.current()
        if (s == null || s !== owner || s.accepted) return
        sendJob = null
        stopTimer()
        if (host.abandon(s, notify = false)) s.id?.let { tell(s.peer, it, LinkCeremonyHost.End.CANCELLED) }
        _state.value = LinkState.Failed(LinkFailure.CANCELLED)
    }

    /** The other TV's side, reported by [host] with its lock held. */
    private inner class HostListener : LinkCeremonyHost.Listener {
        override fun requested(slot: LinkCeremonyHost.Slot, leavesGroup: Boolean) {
            _state.value = LinkState.Requested(slot.peer.name, leavesGroup)
            expireAfter(slot, minOf(lifetimeMs, PROMPT_MS))
        }

        override fun warned(slot: LinkCeremonyHost.Slot) {
            val shown = _state.value as? LinkState.ShowingCode ?: return
            _state.value = LinkState.ShowingCode(shown.peerName, shown.code, leavesGroup = true)
        }

        override fun accepted(slot: LinkCeremonyHost.Slot) {
            stopTimer()
            _state.value = LinkState.Working
        }

        override fun linked(slot: LinkCeremonyHost.Slot) {
            _state.value = LinkState.Done(slot.peer.name)
        }

        override fun ended(slot: LinkCeremonyHost.Slot, reason: LinkCeremonyHost.End) {
            // A code already sent is left to finish; the slot is gone, so nothing is sent again.
            if (!slot.attemptInFlight) sendJob?.cancel()
            sendJob = null
            stopTimer()
            _state.value = LinkState.Failed(
                when (reason) {
                    LinkCeremonyHost.End.CANCELLED, LinkCeremonyHost.End.FAILED -> LinkFailure.CANCELLED
                    LinkCeremonyHost.End.EXPIRED -> LinkFailure.EXPIRED
                    LinkCeremonyHost.End.WRONG_CODES -> LinkFailure.WRONG_CODES
                    LinkCeremonyHost.End.DECLINED -> LinkFailure.DECLINED
                },
            )
        }
    }

    override fun toString() = "LinkController(state=${_state.value}, host=$host)" // not UI text

    companion object {
        private const val KEY_BYTES = 32

        /** How long the TV that typed its code early waits before sending it again. */
        private const val WAIT_RETRY_MS = 3_000L

        /** The TV that types the code waits a little longer than the request lives, so the other TV's end arrives first. */
        private const val SENDER_GRACE_MS = 5_000L

        /** How long a request waits for the person to agree to it. */
        const val PROMPT_MS = 30_000L

        /** Why an ask didn't go through. */
        internal fun refusal(answer: LinkCeremonyClient.Answer): LinkFailure = when (answer.code) {
            0 -> LinkFailure.OFFLINE
            404, 405 -> LinkFailure.OLDER_VERSION
            429 -> LinkFailure.THROTTLED
            500, 502, 503 -> LinkFailure.OFFLINE
            else -> LinkFailure.BUSY
        }
    }
}

/** What each way a link can fail says. */
fun LinkFailure.message(): UiText = UiText.Res(
    when (this) {
        LinkFailure.CANCELLED -> R.string.link_failed_cancelled
        LinkFailure.EXPIRED -> R.string.link_failed_expired
        LinkFailure.WRONG_CODES -> R.string.link_failed_wrong_codes
        LinkFailure.OFFLINE -> R.string.link_failed_offline
        LinkFailure.OLDER_VERSION -> R.string.link_failed_older_version
        LinkFailure.BUSY -> R.string.link_failed_busy
        LinkFailure.DECLINED -> R.string.link_failed_declined
        LinkFailure.THROTTLED -> R.string.link_failed_throttled
    },
)

/** The line for [wrongCodes] wrong codes so far: how many tries are left. */
fun wrongCodeText(wrongCodes: Int): UiText =
    UiText.Plural(R.plurals.link_wrong_code, (LinkRequest.MAX_ATTEMPTS - wrongCodes).coerceAtLeast(0))
