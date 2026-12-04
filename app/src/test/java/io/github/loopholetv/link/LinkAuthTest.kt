package io.github.loopholetv.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkAuthTest {
    private var now = 1_000_000L
    private var held: LinkGroup? = LinkGroup("group-1", ByteArray(32) { 5 }, emptyList())
    private var ready = true
    private var self: String? = "tv-self"
    private val nonce = "a".repeat(32)
    private val auth = LinkAuth({ held }, { now }, { self }, { ready })
    private val group get() = held!!

    private fun head(
        challenge: String?,
        signature: String?,
        method: String = "POST",
        path: String = "/l/thing",
        remote: String = "10.0.0.2",
        groupId: String? = group.id,
        length: Long = 40,
        nonce: String? = this.nonce,
    ) = LinkHead(method, path, remote, groupId, challenge, nonce, signature, length)

    /** A fresh challenge for [remote] and the signature a TV holding [signer] would send for it. */
    private fun signed(
        signer: LinkGroup = group,
        remote: String = "10.0.0.2",
        method: String = "POST",
        path: String = "/l/thing",
        length: Long = 40,
        signedNonce: String = nonce,
        recipient: String = "tv-self",
    ): Pair<String, String> {
        val c = auth.challenge(remote)!!
        return c to auth.signature(signer, method, path, c, signedNonce, recipient, length)
    }

    private fun refusedWith(verdict: LinkVerdict): Int = (verdict as LinkVerdict.Refused).code

    @Test fun aGoodRequestIsAccepted() {
        val (c, sig) = signed()
        val verdict = auth.verify(head(c, sig))
        assertTrue(verdict is LinkVerdict.Accepted)
        verdict as LinkVerdict.Accepted
        assertEquals(group, verdict.group)
        assertEquals(c, verdict.challenge)
        assertEquals(c + nonce, verdict.exchange)
    }

    @Test fun theSignatureCoversTheCallersNonceAndTheRecipient() {
        run {
            now += 61_000
            val (c, s) = signed(signedNonce = "b".repeat(32))
            assertEquals(401, refusedWith(auth.verify(head(c, s))))
        }
        run {
            now += 61_000
            val (c, s) = signed(recipient = "another-tv")
            assertEquals(401, refusedWith(auth.verify(head(c, s))))
        }
    }

    @Test fun aMissingOrMalformedNonceIsRefused() {
        for (bad in listOf(null, "", "short", "A".repeat(32), "g".repeat(32), "a".repeat(33))) {
            now += 61_000
            val (c, s) = signed()
            assertEquals(bad.toString(), 401, refusedWith(auth.verify(head(c, s, nonce = bad))))
        }
    }

    @Test fun beforeTheGroupIsLoadedTheAnswerIs503() {
        val (c, s) = signed()
        ready = false
        assertEquals(503, refusedWith(auth.verify(head(c, s))))
        ready = true
        val (c2, s2) = signed()
        self = null
        assertEquals(503, refusedWith(auth.verify(head(c2, s2))))
        self = "tv-self"
        val (c3, s3) = signed()
        held = null
        ready = false
        assertEquals(503, refusedWith(auth.verify(head(c3, s3, groupId = "group-1"))))
    }

    @Test fun oneRemoteCannotEvictAnotherRemotesChallenges() {
        val (other, otherSig) = signed(remote = "10.0.0.7")
        val mine = (1..LinkAuth.MAX_PER_REMOTE + 1).map { signed(remote = "10.0.0.2") }
        assertEquals(401, refusedWith(auth.verify(head(mine.first().first, mine.first().second))))
        assertTrue(auth.verify(head(mine.last().first, mine.last().second)) is LinkVerdict.Accepted)
        assertTrue(auth.verify(head(other, otherSig, remote = "10.0.0.7")) is LinkVerdict.Accepted)
    }

    @Test fun challengesAre32HexAndDiffer() {
        val a = auth.challenge("10.0.0.2")!!
        val b = auth.challenge("10.0.0.2")!!
        assertTrue(Regex("[0-9a-f]{32}").matches(a))
        assertTrue(a != b)
    }

    @Test fun challengeIsSingleUse() {
        val (c, sig) = signed()
        assertTrue(auth.verify(head(c, sig)) is LinkVerdict.Accepted)
        assertEquals(401, refusedWith(auth.verify(head(c, sig))))
    }

    @Test fun replayedChallengeIsRefused() {
        val (c, sig) = signed()
        // A failed first use consumes it, too: the right signature afterwards does not help.
        assertEquals(401, refusedWith(auth.verify(head(c, "0".repeat(64)))))
        assertEquals(401, refusedWith(auth.verify(head(c, sig))))
    }

    @Test fun anUnknownChallengeIsRefused() {
        val sig = auth.signature(group, "POST", "/l/thing", "f".repeat(32), nonce, "tv-self", 40)
        assertEquals(401, refusedWith(auth.verify(head("f".repeat(32), sig))))
    }

    @Test fun challengeExpiresAfter30Seconds() {
        val (c, sig) = signed()
        now += 30_001
        assertEquals(401, refusedWith(auth.verify(head(c, sig))))
        val (c2, sig2) = signed()
        now += 29_999
        assertTrue(auth.verify(head(c2, sig2)) is LinkVerdict.Accepted)
    }

    @Test fun aChallengeBelongsToTheRemoteThatAskedForIt() {
        val (c, sig) = signed(remote = "10.0.0.2")
        assertEquals(401, refusedWith(auth.verify(head(c, sig, remote = "10.0.0.3"))))
    }

    @Test fun signatureCoversMethodPathChallengeGroupAndLength() {
        // Refusals count against the remote, so each case starts a minute later.
        val base = { now += 61_000; signed() }
        run { val (c, s) = base(); assertEquals(401, refusedWith(auth.verify(head(c, s, method = "GET")))) }
        run { val (c, s) = base(); assertEquals(401, refusedWith(auth.verify(head(c, s, path = "/l/other")))) }
        run { val (c, s) = base(); assertEquals(401, refusedWith(auth.verify(head(c, s, length = 41)))) }
        // Another challenge: the signature is for the first one.
        run {
            val (_, s) = base()
            val c2 = auth.challenge("10.0.0.2")!!
            assertEquals(401, refusedWith(auth.verify(head(c2, s))))
        }
        // The same key under another group id, and another key under the same id.
        run {
            now += 61_000
            val (c, s) = signed(signer = LinkGroup("group-2", group.key, emptyList()))
            assertEquals(401, refusedWith(auth.verify(head(c, s))))
        }
        run {
            now += 61_000
            val (c, s) = signed(signer = LinkGroup(group.id, ByteArray(32) { 6 }, emptyList()))
            assertEquals(401, refusedWith(auth.verify(head(c, s))))
        }
        // And the untouched request still passes.
        run { val (c, s) = base(); assertTrue(auth.verify(head(c, s)) is LinkVerdict.Accepted) }
    }

    @Test fun theSignatureIsLowerCaseHex() {
        val s = auth.signature(group, "GET", "/l/x", "c".repeat(32), nonce, "tv-self", 0)
        assertTrue(s, Regex("[0-9a-f]{64}").matches(s))
    }

    @Test fun foreignGroupIsRefused() {
        val (c, s) = signed()
        assertEquals(403, refusedWith(auth.verify(head(c, s, groupId = "group-9"))))
    }

    @Test fun noGroupGives410() {
        val (c, s) = signed()
        held = null
        assertEquals(410, refusedWith(auth.verify(head(c, s, groupId = "group-1"))))
        assertEquals(410, refusedWith(auth.verify(head(null, null, groupId = null))))
    }

    @Test fun missingHeadersGive401() {
        val (c, s) = signed()
        assertEquals(401, refusedWith(auth.verify(head(c, s, groupId = null))))
        val (c2, s2) = signed()
        assertEquals(401, refusedWith(auth.verify(head(null, s2))))
        assertEquals(401, refusedWith(auth.verify(head(c2, null))))
        assertEquals(401, refusedWith(auth.verify(head(null, null, groupId = null))))
    }

    @Test fun fiveFailuresLockTheRemoteForAMinute() {
        val (c, s) = signed(remote = "10.0.0.9")
        repeat(5) {
            val bad = auth.challenge("10.0.0.9")!!
            assertEquals(401, refusedWith(auth.verify(head(bad, "0".repeat(64), remote = "10.0.0.9"))))
        }
        assertEquals(429, refusedWith(auth.verify(head(c, s, remote = "10.0.0.9"))))
        assertNull(auth.challenge("10.0.0.9"))
        // Another remote is not affected.
        val (c2, s2) = signed(remote = "10.0.0.8")
        assertTrue(auth.verify(head(c2, s2, remote = "10.0.0.8")) is LinkVerdict.Accepted)
        now += 59_000
        assertNull(auth.challenge("10.0.0.9"))
        now += 2_000
        val (c3, s3) = signed(remote = "10.0.0.9")
        assertTrue(auth.verify(head(c3, s3, remote = "10.0.0.9")) is LinkVerdict.Accepted)
    }

    @Test fun failuresSpreadOverMoreThanAMinuteDoNotLock() {
        repeat(4) {
            val c = auth.challenge("10.0.0.9")!!
            auth.verify(head(c, "0".repeat(64), remote = "10.0.0.9"))
        }
        now += 61_000
        val c = auth.challenge("10.0.0.9")!!
        assertEquals(401, refusedWith(auth.verify(head(c, "0".repeat(64), remote = "10.0.0.9"))))
        val (c2, s2) = signed(remote = "10.0.0.9")
        assertTrue(auth.verify(head(c2, s2, remote = "10.0.0.9")) is LinkVerdict.Accepted)
    }

    @Test fun outstandingChallengesAreCapped() {
        val (first, firstSig) = signed(remote = "10.1.0.0")
        var lastC = ""
        var lastSig = ""
        for (i in 1..70) {
            val (c, s) = signed(remote = "10.1.0.$i")
            lastC = c
            lastSig = s
        }
        assertEquals(401, refusedWith(auth.verify(head(first, firstSig, remote = "10.1.0.0"))))
        assertTrue(auth.verify(head(lastC, lastSig, remote = "10.1.0.70")) is LinkVerdict.Accepted)
    }

    @Test fun oneRemoteCanAskForTwentyChallengesInTenSeconds() {
        repeat(20) { assertNotNull(auth.challenge("10.0.0.5")) }
        assertNull(auth.challenge("10.0.0.5"))
        assertNotNull(auth.challenge("10.0.0.6"))
        now += 10_001
        assertNotNull(auth.challenge("10.0.0.5"))
    }

    @Test fun verdictNeverEchoesTheSignature() {
        val (c, s) = signed()
        val h = head(c, s)
        assertFalse(h.toString(), s in h.toString())
        assertFalse(h.toString(), c in h.toString())
        val accepted = auth.verify(h)
        assertFalse(accepted.toString(), s in accepted.toString())
        assertFalse(accepted.toString(), c in accepted.toString())
        assertFalse(accepted.toString(), group.key.joinToString("") { "%02x".format(it) } in accepted.toString())
        val refused = auth.verify(head(c, s))
        assertFalse(refused.toString(), s in refused.toString())
        assertFalse(refused.toString(), c in refused.toString())
    }
}
