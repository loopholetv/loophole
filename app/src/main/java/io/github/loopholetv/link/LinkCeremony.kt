package io.github.loopholetv.link

import io.github.loopholetv.cast.CastAnnounce
import io.github.loopholetv.cast.CastPeer
import io.github.loopholetv.cast.net.HttpRequest
import io.github.loopholetv.cast.net.HttpResponse
import io.github.loopholetv.cast.net.LocalHttpServer
import io.github.loopholetv.setup.HoldReasons
import io.github.loopholetv.setup.SetupHost
import io.github.loopholetv.setup.SetupWire
import java.io.EOFException
import java.io.IOException
import java.net.InetAddress
import java.security.KeyPair
import java.security.MessageDigest
import java.security.PublicKey
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import okhttp3.Call

/** Which side of a link ceremony a TV is on. */
enum class LinkRole {
    /** The TV being linked: it shows the code. */
    SHOWS_CODE,

    /** The TV the person stands at: it types the code and starts the link. */
    ENTERS_CODE,
}

/** Why a link did not happen. */
enum class LinkFailure { CANCELLED, EXPIRED, WRONG_CODES, OFFLINE, OLDER_VERSION, BUSY, DECLINED, THROTTLED }

/** Where a link between two TVs stands, on this TV. */
sealed interface LinkState {
    data object Idle : LinkState

    /**
     * Another TV asks to link with this one ([peerName]); nothing is shown full screen and no code
     * exists on screen until the person chooses to show it. [leavesGroup] as in [ShowingCode].
     */
    data class Requested(val peerName: String, val leavesGroup: Boolean) : LinkState

    /**
     * This TV is the one being linked: show [code] until the request ends. [peerName] is the other
     * TV; [leavesGroup] says this TV's current group is dropped for the other's. [toString] leaves
     * the code out.
     */
    class ShowingCode(val peerName: String, val code: String, val leavesGroup: Boolean) : LinkState {
        override fun equals(other: Any?) = other is ShowingCode &&
            other.peerName == peerName && other.leavesGroup == leavesGroup && MessageDigest.isEqual(other.code.toByteArray(), code.toByteArray())
        override fun hashCode() = (peerName.hashCode() * 31 + code.hashCode()) * 31 + leavesGroup.hashCode()
        override fun toString() = "ShowingCode(peerName=$peerName, leavesGroup=$leavesGroup)" // not UI text
    }

    /**
     * This TV types the code [peerName] shows; [wrongCodes] counts the wrong ones so far. [otherLeaves]:
     * [peerName] turned out to be in another group, which it leaves once the code is typed again.
     */
    data class EnteringCode(val peerName: String, val wrongCodes: Int, val otherLeaves: Boolean = false) : LinkState

    /** Connecting, or the right code arrived and the link is being made. */
    data object Working : LinkState

    /** A code was typed before the other TV's person agreed to show one: the code is kept and sent again until they do. */
    data object Waiting : LinkState

    data class Done(val peerName: String) : LinkState

    data class Failed(val reason: LinkFailure) : LinkState
}

/**
 * One pending request to link, on the TV that shows the code. It allows [MAX_ATTEMPTS] wrong
 * codes and lasts until [expiresAtMs], and it can be used once. A try is a key confirmation made
 * with the code (see [LinkExchange]); the code itself is never compared or sent.
 *
 * [clock] must be monotonic (`SystemClock.elapsedRealtime`-style) so a wall-clock change cannot
 * stretch or shorten the lifetime; [expiresAtMs] is on the same clock.
 */
