package io.github.loopholetv.link

import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** What a request says about itself before its body is read. [toString] leaves out the challenge and signature. */
data class LinkHead(
    val method: String,
    /** The request target as signed: see [LinkAuth.canonicalTarget]. */
    val path: String,
    val remote: String,
    val groupId: String?,
    val challenge: String?,
    /** The caller's own random value for this request; see [LinkAuth]. */
    val nonce: String?,
    val signature: String?,
    val sealedLength: Long,
) {
    override fun toString() = "LinkHead(method=$method, remote=$remote, sealedLength=$sealedLength)" // not UI text
}

sealed interface LinkVerdict {
    /** [toString] leaves out the challenge and the group's key. */
    data class Accepted(val group: LinkGroup, val challenge: String, val nonce: String) : LinkVerdict {
        /** What keys and binds this exchange: both sides contributed to it. */
        val exchange: String get() = challenge + nonce

        override fun toString() = "Accepted(group=$group)" // not UI text
    }

    /**
     * 401 bad or missing signature, 403 a group this TV does not hold, 410 this TV holds none,
     * 429 too many failures, 503 this TV has not finished starting.
     */
    data class Refused(val code: Int) : LinkVerdict
}

/**
 * Who may call this TV's linked-TV routes. A caller asks for a challenge, signs its request with the
 * group's key (HMAC-SHA256 over method, target, challenge, its own random nonce, the recipient's
 * TV id, group id and the sealed body's length) and sends the group id, challenge, nonce and
 * signature as headers. Keys derive from the challenge and the nonce together, so a peer that
 * repeats a challenge still gets a fresh key. A challenge is good for one request
 * from the address it was issued to, within 30 seconds, whether that request is accepted or not.
 * No clock is shared between TVs.
 *
 * At most [MAX_OUTSTANDING] challenges are held (the remote holding the most loses its oldest
 * first) and [MAX_PER_REMOTE] per remote (its own oldest goes first). A remote can ask for
 * [MAX_ISSUED] in [ISSUE_WINDOW_MS], and after [MAX_FAILURES] malformed or wrongly signed requests
 * within a minute it is locked out for a minute. A request naming a challenge that is not held for
 * it (unknown, evicted, spent, expired) is refused without counting against the remote. Nothing
 * here logs or returns a challenge, key or signature other than to the caller that asked for the
 * challenge.
 *
 * [group] is the group this TV holds now; [selfId] is this TV's id (null until known) and [ready]
 * says the group has been read from storage: until both hold, requests get 503 rather than a
 * wrong 410. Safe to call from any thread.
 */
