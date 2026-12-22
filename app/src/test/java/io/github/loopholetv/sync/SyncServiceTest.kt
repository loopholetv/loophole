package io.github.loopholetv.sync

import io.github.loopholetv.cast.CastPeer
import io.github.loopholetv.data.db.ChannelPrefsEntity
import io.github.loopholetv.data.db.ProfileEntity
import io.github.loopholetv.data.db.highestStamp
import io.github.loopholetv.data.profile.CreateResult
import io.github.loopholetv.data.profile.ProfileId
import io.github.loopholetv.data.repo.ChannelOverlay
import io.github.loopholetv.link.LinkGroup
import io.github.loopholetv.link.LinkedTv
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SyncServiceTest {
    private val tvs = mutableListOf<SyncTestTv>()
    private val services = mutableListOf<SyncService>()

    private fun tv(id: String, on: Boolean = true) = SyncTestTv(id, initiallyOn = on).also { tvs += it }

    private fun started(s: SyncService) = s.also { it.start(); services += it }

    @After fun tearDown() {
        services.forEach { it.stop() }
        tvs.forEach { it.close() }
    }

    @Test fun switchOffStopsSendingAndApplying() = runBlocking {
        val a = tv("tv-a", on = false); val b = tv("tv-b", on = false)
        val pa = a.playlist(); val pb = b.playlist()
        a.channels(pa, "c1"); b.channels(pb, "c1")
        a.favourite(pa, "c1")
        val counting = RecordingCaller(a.caller)

        // Off here: nothing is sent, and the peer is not even asked.
        assertEquals(SyncOutcome.SYNC_OFF_HERE, a.service(via = counting).reconcile(b.peer()))
        assertEquals(0, counting.calls.size)

        // Off there: an exchange is answered with 403 and the sealed text sync_off, and nothing is applied.
        val body = SyncWire.encode(1, 0, listOf(markFor(a.tag(pa), "c1")))
        val reply = a.caller.call(b.peer(), "/l/sync/exchange", body)!!
        assertEquals(403, reply.code)
        assertEquals("sync_off", String(reply.body))
        assertEquals(403, a.caller.call(b.peer(), "/l/sync/push", body)!!.code)
        assertEquals(0, b.db.syncMarkDao().count())
        assertTrue(b.favouriteKeys().isEmpty())

        // Local marks are still written while Off.
        assertEquals(1, a.db.syncMarkDao().count())
    }

    @Test fun peerWithSyncOffIsToldApartAndSendsNothingAfterwards() = runBlocking {
        val a = tv("tv-a"); val b = tv("tv-b", on = false)
        a.db.syncMarkDao().put(markFor("t", "k"))
        assertEquals(SyncOutcome.PEER_SYNC_OFF, a.service().reconcile(b.peer()))
        assertEquals(0, b.db.syncMarkDao().count())
    }

    @Test fun switchingOnCatchesUp() = runBlocking {
        val a = tv("tv-a", on = false); val b = tv("tv-b")
        val pa = a.playlist(); val pb = b.playlist()
        a.channels(pa, "c1", "c2"); b.channels(pb, "c1", "c2")
        a.favourite(pa, "c1"); a.favourite(pa, "c2")
        val peers = MutableStateFlow(listOf(b.peer()))
        started(a.service(peers))
        delay(300)
        assertTrue(b.favouriteKeys().isEmpty())

        a.on.value = true

        awaitTrue(what = "catch up after switching on") { b.favouriteKeys() == setOf("c1", "c2") }
    }

    @Test fun onlyPeersOfTheSameGroupAreContacted() = runBlocking {
        val a = tv("tv-a"); val b = tv("tv-b")
        a.db.syncMarkDao().put(markFor("t", "k"))
        val counting = RecordingCaller(a.caller)
        val peers = MutableStateFlow(listOf(b.peer(grp = "deadbeef"), b.peer(grp = null)))
        val svc = started(a.service(peers, via = counting))

        // Announces, a local change and a switch Off and On all reach the peers; none of them is spoken to.
        a.signal.fire()
        a.on.value = false
        a.on.value = true
        peers.value = listOf(b.peer(grp = "deadbeef", lastSeen = 2), b.peer(grp = null, lastSeen = 2))
        delay(400)
        assertEquals(SyncOutcome.NOT_ELIGIBLE, svc.reconcile(b.peer(grp = "deadbeef")))
        assertEquals(SyncOutcome.NOT_ELIGIBLE, svc.reconcile(b.peer(grp = null)))

        assertEquals(0, counting.calls.size)
        assertEquals(0, b.db.syncMarkDao().count())
    }

    @Test fun zeroVersionPeerGetsNothing() = runBlocking {
        val a = tv("tv-a"); val b = tv("tv-b")
        a.db.syncMarkDao().put(markFor("t", "k"))
        val counting = RecordingCaller(a.caller)
        val peers = MutableStateFlow(listOf(b.peer(sync = 0)))
        val svc = started(a.service(peers = peers, via = counting))

        a.signal.fire()
        a.on.value = false
        a.on.value = true
        peers.value = listOf(b.peer(sync = 0, lastSeen = 2))
        delay(400)
        assertEquals(SyncOutcome.NOT_ELIGIBLE, svc.reconcile(b.peer(sync = 0)))

        assertEquals(0, counting.calls.size)
        assertEquals(0, b.db.syncMarkDao().count())
    }

    @Test fun marksWithheldByALockAreSentOnceTheLockIsGone() = runBlocking {
        val a = tv("tv-a"); val b = tv("tv-b")
        val pa = a.playlist(); val pb = b.playlist()
        a.channels(pa, "c1", "c2"); b.channels(pb, "c1", "c2")
        a.db.channelPrefsDao().upsert(ChannelPrefsEntity(pa, "c1", locked = true))
        ChannelOverlay(a.db).applyChannel(pa, "c1")
        a.favourite(pa, "c1")
        val counting = RecordingCaller(a.caller)
        started(a.service(MutableStateFlow(listOf(b.peer())), via = counting))
        awaitTrue(what = "first exchange") { counting.count("/l/sync/exchange") >= 1 }
        delay(300)
        assertTrue(b.favouriteKeys().isEmpty())

        a.db.channelPrefsDao().upsert(ChannelPrefsEntity(pa, "c1", locked = false))
        ChannelOverlay(a.db).applyChannel(pa, "c1")

        awaitTrue(what = "the mark reaches the peer without a restart") { b.favouriteKeys() == setOf("c1") }
    }

    @Test fun peerComingBackIsSentEverythingAgain() = runBlocking {
        val a = tv("tv-a"); val b = tv("tv-b")
        a.db.syncMarkDao().put(markFor("t", "k"))
        val peers = MutableStateFlow(listOf(b.peer(lastSeen = 1)))
        started(a.service(peers))
        awaitTrue(what = "first sync") { b.db.syncMarkDao().count() == 1 }
        delay(300)

        // The TV goes away and comes back having lost its marks.
        peers.value = emptyList()
        delay(100)
        b.db.openHelper.writableDatabase.execSQL("DELETE FROM sync_marks")
        assertEquals(0, b.db.syncMarkDao().count())
        peers.value = listOf(b.peer(lastSeen = 2))

        awaitTrue(what = "marks sent again") { b.db.syncMarkDao().count() == 1 }
    }

    @Test fun marksTakenFromAPeerAreNotSentBackToIt() = runBlocking {
        val a = tv("tv-a"); val b = tv("tv-b")
        val pa = a.playlist(); val pb = b.playlist()
        a.channels(pa, "c1", "c2"); b.channels(pb, "c1", "c2")
        a.favourite(pa, "c1"); b.favourite(pb, "c2")
        val counting = RecordingCaller(a.caller)
        val svc = a.service(via = counting)

        assertEquals(SyncOutcome.DONE, svc.reconcile(b.peer()))
        assertEquals(setOf("c1", "c2"), a.favouriteKeys())
        counting.calls.clear()
        assertEquals(SyncOutcome.DONE, svc.reconcile(b.peer()))

        // The second exchange carries no marks: B's own mark, now in A's table, is not offered back.
        val sent = counting.calls.sumOf { (SyncWire.decode(it.second) as SyncWire.Decoded.Ok).message.marks.size }
        assertEquals(0, sent)
    }

    @Test fun replyInANewerVersionHoldsThePeer() = runBlocking {
        val a = tv("tv-a"); val b = tv("tv-b")
        a.db.syncMarkDao().put(markFor("t", "k"))
        val newer = SyncCaller { _, _, _ -> SyncReply(200, SyncWire.encode(3, 0, emptyList())) }
        assertEquals(SyncOutcome.PEER_NEEDS_UPDATE, a.service(via = newer).reconcile(b.peer()))
    }

    @Test fun messagesCarryTheVersionBothTVsSpeak() = runBlocking {
        val a = tv("tv-a"); val b = tv("tv-b")
        a.db.syncMarkDao().put(markFor("t", "k"))
        val counting = RecordingCaller(a.caller)
        a.service(via = counting).reconcile(b.peer())
        assertTrue(counting.calls.isNotEmpty())
        assertTrue(counting.calls.all { (SyncWire.decode(it.second) as SyncWire.Decoded.Ok).message.version == 1 })
    }

    @Test fun failureIsLoggedByClassOnly() = runBlocking {
        val a = tv("tv-a"); val b = tv("tv-b")
        a.db.syncMarkDao().put(markFor("t", "k-secret"))
        val boom = SyncCaller { _, _, _ -> throw IllegalStateException("k-secret") }
        assertEquals(SyncOutcome.FAILED, a.service(via = boom).reconcile(b.peer()))
        val lines = org.robolectric.shadows.ShadowLog.getLogs().map { it.msg }
        assertTrue(lines.any { it.contains("IllegalStateException") })
        assertTrue(lines.none { it.contains("k-secret") })
    }

    @Test fun cancellationIsNotSwallowed() = runBlocking {
        val a = tv("tv-a"); val b = tv("tv-b")
        a.db.syncMarkDao().put(markFor("t", "k"))
        val cancelling = SyncCaller { _, _, _ -> throw kotlinx.coroutines.CancellationException("stop") }
        val outcome = runCatching { a.service(via = cancelling).reconcile(b.peer()) }
        assertTrue(outcome.exceptionOrNull() is kotlinx.coroutines.CancellationException)
    }

    @Test fun pushOnLocalChange() = runBlocking {
        val a = tv("tv-a"); val b = tv("tv-b")
        val pa = a.playlist(); val pb = b.playlist()
        a.channels(pa, "c1", "c2"); b.channels(pb, "c1", "c2")
        val counting = RecordingCaller(a.caller)
        started(a.service(MutableStateFlow(listOf(b.peer())), via = counting))
        awaitTrue(what = "first reconcile") { counting.count("/l/sync/exchange") >= 1 }

        a.favourite(pa, "c2")

        awaitTrue(what = "push arrives") { b.favouriteKeys() == setOf("c2") }
        assertTrue(counting.count("/l/sync/push") >= 1)
        // Applying on B stamped nothing and pushed nothing back.
        assertEquals(1, b.db.syncMarkDao().count())
    }

    @Test fun applyShowsNothing() {
        val owners = (SyncService::class.java.constructors + SyncExchange::class.java.constructors)
            .flatMap { it.parameterTypes.toList() }.map { it.name }
        assertTrue(owners.toString(), owners.none { it.contains(".ui.") || it.contains("Toast") || it.contains("Banner") })
    }

    @Test fun peerGoneIsRetriedOnNextAnnounce() = runBlocking {
        val a = tv("tv-a"); val b = tv("tv-b")
        a.db.syncMarkDao().put(markFor("t", "k"))
        val up = java.util.concurrent.atomic.AtomicBoolean(false)
        val counting = RecordingCaller(SyncCaller { p, path, body -> if (up.get()) a.caller.call(p, path, body) else null })
        val peers = MutableStateFlow(listOf(b.peer(lastSeen = 1)))
        started(a.service(peers, via = counting))
        awaitTrue(what = "first try") { counting.calls.size == 1 }

        // Announces inside the backoff do not trigger a retry; the peer then comes back.
        peers.value = listOf(b.peer(lastSeen = 2))
        delay(10)
        assertEquals(1, counting.calls.size)
        up.set(true)
        delay(500)
        peers.value = listOf(b.peer(lastSeen = 3))

        awaitTrue(what = "retry after the next announce") { b.db.syncMarkDao().count() == 1 }
    }

    @Test fun unlinkedPeerAnswers410AndIsMarkedOff() = runBlocking {
        val a = tv("tv-a"); val b = tv("tv-b")
        a.db.syncMarkDao().put(markFor("t", "k"))
        val gone = java.util.concurrent.atomic.AtomicBoolean(true)
        val counting = RecordingCaller(SyncCaller { p, path, body -> if (gone.get()) SyncReply(410, ByteArray(0)) else a.caller.call(p, path, body) })
        val peers = MutableStateFlow(listOf(b.peer(lastSeen = 1)))
        val svc = started(a.service(peers, via = counting))
        awaitTrue(what = "marked off") { b.id in svc.offPeers.value }
        assertEquals(1, counting.calls.size)

        // An announce past the wait that still names our group clears the hint, and the peer is tried again.
        gone.set(false)
        delay(500)
        peers.value = listOf(b.peer(lastSeen = 2))

        awaitTrue(what = "hint cleared and peer synced") { b.id !in svc.offPeers.value && b.db.syncMarkDao().count() == 1 }
    }

    @Test fun newerPeerIsLeftAlone() = runBlocking {
        val a = tv("tv-a"); val b = tv("tv-b")
        a.db.syncMarkDao().put(markFor("t", "k"))
        val counting = RecordingCaller(SyncCaller { _, _, _ -> SyncReply(409, "update_needed".toByteArray()) })
        val peers = MutableStateFlow(listOf(b.peer(lastSeen = 1)))
        started(a.service(peers, via = counting))
        awaitTrue { counting.calls.size == 1 }
        peers.value = listOf(b.peer(lastSeen = 2))
        delay(200)
        assertEquals(1, counting.calls.size)
        assertFalse(b.favouriteKeys().isNotEmpty())
    }

    @Test fun purgeRunsAtStart() = runBlocking {
        val a = tv("tv-a")
        val old = a.wallMs - 100L * 24 * 3600 * 1000
        a.db.syncMarkDao().put(markFor("t", "old", present = false, stampMs = old, node = "tv-a"))
        a.db.syncMarkDao().put(markFor("t", "new", present = true, stampMs = a.wallMs - 1_000, node = "tv-a"))
        started(a.service())
        awaitTrue(what = "purge") { a.db.syncMarkDao().get(MarkKey(SyncKind.FAVOURITE, "main", "t", "old")) == null }
        assertTrue(a.db.syncMarkDao().get(MarkKey(SyncKind.FAVOURITE, "main", "t", "new")) != null)
    }

    private fun houseOf(vararg members: Pair<String, String>) =
        LinkGroup(testGroup.id, testGroup.key, members.map { LinkedTv(it.first, it.second, 0) })

    private suspend fun SyncService.statusOf(id: String, timeoutMs: Long = 10_000, what: (LinkedTvStatus) -> Boolean): LinkedTvStatus =
        withTimeout(timeoutMs) { status().first { list -> list.firstOrNull { it.id == id }?.let(what) == true }.first { it.id == id } }

    @Test fun statusListsTheGroupWithStateAndLastSync() = runBlocking {
        val a = tv("tv-a"); val b = tv("tv-b")
        a.db.syncMarkDao().put(markFor("t", "k"))
        val house = MutableStateFlow<LinkGroup?>(houseOf("tv-b" to "Bedroom", "tv-c" to "Den"))
        val svc = started(a.service(MutableStateFlow(listOf(b.peer())), held = house))

        val inStep = svc.statusOf("tv-b") { it.state == LinkedTvState.IN_STEP && it.lastSyncedMs != null }
        assertEquals(a.wallMs, inStep.lastSyncedMs)
        // The announced name is the current one; a TV not heard from is Offline and has never synced.
        assertEquals("TV tv-b", inStep.name)
        val den = svc.status().first().first { it.id == "tv-c" }
        assertEquals(LinkedTvStatus("tv-c", "Den", LinkedTvState.OFFLINE, null), den)
        assertEquals(listOf("tv-b", "tv-c"), svc.status().first().map { it.id })
    }

    @Test fun statusIsCheckingUntilTheFirstExchangeEnds() = runBlocking {
        val a = tv("tv-a"); val b = tv("tv-b")
        a.db.syncMarkDao().put(markFor("t", "k"))
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val via = SyncCaller { p, path, body -> gate.await(); a.caller.call(p, path, body) }
        val house = MutableStateFlow<LinkGroup?>(houseOf("tv-b" to "Bedroom"))
        val svc = started(a.service(MutableStateFlow(listOf(b.peer())), held = house, via = via))

        svc.statusOf("tv-b") { it.state == LinkedTvState.CHECKING }
        gate.complete(Unit)
        svc.statusOf("tv-b") { it.state == LinkedTvState.IN_STEP }
        Unit
    }

    @Test fun statusShowsAPeerWithSyncOffAsOff() = runBlocking {
        val a = tv("tv-a"); val b = tv("tv-b", on = false)
        a.db.syncMarkDao().put(markFor("t", "k"))
        val house = MutableStateFlow<LinkGroup?>(houseOf("tv-b" to "Bedroom"))
        val svc = started(a.service(MutableStateFlow(listOf(b.peer())), held = house))
        svc.statusOf("tv-b") { it.state == LinkedTvState.OFF }
        Unit
    }

    @Test fun statusShowsOffForAnUnsealedGoneAnswerOnlyFromMemory() = runBlocking {
        val a = tv("tv-a"); val b = tv("tv-b")
        a.db.syncMarkDao().put(markFor("t", "k"))
        val gone = java.util.concurrent.atomic.AtomicBoolean(true)
        val via = SyncCaller { p, path, body -> if (gone.get()) SyncReply(410, ByteArray(0)) else a.caller.call(p, path, body) }
        val peers = MutableStateFlow(listOf(b.peer(lastSeen = 1)))
        val house = MutableStateFlow<LinkGroup?>(houseOf("tv-b" to "Bedroom"))
        val svc = started(a.service(peers, held = house, via = via))
        svc.statusOf("tv-b") { it.state == LinkedTvState.OFF }

        // The next try that finds the TV well clears the hint.
        gone.set(false)
        delay(500)
        peers.value = listOf(b.peer(lastSeen = 2))
        svc.statusOf("tv-b") { it.state == LinkedTvState.IN_STEP }
        Unit
    }

    @Test fun aPeerThatStopsAnsweringIsOfflineNotStillOff() = runBlocking {
        val a = tv("tv-a"); val b = tv("tv-b")
        a.db.syncMarkDao().put(markFor("t", "k"))
        val gone = java.util.concurrent.atomic.AtomicBoolean(true)
        val silent = java.util.concurrent.atomic.AtomicBoolean(false)
        val via = SyncCaller { p, path, body ->
            when {
                silent.get() -> null
                gone.get() -> SyncReply(410, ByteArray(0))
                else -> a.caller.call(p, path, body)
            }
        }
        val peers = MutableStateFlow(listOf(b.peer(lastSeen = 1)))
        val house = MutableStateFlow<LinkGroup?>(houseOf("tv-b" to "Bedroom"))
        val svc = started(a.service(peers, held = house, via = via))
        svc.statusOf("tv-b") { it.state == LinkedTvState.OFF }

        silent.set(true)
        delay(500)
        peers.value = listOf(b.peer(lastSeen = 2))
        svc.statusOf("tv-b") { it.state == LinkedTvState.OFFLINE }
        Unit
    }

    @Test fun statusShowsAPeerThatNeedsAnUpdate() = runBlocking {
        val a = tv("tv-a"); val b = tv("tv-b")
        a.db.syncMarkDao().put(markFor("t", "k"))
        val via = SyncCaller { _, _, _ -> SyncReply(409, "update_needed".toByteArray()) }
        val house = MutableStateFlow<LinkGroup?>(houseOf("tv-b" to "Bedroom"))
        val svc = started(a.service(MutableStateFlow(listOf(b.peer())), held = house, via = via))
        svc.statusOf("tv-b") { it.state == LinkedTvState.NEEDS_UPDATE }
        Unit
    }

    @Test fun statusIsOffEverywhereWhileSyncIsOffHere() = runBlocking {
        val a = tv("tv-a", on = false); val b = tv("tv-b")
        val house = MutableStateFlow<LinkGroup?>(houseOf("tv-b" to "Bedroom", "tv-c" to "Den"))
        val svc = started(a.service(MutableStateFlow(listOf(b.peer())), held = house))
        assertEquals(listOf(LinkedTvState.OFF, LinkedTvState.OFF), svc.status().first().map { it.state })

        a.on.value = true
        svc.statusOf("tv-c") { it.state == LinkedTvState.OFFLINE }
        Unit
    }

    @Test fun statusIsEmptyWithoutAGroup() = runBlocking {
        val a = tv("tv-a")
        val svc = started(a.service(held = MutableStateFlow<LinkGroup?>(null)))
        assertEquals(emptyList<LinkedTvStatus>(), svc.status().first())
    }

    @Test fun aLockChangedWhileTheClosingPushRunsIsFlushedAgain() = runBlocking {
        val a = tv("tv-a"); val b = tv("tv-b")
        val pa = a.playlist(); val pb = b.playlist()
        a.channels(pa, "c1", "c2"); b.channels(pb, "c1", "c2")
        a.db.channelPrefsDao().upsert(ChannelPrefsEntity(pa, "c1", locked = true))
        ChannelOverlay(a.db).applyChannel(pa, "c1")
        a.favourite(pa, "c1")
        val firstExchange = java.util.concurrent.atomic.AtomicBoolean(true)
        val firstPush = java.util.concurrent.atomic.AtomicBoolean(true)
        val via = SyncCaller { p, path, body ->
            val reply = a.caller.call(p, path, body)
            if (path == SyncExchange.EXCHANGE_PATH && firstExchange.getAndSet(false)) {
                // A change made while the exchange runs is sent by the push that closes it.
                a.favourite(pa, "c2")
            }
            if (path == SyncExchange.PUSH_PATH && firstPush.getAndSet(false)) {
                // The lock goes while that push is under way; the service hears of it before the push ends.
                a.db.channelPrefsDao().upsert(ChannelPrefsEntity(pa, "c1", locked = false))
                ChannelOverlay(a.db).applyChannel(pa, "c1")
                delay(400)
            }
            reply
        }
        started(a.service(MutableStateFlow(listOf(b.peer())), via = via))

        awaitTrue(what = "the withheld mark reaches the peer without another stamp or announce") { b.favouriteKeys() == setOf("c1", "c2") }
    }

    private val ann = ProfileId.parse("0123456789abcdef")!!

    private suspend fun SyncTestTv.annHasFavourite(playlist: Long, key: String) =
        favourites.toggle(ann, db.channelDao().byKey(playlist, key)!!)

    private suspend fun SyncTestTv.addAnn(name: String = "Ann") = profiles.applyRemote(
        listOf(ProfileRecord(ann, name, 2, false, false, null, stampAt(wallMs - 60_000), "tv-seed")), wallMs,
    )

    private fun profileIds(tv: SyncTestTv) = runBlocking { tv.profiles.liveNow().map { it.id } }

    @Test fun aProfileOnlyChangePushesWithoutAMark() = runBlocking {
        val a = tv("tv-a"); val b = tv("tv-b")
        val counting = RecordingCaller(a.caller)
        started(a.service(MutableStateFlow(listOf(b.peer(sync = 2))), via = counting))
        awaitTrue(what = "first exchange") { counting.count(SyncExchange.EXCHANGE_PATH) >= 1 }
        delay(400)
        val before = counting.count(SyncExchange.PUSH_PATH)

        val created = a.profiles.create("Ann", 3, false) as CreateResult.Created

        awaitTrue(what = "the profile reaches the peer") { profileIds(b).contains(created.id) }
        assertEquals(0, a.db.syncMarkDao().count())
        assertTrue(counting.count(SyncExchange.PUSH_PATH) > before)
    }

    @Test fun aPeerChangingFrom1To2IsOfferedEverythingAgain() = runBlocking {
        val a = tv("tv-a"); val b = tv("tv-b")
        val pa = a.playlist(); val pb = b.playlist()
        a.channels(pa, "c1", "c2"); b.channels(pb, "c1", "c2")
        a.addAnn(); b.addAnn()
        a.favourite(pa, "c1")
        a.annHasFavourite(pa, "c2")
        val counting = RecordingCaller(a.caller)
        val peers = MutableStateFlow(listOf(b.peer(sync = 1, lastSeen = 1)))
        started(a.service(peers, via = counting))
        awaitTrue(what = "the first exchange, in version 1") { b.favouriteKeys() == setOf("c1") }
        delay(300)
        assertNull(b.db.syncMarkDao().get(MarkKey(SyncKind.FAVOURITE, ann.value, a.tag(pa), "c2")))

        peers.value = listOf(b.peer(sync = 2, lastSeen = 2))

        awaitTrue(what = "the withheld mark arrives") { b.db.syncMarkDao().get(MarkKey(SyncKind.FAVOURITE, ann.value, a.tag(pa), "c2")) != null }
    }

    @Test fun aV1PeerGetsOnlyMainMarksAndNoProfileRecords() = runBlocking {
        val a = tv("tv-a"); val b = tv("tv-b")
        val pa = a.playlist(); val pb = b.playlist()
        a.channels(pa, "c1", "c2"); b.channels(pb, "c1", "c2")
        a.addAnn()
        a.favourite(pa, "c1")
        a.annHasFavourite(pa, "c2")
        val counting = RecordingCaller(a.caller)

        assertEquals(SyncOutcome.DONE, a.service(via = counting).reconcile(b.peer(sync = 1)))

        val sent = counting.calls.map { (SyncWire.decode(it.second) as SyncWire.Decoded.Ok).message }
        assertTrue(sent.all { it.version == 1 && it.profiles.isEmpty() })
        assertEquals(setOf("main"), sent.flatMap { it.marks }.map { it.profileId }.toSet())
        assertEquals(listOf(ProfileId.MAIN), profileIds(b))
        assertEquals(1, b.db.syncMarkDao().count())
    }

    @Test fun profileRecordsApplyBeforeTheMarksOfTheSameMessage() = runBlocking {
        val a = tv("tv-a"); val b = tv("tv-b")
        val pa = a.playlist(); val pb = b.playlist()
        a.channels(pa, "c1"); b.channels(pb, "c1")
        a.addAnn()
        a.annHasFavourite(pa, "c1")
        assertNull(b.db.profileDao().get(ann.value))

        assertEquals(SyncOutcome.DONE, a.service().reconcile(b.peer(sync = 2)))

        assertTrue(profileIds(b).contains(ann))
        assertNotNull(b.db.syncMarkDao().get(MarkKey(SyncKind.FAVOURITE, ann.value, a.tag(pa), "c1")))
        assertEquals(setOf("c1"), b.db.setupDao().favourites().filter { it.profileId == ann.value }.map { it.channelKey }.toSet())
    }

    @Test fun aMarkForAProfileThatArrivesInTheSameMessageIsKept() = runBlocking {
        // The records and marks come back in one reply to the TV that asked.
        val a = tv("tv-a"); val b = tv("tv-b")
        val pa = a.playlist(); val pb = b.playlist()
        a.channels(pa, "c1"); b.channels(pb, "c1")
        b.addAnn()
        b.annHasFavourite(pb, "c1")

        assertEquals(SyncOutcome.DONE, a.service().reconcile(b.peer(sync = 2)))

        assertTrue(profileIds(a).contains(ann))
        assertEquals(setOf("c1"), a.db.setupDao().favourites().filter { it.profileId == ann.value }.map { it.channelKey }.toSet())
    }

    @Test fun aFailedProfileApplyAppliesNoMarks() = runBlocking {
        val a = tv("tv-a"); val b = tv("tv-b")
        val pa = a.playlist()
        a.channels(pa, "c1")
        a.db.openHelper.writableDatabase.execSQL("CREATE TRIGGER no_profile_update BEFORE UPDATE ON profiles BEGIN SELECT RAISE(ABORT, 'x'); END")
        val rename = ProfileRecord(ProfileId.MAIN, "Home", 0, false, false, null, stampAt(a.wallMs - 1_000), "tv-x")
        val canned = SyncCaller { _, _, _ ->
            SyncReply(200, SyncWire.encode(2, 5, listOf(markFor(a.tag(pa), "c1")), listOf(rename)))
        }

        assertEquals(SyncOutcome.FAILED, a.service(via = canned).reconcile(b.peer(sync = 2)))

        assertEquals(0, a.db.syncMarkDao().count())
        assertTrue(a.favouriteKeys().isEmpty())
    }

    @Test fun aRecordReachesAThirdTvThroughTheMiddleOne() = runBlocking {
        val a = tv("tv-a"); val b = tv("tv-b"); val c = tv("tv-c")
        a.addAnn()
        assertEquals(SyncOutcome.DONE, a.service().reconcile(b.peer(sync = 2)))
        assertEquals(SyncOutcome.DONE, b.service().reconcile(c.peer(sync = 2)))
        assertTrue(profileIds(c).contains(ann))
        assertEquals("Ann", c.db.profileDao().get(ann.value)!!.name)
    }

    @Test fun cursorsStillAdvanceOverWithheldMarks() = runBlocking {
        val a = tv("tv-a"); val b = tv("tv-b")
        val dao = a.db.syncMarkDao()
        for (i in 0 until 600) dao.put(markFor("t", "k$i").copy(profileId = ann.value))
        dao.put(markFor("t", "last"))
        val counting = RecordingCaller(a.caller)

        assertEquals(SyncOutcome.DONE, a.service(via = counting).reconcile(b.peer(sync = 1)))

        assertEquals(1, b.db.syncMarkDao().count())
        counting.calls.clear()
        assertEquals(SyncOutcome.DONE, a.service(via = counting).reconcile(b.peer(sync = 1)))
        // Taken in one go, not walked again from the start of the withheld marks.
        assertTrue(counting.calls.size <= 3)
    }

    @Test fun locksStillFilterAtSendTime() = runBlocking {
        val a = tv("tv-a"); val b = tv("tv-b")
        val pa = a.playlist(); val pb = b.playlist()
        a.channels(pa, "c1", "c2"); b.channels(pb, "c1", "c2")
        a.addAnn(); b.addAnn()
        a.db.channelPrefsDao().upsert(ChannelPrefsEntity(pa, "c1", locked = true))
        ChannelOverlay(a.db).applyChannel(pa, "c1")
        a.annHasFavourite(pa, "c1")
        a.annHasFavourite(pa, "c2")

        assertEquals(SyncOutcome.DONE, a.service().reconcile(b.peer(sync = 2)))

        assertEquals(setOf("c2"), b.db.setupDao().favourites().filter { it.profileId == ann.value }.map { it.channelKey }.toSet())
    }

    @Test fun firstLinkKeepsEveryItemPresentOnEitherTvPerProfile() = runBlocking {
        val a = tv("tv-a"); val b = tv("tv-b")
        val pa = a.playlist(); val pb = b.playlist()
        a.channels(pa, "c1", "c2", "c3", "c4"); b.channels(pb, "c1", "c2", "c3", "c4")
        val bob = ProfileId.parse("fedcba9876543210")!!
        a.addAnn()
        b.profiles.applyRemote(listOf(ProfileRecord(bob, "Bob", 4, false, false, null, stampAt(b.wallMs - 60_000), "tv-seed")), b.wallMs)
        a.favourite(pa, "c1")
        a.annHasFavourite(pa, "c2")
        b.favourites.toggle(ProfileId.MAIN, b.db.channelDao().byKey(pb, "c3")!!)
        b.favourites.toggle(bob, b.db.channelDao().byKey(pb, "c4")!!)
        a.writer.enterGroup()
        b.writer.enterGroup()

        assertEquals(SyncOutcome.DONE, a.service().reconcile(b.peer(sync = 2)))

        for (tv in listOf(a, b)) {
            assertEquals(setOf("main", ann.value, bob.value), profileIds(tv).map { it.value }.toSet())
            val held = tv.db.setupDao().favourites().map { it.profileId to it.channelKey }.toSet()
            assertEquals(setOf("main" to "c1", ann.value to "c2", "main" to "c3", bob.value to "c4"), held)
        }
    }

    @Test fun highestSeenCoversProfileStamps() = runBlocking {
        val a = tv("tv-a")
        // A profile record stamped far ahead of a slow clock: the next stamp is still above it.
        val ahead = stampAt(a.wallMs + 3_600_000L)
        a.db.profileDao().upsert(ProfileEntity("0123456789abcdef", "Ann", 1, false, false, ahead, "tv-x", 0L, null))
        val slow = SyncClock({ "tv-a" }, { a.wallMs - 86_400_000L }, { a.db.highestStamp() })
        assertTrue(slow.next().value > ahead)
        assertEquals(ahead, a.db.highestStamp())
    }
}