class LinkRequest(
    val id: String,
    val code: String,
    private val clock: () -> Long,
    expiresAtMs: Long,
    private var attemptsLeft: Int = MAX_ATTEMPTS,
) {
    init {
        require(attemptsLeft > 0) { "attemptsLeft must be positive" }
    }

    @Volatile var expiresAtMs: Long = expiresAtMs
        private set

    sealed interface Outcome {
        /** The confirmation was right. The request stays open until [markUsed]. */
        data object Accepted : Outcome
        data class WrongCode(val left: Int) : Outcome

        /** That was the last try. */
        data object OutOfTries : Outcome
        data object Cancelled : Outcome
        data object Expired : Outcome
    }

    private val ended = AtomicReference<Outcome?>(null)
    private val guessLock = Any()

    /**
     * Runs one try: [confirms] says whether the other TV's confirmation was right. Tries are
     * serialised so the limit holds under parallel calls; [cancel] never waits for them.
     */
    fun tryConfirm(confirms: () -> Boolean): Outcome {
        ended.get()?.let { return endedAs(it) }
        if (clock() >= expiresAtMs) return end(Outcome.Expired)
        synchronized(guessLock) {
            ended.get()?.let { return endedAs(it) }
            if (confirms()) return Outcome.Accepted
            attemptsLeft--
            if (attemptsLeft <= 0) return end(Outcome.OutOfTries)
            ended.get()?.let { return endedAs(it) }
            return Outcome.WrongCode(attemptsLeft)
        }
    }

    /** Spends the request after a right confirmation; false when it ended meanwhile. */
    fun markUsed(): Boolean = ended.compareAndSet(null, Outcome.Cancelled)

    /** Starts the lifetime again from [now], once the person has asked to see the code. */
    fun extendFrom(now: Long, lifetimeMs: Long) {
        expiresAtMs = now + lifetimeMs
    }

    /** Ends the request. */
    fun cancel() {
        ended.compareAndSet(null, Outcome.Cancelled)
    }

    private fun end(outcome: Outcome): Outcome {
        ended.compareAndSet(null, outcome)
        return endedAs(ended.get()!!)
    }

    private fun endedAs(outcome: Outcome): Outcome = when (outcome) {
        Outcome.Expired, Outcome.OutOfTries -> outcome
        else -> Outcome.Cancelled
    }

    /** Leaves out the id and the code: either lets another TV in. */
    override fun toString() = "LinkRequest(ended=${ended.get() != null})" // not UI text

    companion object {
        const val MAX_ATTEMPTS = 3
        const val LIFETIME_MS = 2 * 60 * 1000L
        const val CODE_LENGTH = 4

        private val random = SecureRandom()

        /** Four digits, every code equally likely. */
        fun newCode(): String = random.nextInt(10_000).toString().padStart(4, '0')
    }
}