class LinkAuth(
    private val group: () -> LinkGroup?,
    private val clockMs: () -> Long,
    private val selfId: () -> String?,
    private val ready: () -> Boolean = { true },
    private val random: SecureRandom = SecureRandom(),
) {
    private class Issued(val remote: String, val expiresAtMs: Long)

    private val lock = Any()
    private val outstanding = LinkedHashMap<String, Issued>()
    private val issuedAt = HashMap<String, ArrayDeque<Long>>()
    private val failedAt = HashMap<String, ArrayDeque<Long>>()
    private val lockedUntil = HashMap<String, Long>()

    /** A new one-time challenge (32 hex digits) for [remote], or null while [remote] is locked out or asking too often. */
    fun challenge(remote: String): String? = synchronized(lock) {
        val now = clockMs()
        if (isLocked(remote, now)) return null
        val times = issuedAt.getOrPut(remote) { ArrayDeque() }
        while (times.isNotEmpty() && now - times.first() >= ISSUE_WINDOW_MS) times.removeFirst()
        if (times.size >= MAX_ISSUED) return null
        times.addLast(now)
        trimTracking(now)
        dropExpired(now)
        val bytes = ByteArray(16).also(random::nextBytes)
        val challenge = bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        outstanding[challenge] = Issued(remote, now + CHALLENGE_LIFETIME_MS)
        val mine = outstanding.entries.filter { it.value.remote == remote }
        if (mine.size > MAX_PER_REMOTE) outstanding.remove(mine.first().key)
        while (outstanding.size > MAX_OUTSTANDING) evictOne(challenge)
        challenge
    }

    /** The signature a TV holding [group] sends for this request. */
    fun signature(group: LinkGroup, method: String, path: String, challenge: String, nonce: String, recipient: String, sealedLength: Long): String =
        sign(group, method, path, challenge, nonce, recipient, sealedLength)

    fun verify(head: LinkHead): LinkVerdict = synchronized(lock) {
        val now = clockMs()
        // A challenge is spent by the first request from the remote it was issued to that names it,
        // whatever happens next. A caller that is not its owner leaves it where it is.
        val named = head.challenge?.takeIf { CHALLENGE.matches(it) }
        val issued = named?.let { key -> outstanding[key]?.takeIf { it.remote == head.remote }?.also { outstanding.remove(key) } }
        if (isLocked(head.remote, now)) return LinkVerdict.Refused(429)
        val self = selfId()
        if (!ready() || self == null) return LinkVerdict.Refused(503)
        val held = group() ?: return LinkVerdict.Refused(410)
        val groupId = head.groupId
        val challenge = head.challenge
        val nonce = head.nonce
        val signature = head.signature
        if (groupId == null || challenge == null || nonce == null || signature == null) return failed(head.remote, now, 401)
        if (named == null || !NONCE.matches(nonce)) return failed(head.remote, now, 401)
        if (!sameText(groupId, held.id)) return failed(head.remote, now, 403)
        // No usable challenge (unknown, evicted, spent, expired or someone else's): nothing is
        // compared and nothing is charged, since the caller cannot tell which of these it was.
        if (issued == null || now >= issued.expiresAtMs) return LinkVerdict.Refused(401)
        val expected = sign(held, head.method, head.path, challenge, nonce, self, head.sealedLength)
        if (!sameText(signature, expected)) return failed(head.remote, now, 401)
        LinkVerdict.Accepted(held, challenge, nonce)
    }

    /**
     * Makes room when the table is over its overall cap: takes the oldest challenge of the remote
     * holding the most. Among equal holders the one whose newest challenge (not counting
     * [justIssued], which is never a candidate) is the newest goes first, so the TV that is asking
     * now keeps its challenge.
     */
    private fun evictOne(justIssued: String) {
        val count = HashMap<String, Int>()
        val newestOther = HashMap<String, Int>()
        outstanding.entries.forEachIndexed { index, (key, issued) ->
            count[issued.remote] = (count[issued.remote] ?: 0) + 1
            if (key != justIssued) newestOther[issued.remote] = index
        }
        val victim = newestOther.keys.maxWithOrNull(compareBy<String> { count.getValue(it) }.thenBy { newestOther.getValue(it) })
        val key = outstanding.entries.firstOrNull { it.value.remote == victim && it.key != justIssued }?.key
            ?: outstanding.keys.first { it != justIssued }
        outstanding.remove(key)
    }

    private fun failed(remote: String, now: Long, code: Int): LinkVerdict {
        val times = failedAt.getOrPut(remote) { ArrayDeque() }
        while (times.isNotEmpty() && now - times.first() >= LOCK_MS) times.removeFirst()
        times.addLast(now)
        if (times.size >= MAX_FAILURES) {
            lockedUntil[remote] = now + LOCK_MS
            failedAt.remove(remote)
        }
        return LinkVerdict.Refused(code)
    }

    private fun isLocked(remote: String, now: Long): Boolean {
        val until = lockedUntil[remote] ?: return false
        if (now < until) return true
        lockedUntil.remove(remote)
        return false
    }

    private fun dropExpired(now: Long) {
        val it = outstanding.entries.iterator()
        while (it.hasNext()) {
            if (now >= it.next().value.expiresAtMs) it.remove() else break
        }
    }

    /** Keeps the per-remote books from growing without bound. */
    private fun trimTracking(now: Long) {
        if (issuedAt.size > MAX_TRACKED) issuedAt.entries.removeAll { (_, t) -> t.isEmpty() || now - t.last() >= ISSUE_WINDOW_MS }
        if (failedAt.size > MAX_TRACKED) failedAt.entries.removeAll { (_, t) -> t.isEmpty() || now - t.last() >= LOCK_MS }
        if (lockedUntil.size > MAX_TRACKED) lockedUntil.entries.removeAll { (_, until) -> now >= until }
    }

    companion object {
        const val CHALLENGE_LIFETIME_MS = 30_000L
        const val MAX_OUTSTANDING = 64
        const val MAX_PER_REMOTE = 8
        const val MAX_ISSUED = 20
        const val ISSUE_WINDOW_MS = 10_000L
        const val MAX_FAILURES = 5
        const val LOCK_MS = 60_000L
        private const val MAX_TRACKED = 256
        private const val HMAC = "HmacSHA256"
        private const val AUTH_INFO = "loophole-link-auth"
        private const val CONTEXT = "loophole-link-v2"
        private val NONCE = Regex("[0-9a-f]{32}")
        private val CHALLENGE = Regex("[0-9a-f]{32}")

        /** [signature], for callers that hold no [LinkAuth] (the sending side). */
        fun sign(group: LinkGroup, method: String, path: String, challenge: String, nonce: String, recipient: String, sealedLength: Long): String {
            val key = LinkFrames.hkdf(group.key, group.id.toByteArray(Charsets.UTF_8), AUTH_INFO)
            val mac = Mac.getInstance(HMAC).apply { init(SecretKeySpec(key, HMAC)) }
            val message = listOf(CONTEXT, method, path, challenge, nonce, recipient, group.id, sealedLength.toString()).joinToString("\n")
            return mac.doFinal(message.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        }

        /**
         * The request target both sides sign: [path], then the query sorted by name and percent
         * encoded, so the signature does not depend on the order a query was written in.
         */
        fun canonicalTarget(path: String, query: Map<String, String>): String {
            if (query.isEmpty()) return path
            return path + "?" + query.toSortedMap().entries.joinToString("&") { (k, v) ->
                URLEncoder.encode(k, "UTF-8") + "=" + URLEncoder.encode(v, "UTF-8")
            }
        }

        /** Constant-time comparison. */
        private fun sameText(a: String, b: String) =
            MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))
    }
}
