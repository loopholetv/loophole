package io.github.loopholetv.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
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
        // The foreign attempt did not spend it.
        assertTrue(auth.verify(head(c, sig, remote = "10.0.0.2")) is LinkVerdict.Accepted)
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

    private fun badSignature() = "0".repeat(64)

    private fun assertNeverLocked(remote: String) {
        val (c, s) = signed(remote = remote)
        assertTrue(auth.verify(head(c, s, remote = remote)) is LinkVerdict.Accepted)
        assertNotNull(auth.challenge(remote))
    }

    @Test fun anUnknownChallengeIsRefusedWithoutCharge() {
        repeat(10) {
            val unknown = "%032x".format(it + 1)
            assertEquals(401, refusedWith(auth.verify(head(unknown, auth.signature(group, "POST", "/l/thing", unknown, nonce, "tv-self", 40)))))
        }
        assertNeverLocked("10.0.0.2")
    }

    @Test fun anExpiredChallengeIsRefusedWithoutCharge() {
        val expired = (1..10).map { signed() }
        now += 30_001
        for ((c, s) in expired) assertEquals(401, refusedWith(auth.verify(head(c, s))))
        assertNeverLocked("10.0.0.2")
    }

    @Test fun aSpentChallengeIsRefusedWithoutCharge() {
        val (c, s) = signed()
        assertTrue(auth.verify(head(c, s)) is LinkVerdict.Accepted)
        repeat(10) { assertEquals(401, refusedWith(auth.verify(head(c, s)))) }
        assertNeverLocked("10.0.0.2")
    }

    @Test fun aForeignChallengeIsRefusedWithoutCharge() {
        val (c, s) = signed(remote = "10.0.0.2")
        repeat(10) { assertEquals(401, refusedWith(auth.verify(head(c, s, remote = "10.0.0.3")))) }
        assertNeverLocked("10.0.0.3")
        assertTrue(auth.verify(head(c, s, remote = "10.0.0.2")) is LinkVerdict.Accepted)
    }

    @Test fun aMalformedChallengeHeaderIsCharged() {
        for ((i, bad) in listOf("abc", "A".repeat(32), "g".repeat(32), "a".repeat(33)).withIndex()) {
            val remote = "10.2.0.$i"
            repeat(5) { assertEquals(bad, 401, refusedWith(auth.verify(head(bad, badSignature(), remote = remote)))) }
            assertEquals(bad, 429, refusedWith(auth.verify(head(bad, badSignature(), remote = remote))))
        }
    }

    @Test fun aMissingChallengeNonceSignatureOrGroupIsCharged() {
        val cases: List<(String) -> LinkHead> = listOf(
            { r -> head(null, badSignature(), remote = r) },
            { r -> head("a".repeat(32), null, remote = r) },
            { r -> head("a".repeat(32), badSignature(), remote = r, nonce = null) },
            { r -> head("a".repeat(32), badSignature(), remote = r, groupId = null) },
        )
        cases.forEachIndexed { i, make ->
            val remote = "10.3.0.$i"
            repeat(5) { assertEquals(401, refusedWith(auth.verify(make(remote)))) }
            assertEquals(429, refusedWith(auth.verify(make(remote))))
        }
    }

    @Test fun aValidChallengeWithAWrongSignatureIsCharged() {
        val c = auth.challenge("10.0.0.2")!!
        assertEquals(401, refusedWith(auth.verify(head(c, badSignature()))))
    }

    @Test fun fiveBadSignaturesLockTheRemote() {
        repeat(5) {
            val c = auth.challenge("10.0.0.2")!!
            assertEquals(401, refusedWith(auth.verify(head(c, badSignature()))))
        }
        assertEquals(429, refusedWith(auth.verify(head("f".repeat(32), badSignature()))))
        assertNull(auth.challenge("10.0.0.2"))
        now += 60_001
        assertNeverLocked("10.0.0.2")
    }

    @Test fun aWrongGroupIsRefusedWith403AndCharged() {
        repeat(5) {
            val (c, s) = signed()
            assertEquals(403, refusedWith(auth.verify(head(c, s, groupId = "group-9"))))
        }
        assertNull(auth.challenge("10.0.0.2"))
    }

    @Test fun aLockedRemoteGets429BeforeAnythingElse() {
        val (mine, mineSig) = signed(remote = "10.0.0.2")
        repeat(5) {
            val c = auth.challenge("10.0.0.3")!!
            auth.verify(head(c, badSignature(), remote = "10.0.0.3"))
        }
        // A foreign challenge, an unknown one and a malformed one all answer 429 from a locked remote.
        assertEquals(429, refusedWith(auth.verify(head(mine, mineSig, remote = "10.0.0.3"))))
        assertEquals(429, refusedWith(auth.verify(head("f".repeat(32), mineSig, remote = "10.0.0.3"))))
        assertEquals(429, refusedWith(auth.verify(head("bad", mineSig, remote = "10.0.0.3"))))
        assertTrue(auth.verify(head(mine, mineSig, remote = "10.0.0.2")) is LinkVerdict.Accepted)
    }

    @Test fun theSignatureIsNeverComparedForAnUnknownChallenge() {
        val verdicts = mutableSetOf<Int>()
        repeat(10) {
            val unknown = "%032x".format(it + 100)
            val right = auth.signature(group, "POST", "/l/thing", unknown, nonce, "tv-self", 40)
            verdicts += refusedWith(auth.verify(head(unknown, right)))
            verdicts += refusedWith(auth.verify(head(unknown, badSignature())))
        }
        assertEquals(setOf(401), verdicts)
        assertNeverLocked("10.0.0.2")
    }

    @Test fun anEvictedChallengeIsNeverChargedFiveTimesOver() {
        // A TV that asks for more than its share loses its oldest challenge each time.
        repeat(5) {
            val tv = (1..LinkAuth.MAX_PER_REMOTE + 1).map { signed(remote = "10.0.0.2") }
            val (evicted, evictedSig) = tv.first()
            assertEquals(401, refusedWith(auth.verify(head(evicted, evictedSig))))
            now += LinkAuth.ISSUE_WINDOW_MS + 1
        }
        assertNeverLocked("10.0.0.2")
    }

    @Test fun globalEvictionTakesFromTheBiggestHolder() {
        val attackers = (1..8).map { a -> a to (1..LinkAuth.MAX_PER_REMOTE).map { signed(remote = "10.4.0.$a") } }
        val (tvC, tvS) = signed(remote = "10.0.0.2")
        assertTrue(auth.verify(head(tvC, tvS)) is LinkVerdict.Accepted)
        val lost = mutableListOf<Pair<Int, Int>>()
        for ((a, list) in attackers) list.forEachIndexed { i, (c, s) ->
            if (auth.verify(head(c, s, remote = "10.4.0.$a")) !is LinkVerdict.Accepted) lost += a to i
        }
        // The holder whose newest challenge is the newest loses its oldest.
        assertEquals(listOf(8 to 0), lost)
    }

    @Test fun aLegitimateTvAskingLastIsNotEvictedByATie() {
        val others = (1..LinkAuth.MAX_OUTSTANDING).map { signed(remote = "10.5.0.$it") }
        val (tvC, tvS) = signed(remote = "10.0.0.2")
        assertTrue(auth.verify(head(tvC, tvS)) is LinkVerdict.Accepted)
        val lost = others.withIndex().filter { (i, p) -> auth.verify(head(p.first, p.second, remote = "10.5.0.${i + 1}")) !is LinkVerdict.Accepted }
        assertEquals(listOf(LinkAuth.MAX_OUTSTANDING - 1), lost.map { it.index })
    }

    @Test fun aLegitimateTvAskingBeforeAttackersSurvivesATie() {
        val (tvC, tvS) = signed(remote = "10.0.0.2")
        repeat(70) { signed(remote = "10.6.0.${it + 1}") }
        assertTrue(auth.verify(head(tvC, tvS)) is LinkVerdict.Accepted)
    }

    @Test fun nineAttackerAddressesCannotEvictALegitimateSingleChallenge() {
        val (tvC, tvS) = signed(remote = "10.0.0.2")
        for (a in 1..9) repeat(LinkAuth.MAX_PER_REMOTE) { signed(remote = "10.7.0.$a") }
        assertTrue(auth.verify(head(tvC, tvS)) is LinkVerdict.Accepted)
    }

    @Test fun outstandingChallengesAreCapped() {
        val asked = (1..70).map { i -> i to signed(remote = "10.1.0.$i") }
        val last = asked.last()
        assertTrue(auth.verify(head(last.second.first, last.second.second, remote = "10.1.0.${last.first}")) is LinkVerdict.Accepted)
        val refused = asked.dropLast(1).filter { (i, p) ->
            val v = auth.verify(head(p.first, p.second, remote = "10.1.0.$i"))
            v is LinkVerdict.Refused && v.code == 401
        }.map { it.first }
        assertEquals((64..69).toList(), refused)
        // None of them was charged: every remote can still use a fresh challenge.
        assertNeverLocked("10.1.0.1")
    }

    @Test fun noLogLineOrToStringCarriesAChallengeKeyOrSignature() {
        ShadowLog.clear()
        val (c, s) = signed()
        val keyHex = group.key.joinToString("") { "%02x".format(it) }
        val heads = listOf(head(c, s), head("f".repeat(32), s), head(c, badSignature()), head("bad", null))
        val shown = StringBuilder()
        for (h in heads) {
            shown.append(h.toString()).append(auth.verify(h).toString())
        }
        shown.append(auth.verify(head(c, s)).toString())
        ShadowLog.getLogs().forEach { shown.append(it.msg) }
        for (secret in listOf(c, s, keyHex, "f".repeat(32))) assertFalse(secret in shown)
        assertTrue(ShadowLog.getLogs().isEmpty())
    }
}