/** This TV's side of the three link routes: one request slot, and the rules around it. */
internal class LinkCeremonyHost(
    private val peerById: (String) -> CastPeer?,
    /** Whether some TV in the peer list has this address; checked before an ask is read. */
    private val isPeerHost: (String) -> Boolean,
    private val clock: () -> Long,
    private val isLocal: (InetAddress) -> Boolean,
    private val currentGroup: () -> LinkGroup?,
    private val self: suspend () -> LinkedTv,
    private val saveGroup: suspend (LinkGroup) -> Unit,
    private val newGroup: () -> LinkGroup,
    private val wallClock: () -> Long,
    private val listener: Listener,
    private val lifetimeMs: Long = LinkRequest.LIFETIME_MS,
    private val newCode: () -> String = LinkRequest::newCode,
    private val newId: () -> String = { SetupHost.newRequestId() },
    private val work: CoroutineDispatcher = Dispatchers.IO,
    /** While any reason is on, an ask is refused as busy. */
    private val holds: HoldReasons = HoldReasons(),
) {
    /** Called with [lock] held: must not block. */
    interface Listener {
        /** Another TV asks to link: ask the person first ([slot]'s code is not shown yet). [leavesGroup]: this TV's group is dropped for the other's. */
        fun requested(slot: Slot, leavesGroup: Boolean)

        /** The other TV's group turned out to replace this TV's: the person must be told before it does. */
        fun warned(slot: Slot)

        /** The right code arrived: the link is being made. */
        fun accepted(slot: Slot)

        /** The link was made and the other TV has its answer. */
        fun linked(slot: Slot)

        /** The request ended without one: by the other TV, by wrong codes, by time or by a failure. */
        fun ended(slot: Slot, reason: End)
    }

    enum class End(val wire: String) {
        CANCELLED("cancelled"),
        EXPIRED("expired"),
        WRONG_CODES("wrong_codes"),
        DECLINED("declined"),
        FAILED("failed"),
    }

    /** The link this TV is part of. Never printed with its id or code. */
    class Slot(val role: LinkRole, val peer: CastPeer, val request: LinkRequest?) {
        /** The code is on screen (the TV that shows it): the person agreed to the request. */
        @Volatile var shown = false

        /** This TV's group is dropped for the other's, and the person has been told. */
        @Volatile var leavesGroup = false

        /** What the code unlocks and what both TVs agreed to, for the TV that shows the code. */
        var keys: LinkExchange.Keys? = null
        var transcript: ByteArray? = null

        /** The TV that types the code: its key pair and the other TV's public key, as sent. */
        var keyPair: KeyPair? = null
        var peerPublic: PublicKey? = null
        var peerPublicBytes: ByteArray? = null

        /** The other TV said it holds a group (see [LinkCeremonyHost.HAS_GROUP]). */
        var targetGrouped = false

        /** The other TV's request id once known (always, for the TV that shows the code). */
        @Volatile var id: String? = request?.id

        /** Wrong codes counted by the TV that types them. */
        var wrongCodes = 0

        /** True while a code is on its way to the other TV; such a send is always allowed to finish. Guarded by the controller's lock. */
        var attemptInFlight = false

        /** Back or the end of the time came while a send was on its way: once it has finished without linking, the link ends this way. */
        var endAfterAttempt: LinkCeremonyHost.End? = null

        /** Set once the right code arrived; the link then can't be cancelled. */
        var accepted = false
        override fun toString() = "Slot(role=$role, accepted=$accepted)" // not UI text
    }

    private class Gone(val reason: String, val host: String)

    val lock = Any()
    private var slot: Slot? = null
    private var groupInFlight = false
    private val gone = object : LinkedHashMap<String, Gone>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Gone>?) = size > MAX_GONE
    }
    private val lastAskAt = HashMap<String, Long>()
    private val wrongGuesses = HashMap<String, MutableList<Long>>()
    private val throttledUntil = HashMap<String, Long>()
    private val allWrongGuesses = ArrayList<Long>()
    private var allThrottledUntil = 0L
    private val prompts = ArrayList<Long>()

    /** Adds the routes to [server]. Call once. */
    fun register(server: LocalHttpServer) {
        server.route("POST", ASK, SMALL_BODY, SMALL_BODY_TIMEOUT_MS) { req, res -> guarded(res) { ask(req, res) } }
        server.route("POST", GROUP, MAX_SEALED_BYTES, GROUP_BODY_TIMEOUT_MS) { req, res -> guarded(res) { group(req, res) } }
        server.route("POST", CANCEL, SMALL_BODY, SMALL_BODY_TIMEOUT_MS) { req, res -> guarded(res) { cancel(req, res) } }
    }

    override fun toString() = "LinkCeremonyHost(${synchronized(lock) { slot }})" // not UI text

    // For the controller (all under [lock]).

    fun current(): Slot? = synchronized(lock) { slot }

    /** Takes the slot to link with [peer], whose code this TV will type; null while it is taken. */
    fun startEntering(peer: CastPeer): Slot? = synchronized(lock) {
        if (slot != null || groupInFlight) return null
        Slot(LinkRole.ENTERS_CODE, peer, null).also {
            it.keyPair = LinkExchange.newKeyPair()
            slot = it
        }
    }

    /** The person agreed to the request on [s]: its code may be shown, and its time starts now. */
    fun show(s: Slot): Boolean = synchronized(lock) {
        if (slot !== s || s.shown || s.role != LinkRole.SHOWS_CODE) return false
        s.shown = true
        s.request!!.extendFrom(clock(), lifetimeMs)
        true
    }

    /**
     * Frees the slot if [s] still holds it (false otherwise, or once the right code arrived and the
     * link is being made). [notify] tells the listener; the controller passes false for its own endings.
     */
    fun end(s: Slot, reason: End, notify: Boolean = false): Boolean = synchronized(lock) {
        if (slot !== s || s.accepted) return false
        release(s, reason, notify)
        true
    }

    /** Frees the slot if [s] holds it, even while the link is made: for failures nothing else will clean up. */
    fun abandon(s: Slot, notify: Boolean): Boolean = synchronized(lock) {
        if (slot !== s) return false
        release(s, End.FAILED, notify)
        true
    }

    private fun release(s: Slot, reason: End, notify: Boolean) {
        slot = null
        s.request?.cancel()
        s.id?.let { gone[it] = Gone(reason.wire, s.peer.host) }
        if (notify) listener.ended(s, reason)
    }

    /** Ends a link this TV typed the code for: the other TV used the request. */
    fun finish(s: Slot): Boolean = synchronized(lock) {
        if (slot !== s) return false
        slot = null
        s.id?.let { gone[it] = Gone(USED, s.peer.host) }
        true
    }

    // Routes

    /** A reply decided under [lock] and sent after it. */
    private class Answer(val code: Int, vararg val fields: Pair<String, Any>)

    /** Turns anything unexpected into a 500 instead of an escaped error. */
    private suspend fun guarded(res: HttpResponse, route: suspend () -> Unit) {
        try {
            route()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            replyIfUnanswered(res, Answer(500))
        } catch (_: OutOfMemoryError) {
            replyIfUnanswered(res, Answer(500))
        }
    }

    /** The dotted IPv4 text of the caller, when it is on the local network. */
    private fun hostOf(req: HttpRequest): String? {
        if (!isLocal(req.remote)) return null
        return SetupHost.ipv4Text(req.remote)
    }

    private suspend fun ask(req: HttpRequest, res: HttpResponse) {
        val host = hostOf(req) ?: return reply(res, Answer(403))
        synchronized(lock) { screen(host) }?.let { return reply(res, it) }
        val body = readSmall(req)?.let(SetupWire::parse) ?: return reply(res, Answer(400))
        val from = body.string("from") ?: return reply(res, Answer(400))
        val publicBytes = body.string("pub")?.let(LinkExchange::unhex) ?: return reply(res, Answer(400))
        val publicKey = LinkExchange.decodePublic(publicBytes) ?: return reply(res, Answer(400))
        val me = self().id
        reply(res, synchronized(lock) { takeAsk(from, host, publicBytes, publicKey, me) })
    }

    private fun takeAsk(from: String, host: String, publicBytes: ByteArray, publicKey: PublicKey, meId: String): Answer {
        if (throttled(host)) return Answer(429)
        val peer = peerById(from) ?: return Answer(403)
        if (peer.host != host) return Answer(403)
        // A TV that predates linking is turned away (404: the other side shows "on an older version").
        if (peer.sync < CastAnnounce.MIN_LINK_SYNC) return Answer(404)
        val mine = currentGroup()
        val theirs = peer.grp
        if (mine != null && theirs != null && theirs == groupTag(mine.id)) return Answer(409, ERROR to LINKED)
        if (holds.held || slot != null || groupInFlight) return Answer(409, ERROR to BUSY)
        if (tooSoon(host)) return Answer(429)
        val now = clock()
        // Unasked prompts are scarce, from whoever they come: a device can't fill the screen with them.
        prompts.removeAll { now - it > PROMPT_WINDOW_MS }
        if (prompts.isNotEmpty() && now - prompts.last() < GLOBAL_ASK_GAP_MS) return Answer(429)
        if (prompts.size >= MAX_PROMPTS) return Answer(429)
        val pair = LinkExchange.newKeyPair()
        val ownBytes = pair.public.encoded
        val id = newId()
        val code = newCode()
        val transcript = LinkExchange.transcript(id, publicBytes, ownBytes, peer.id, meId)
        val z = LinkExchange.secret(pair.private, publicKey) ?: return Answer(400)
        val keys = LinkExchange.derive(z, transcript, code)
        z.fill(0)
        prompts += now
        lastAskAt[host] = now
        val s = Slot(LinkRole.SHOWS_CODE, peer, LinkRequest(id, code, clock, now + lifetimeMs))
        s.keys = keys
        s.transcript = transcript
        // Both TVs are in a group: the one that types the code wins, and this TV leaves its own.
        s.leavesGroup = mine != null && theirs != null
        slot = s
        listener.requested(s, s.leavesGroup)
        return Answer(200, "id" to id, "pub" to LinkExchange.hex(ownBytes))
    }

    /** What can be refused before an ask body is read: a throttled or unknown address. */
    private fun screen(host: String): Answer? {
        if (throttled(host)) return Answer(429)
        if (!isPeerHost(host)) return Answer(403)
        return null
    }

    internal fun throttled(host: String): Boolean {
        val now = clock()
        if (now < allThrottledUntil) return true
        val until = throttledUntil[host] ?: return false
        if (now < until) return true
        throttledUntil.remove(host)
        return false
    }

    private fun tooSoon(host: String): Boolean =
        lastAskAt[host]?.let { clock() - it < MIN_ASK_GAP_MS } ?: false

    /**
     * A wrong code from [host]. Counted per address in a sliding window, and across all addresses
     * too, whether its request then runs out of tries, is cancelled or expires; enough of them
     * throttle the address, or every address.
     */
    internal fun recordWrongGuess(host: String) {
        val now = clock()
        val recent = wrongGuesses.getOrPut(host) { ArrayList() }
        recent.removeAll { now - it > WRONG_GUESS_WINDOW_MS }
        recent += now
        if (recent.size >= WRONG_GUESSES_BEFORE_THROTTLE) {
            throttledUntil[host] = now + THROTTLE_MS
            recent.clear()
        }
        allWrongGuesses.removeAll { now - it > WRONG_GUESS_WINDOW_MS }
        allWrongGuesses += now
        if (allWrongGuesses.size >= ALL_WRONG_GUESSES_BEFORE_THROTTLE) {
            allThrottledUntil = now + THROTTLE_MS
            allWrongGuesses.clear()
        }
        if (wrongGuesses.size > MAX_TRACKED) wrongGuesses.entries.removeAll { (_, t) -> t.isEmpty() }
    }

    private sealed interface Gate {
        class Refuse(val answer: Answer, val drain: Boolean = false) : Gate
        class Go(val slot: Slot) : Gate
    }

    private suspend fun group(req: HttpRequest, res: HttpResponse) {
        val host = hostOf(req) ?: return reply(res, Answer(403))
        val id = req.query["id"] ?: return reply(res, Answer(404))
        when (val gate = synchronized(lock) { gateGroup(id, host) }) {
            is Gate.Refuse -> {
                if (gate.drain) withContext(work) { drain(req) }
                reply(res, gate.answer)
            }
            is Gate.Go -> try {
                receive(gate.slot, id, host, req, res)
            } catch (e: CancellationException) {
                abandon(gate.slot, notify = true)
                throw e
            } catch (_: Exception) {
                abandon(gate.slot, notify = true)
                replyIfUnanswered(res, Answer(500, ERROR to End.FAILED.wire))
            } finally {
                synchronized(lock) { groupInFlight = false }
            }
        }
    }

    /** Only the request this TV is waiting on, from the TV it is with, gets past here. */
    private fun gateGroup(id: String, host: String): Gate {
        if (throttled(host)) return Gate.Refuse(Answer(429))
        val current = slot?.takeIf { it.role == LinkRole.SHOWS_CODE }
        if (current == null || current.request?.id != id) {
            val ended = gone[id] ?: return Gate.Refuse(Answer(404))
            return Gate.Refuse(Answer(410, ERROR to ended.reason), drain = ended.host == host)
        }
        if (current.peer.host != host) return Gate.Refuse(Answer(403))
        if (groupInFlight || current.accepted) return Gate.Refuse(Answer(409, ERROR to BUSY))
        // The person has not agreed to the request yet: nothing is tried, nothing counted.
        if (!current.shown) return Gate.Refuse(Answer(409, ERROR to WAITING), drain = true)
        groupInFlight = true
        return Gate.Go(current)
    }

    private suspend fun receive(s: Slot, id: String, host: String, req: HttpRequest, res: HttpResponse) {
        val length = req.bodyLength
        if (length < MIN_BODY_BYTES || length > MAX_SEALED_BYTES) return reply(res, Answer(400))
        val body = withContext(work) {
            try {
                readFully(req, ByteArray(length.toInt()))
            } catch (_: IOException) {
                null
            }
        } ?: return reply(res, Answer(400))
        val keys = s.keys!!
        val transcript = s.transcript!!
        val given = body.copyOfRange(0, LinkExchange.CONFIRM_BYTES)
        val outcome = s.request!!.tryConfirm {
            LinkExchange.same(LinkExchange.confirmation(keys, LinkExchange.ENTERS, transcript), given)
        }
        when (outcome) {
            is LinkRequest.Outcome.WrongCode -> {
                synchronized(lock) { recordWrongGuess(host) }
                reply(res, Answer(409, ERROR to WRONG_CODE, "left" to outcome.left))
            }
            LinkRequest.Outcome.OutOfTries -> {
                synchronized(lock) {
                    recordWrongGuess(host)
                    end(s, End.WRONG_CODES, notify = true)
                }
                reply(res, Answer(410, ERROR to End.WRONG_CODES.wire))
            }
            LinkRequest.Outcome.Cancelled -> {
                val reason = synchronized(lock) {
                    end(s, End.CANCELLED, notify = true)
                    gone[id]?.reason ?: End.CANCELLED.wire
                }
                reply(res, Answer(410, ERROR to reason))
            }
            LinkRequest.Outcome.Expired -> {
                synchronized(lock) { end(s, End.EXPIRED, notify = true) }
                reply(res, Answer(410, ERROR to End.EXPIRED.wire))
            }
            LinkRequest.Outcome.Accepted -> accepted(s, id, body.copyOfRange(LinkExchange.CONFIRM_BYTES, body.size), res)
        }
    }

    /**
     * The confirmation was right: open the payload. If it brings a group that replaces this TV's own
     * and the person was not told so, nothing is replaced: the answer is [HAS_GROUP], and this TV's
     * screen now says it leaves its group. From the next right confirmation on the link goes ahead,
     * and cannot be cancelled.
     */
    private suspend fun accepted(s: Slot, id: String, sealed: ByteArray, res: HttpResponse) {
        val transcript = s.transcript!!
        val plain = LinkExchange.open(s.keys!!.entersToShows, sealed, id, LinkExchange.ENTERS, transcript)
        val payload = try {
            plain?.let(LinkPayload::decode)
        } finally {
            plain?.fill(0)
        }
        // The payload speaks for the TV that asked, and for no other.
        if (payload == null || payload.id != s.peer.id) {
            abandon(s, notify = true)
            return reply(res, Answer(400, ERROR to BAD_PAYLOAD))
        }
        val mine = currentGroup()
        if (payload.hasGroup && mine != null && mine.id != payload.groupId && !s.leavesGroup) {
            synchronized(lock) {
                if (slot === s) {
                    s.leavesGroup = true
                    listener.warned(s)
                }
            }
            return reply(res, Answer(409, ERROR to HAS_GROUP))
        }
        val ours = synchronized(lock) {
            (slot === s && s.request!!.markUsed()).also { ours ->
                if (ours) {
                    s.accepted = true
                    listener.accepted(s)
                }
            }
        }
        if (!ours) {
            return reply(res, Answer(410, ERROR to (synchronized(lock) { gone[id]?.reason } ?: End.CANCELLED.wire)))
        }
        withContext(NonCancellable) { commit(s, id, payload, res) }
    }

    /**
     * Decides which group the two TVs share (see [LinkController]), keeps it, and answers the TV that
     * typed the code with this TV's confirmation and its side of it, sealed. The group is saved
     * before the answer goes out, so the TV that typed the code never holds a group this one does not.
     */
    private suspend fun commit(s: Slot, id: String, payload: LinkPayload, res: HttpResponse) {
        val reply: ByteArray
        try {
            val me = self()
            val now = wallClock()
            val mine = currentGroup()
            val sender = LinkedTv(payload.id, payload.name.ifEmpty { payload.id }, now)
            val answer: LinkPayload
            val kept: LinkGroup
            if (payload.hasGroup) {
                // The TV that typed the code brings its group: this TV joins it.
                val sameHouse = mine != null && mine.id == payload.groupId
                val tvs = merge(listOf(sender) + payload.members.map { it.copy(lastSeenMs = now) } + if (sameHouse) mine!!.tvs else emptyList(), me.id)
                kept = LinkGroup(payload.groupId!!, payload.key!!, tvs)
                answer = LinkPayload(me.id, me.name, emptyList(), null, null)
            } else {
                // The TV that typed the code has none: this TV's group is the one they share.
                val base = mine ?: newGroup()
                kept = LinkGroup(base.id, base.key, merge(base.tvs + sender, me.id))
                answer = LinkPayload(me.id, me.name, merge(base.tvs, payload.id), base.id, base.key)
            }
            withContext(work) { saveGroup(kept) }
            val keys = s.keys!!
            val transcript = s.transcript!!
            val plain = answer.encode()
            reply = try {
                LinkExchange.confirmation(keys, LinkExchange.SHOWS, transcript) +
                    LinkExchange.seal(keys.showsToEnters, plain, id, LinkExchange.SHOWS, transcript)
            } finally {
                plain.fill(0)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            abandon(s, notify = true)
            return replyIfUnanswered(res, Answer(500, ERROR to End.FAILED.wire))
        }
        try {
            withContext(work) {
                res.start(200, OCTETS, reply.size.toLong())
                res.body.write(reply)
                res.body.flush()
            }
        } catch (_: IOException) {
            // The other TV went away; the group is kept anyway.
        }
        synchronized(lock) {
            if (slot === s) slot = null
            gone[id] = Gone(USED, s.peer.host)
            listener.linked(s)
        }
    }

    private suspend fun cancel(req: HttpRequest, res: HttpResponse) {
        val host = hostOf(req) ?: return reply(res, Answer(403))
        val id = req.query["id"] ?: return reply(res, Answer(404))
        // Who is asking is checked before the body is read; the body only carries the reason.
        synchronized(lock) { checkCancel(id, host) }?.let { return reply(res, it) }
        val reason = readSmall(req)?.let(SetupWire::parse)?.string("reason")
        reply(res, synchronized(lock) { takeCancel(id, host, reason) })
    }

    /** Null when [host] may cancel request [id] now. */
    private fun checkCancel(id: String, host: String): Answer? {
        val current = slot
        if (current == null || current.id != id) {
            val ended = gone[id] ?: return Answer(404)
            return Answer(410, ERROR to ended.reason)
        }
        if (current.peer.host != host) return Answer(403)
        if (current.accepted) return Answer(409, ERROR to BUSY)
        return null
    }

    private fun takeCancel(id: String, host: String, reason: String?): Answer {
        checkCancel(id, host)?.let { return it }
        val current = slot ?: return Answer(404)
        val why = End.entries.firstOrNull { it.wire == reason && it != End.FAILED } ?: End.CANCELLED
        end(current, why, notify = true)
        return Answer(200)
    }

    // Plumbing

    /** A small JSON body, or null when it can't be read. */
    private suspend fun readSmall(req: HttpRequest): ByteArray? {
        if (req.bodyLength !in 1..SMALL_BODY) return null
        return withContext(work) {
            try {
                readFully(req, ByteArray(req.bodyLength.toInt()))
            } catch (_: IOException) {
                null
            }
        }
    }

    private fun readFully(req: HttpRequest, out: ByteArray): ByteArray {
        var n = 0
        while (n < out.size) {
            val r = req.body.read(out, n, out.size - n)
            if (r < 0) throw EOFException()
            n += r
        }
        return out
    }

    private fun drain(req: HttpRequest) {
        val buf = ByteArray(8 * 1024)
        try {
            while (req.body.read(buf) >= 0) Unit
        } catch (_: IOException) {
            // The reply goes out anyway.
        }
    }

    private suspend fun reply(res: HttpResponse, answer: Answer) {
        val bytes = SetupWire.write(*answer.fields)
        withContext(work) {
            res.start(answer.code, SetupWire.JSON, bytes.size.toLong())
            res.body.write(bytes)
            res.body.flush()
        }
    }

    /** Best effort, for failure paths: the reply may have started, or the peer gone. */
    private suspend fun replyIfUnanswered(res: HttpResponse, answer: Answer) {
        try {
            withContext(NonCancellable) { reply(res, answer) }
        } catch (_: Exception) {
            // Already answered, or nobody to answer.
        }
    }

    companion object {
        const val ASK = "/l/link/ask"
        const val GROUP = "/l/link/group"
        const val CANCEL = "/l/link/cancel"

        const val SMALL_BODY = 4L * 1024
        const val SMALL_BODY_TIMEOUT_MS = 5_000L
        const val GROUP_BODY_TIMEOUT_MS = 10_000L

        /** A confirmation, then a nonce and a tag: nothing shorter can be a message of the exchange. */
        private const val MIN_BODY_BYTES = LinkExchange.CONFIRM_BYTES + 12 + 16L

        /** A payload names at most [LinkPayload.MAX_MEMBERS] TVs: this is far more than it needs. */
        const val MAX_SEALED_BYTES = 16L * 1024

        /** At most one ask per address in this time. */
        const val MIN_ASK_GAP_MS = 10_000L

        /** At most one prompt in this time, and [MAX_PROMPTS] in [PROMPT_WINDOW_MS], from all addresses together. */
        const val GLOBAL_ASK_GAP_MS = 30_000L
        const val MAX_PROMPTS = 5
        const val PROMPT_WINDOW_MS = 10 * 60_000L

        /** This many wrong codes from one address within [WRONG_GUESS_WINDOW_MS] throttle it for [THROTTLE_MS]: two requests' worth of tries. */
        const val WRONG_GUESSES_BEFORE_THROTTLE = 2 * LinkRequest.MAX_ATTEMPTS

        /** The same across every address together: a crowd of addresses is no faster than one. */
        const val ALL_WRONG_GUESSES_BEFORE_THROTTLE = 4 * LinkRequest.MAX_ATTEMPTS
        const val WRONG_GUESS_WINDOW_MS = 10 * 60_000L
        const val THROTTLE_MS = 10 * 60_000L

        internal const val ERROR = "error"
        internal const val BUSY = "busy"
        internal const val LINKED = "linked"
        internal const val WRONG_CODE = "wrong_code"
        internal const val BAD_PAYLOAD = "bad_payload"
        internal const val WAITING = "waiting"

        /** The answer to a payload that would replace this TV's group before its person was told. */
        internal const val HAS_GROUP = "has_group"
        internal const val USED = "used"
        private const val OCTETS = "application/octet-stream"
        private const val MAX_GONE = 32
        private const val MAX_TRACKED = 256

        /** [tvs] without duplicates and without [selfId]: a TV does not list itself. */
        fun merge(tvs: List<LinkedTv>, selfId: String): List<LinkedTv> =
            tvs.filter { it.id != selfId }.distinctBy { it.id }
    }
}
