package io.github.loopholetv.sync

import io.github.loopholetv.data.db.SyncMarkEntity
import io.github.loopholetv.data.profile.ProfileId
import java.io.ByteArrayInputStream
import java.util.Random
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SyncExchangeTest {
    private val tvs = mutableListOf<SyncTestTv>()
    private lateinit var a: SyncTestTv
    private lateinit var b: SyncTestTv

    private fun tv(id: String) = SyncTestTv(id).also { tvs += it }

    @Before fun setUp() {
        a = tv("tv-a")
        b = tv("tv-b")
    }

    @After fun tearDown() = tvs.forEach { it.close() }

    private fun bodyOf(v: Int, since: Long, marks: List<SyncMarkEntity>) = SyncWire.encode(v, since, marks)

    @Test fun unionAtFirstLink() = runBlocking {
        val pa = a.playlist(); val pb = b.playlist()
        a.channels(pa, "c1", "c2", "c3"); b.channels(pb, "c1", "c2", "c3")
        a.favourite(pa, "c1")
        b.favourite(pb, "c2")

        assertEquals(SyncOutcome.DONE, a.service().reconcile(b.peer()))

        assertEquals(setOf("c1", "c2"), a.favouriteKeys())
        assertEquals(setOf("c1", "c2"), b.favouriteKeys())
        assertEquals(a.table(), b.table())
    }

    /** The step a TV takes as it enters a group, then one exchange from [x] to [y]. */
    private suspend fun link(x: SyncTestTv, y: SyncTestTv, enterX: Boolean = true, enterY: Boolean = true) {
        if (enterX) x.writer.enterGroup()
        if (enterY) y.writer.enterGroup()
        assertEquals(SyncOutcome.DONE, x.service().reconcile(y.peer()))
    }

    @Test fun unionAtFirstLinkDespiteEarlierRemovals() = runBlocking {
        val pa = a.playlist(); val pb = b.playlist()
        a.channels(pa, "c1", "c2", "c3"); b.channels(pb, "c1", "c2", "c3")
        // A's setup was copied to B; weeks later X is un-favourited on B while the TVs are not linked.
        a.favourite(pa, "c1"); a.favourite(pa, "c2")
        b.favourite(pb, "c1"); b.favourite(pb, "c2")
        b.wallMs += 86_400_000L
        b.favourite(pb, "c2")
        assertEquals(setOf("c1"), b.favouriteKeys())

        link(a, b)

        assertEquals(setOf("c1", "c2"), a.favouriteKeys())
        assertEquals(setOf("c1", "c2"), b.favouriteKeys())
    }

    @Test fun myListIsAUnionAtFirstLinkToo() = runBlocking {
        val pa = a.playlist(); val pb = b.playlist()
        a.channels(pa, "c1"); b.channels(pb, "c1")
        a.db.syncMarkDao().put(markFor(a.tag(pa), "f1", true, 1_699_000_000_000L, "tv-a").copy(kind = SyncKind.MY_FILM))
        b.db.syncMarkDao().put(markFor(a.tag(pa), "f1", false, 1_699_100_000_000L, "tv-b").copy(kind = SyncKind.MY_FILM))
        link(a, b)
        assertTrue(a.db.syncMarkDao().get(MarkKey(SyncKind.MY_FILM, "main", a.tag(pa), "f1"))!!.present)
        assertTrue(b.db.syncMarkDao().get(MarkKey(SyncKind.MY_FILM, "main", a.tag(pa), "f1"))?.present != false)
    }

    @Test fun aRemovalMadeAfterLinkingStillPropagates() = runBlocking {
        val pa = a.playlist(); val pb = b.playlist()
        a.channels(pa, "c1", "c2"); b.channels(pb, "c1", "c2")
        a.favourite(pa, "c1"); a.favourite(pa, "c2")
        link(a, b)
        assertEquals(setOf("c1", "c2"), b.favouriteKeys())

        b.wallMs += 60_000
        b.favourite(pb, "c1")
        assertEquals(SyncOutcome.DONE, b.service().reconcile(a.peer()))

        assertEquals(setOf("c2"), a.favouriteKeys())
        assertEquals(setOf("c2"), b.favouriteKeys())
    }

    @Test fun aTvJoiningAnExistingGroupKeepsEveryoneItems() = runBlocking {
        val c = tv("tv-c")
        val pa = a.playlist(); val pb = b.playlist(); val pc = c.playlist()
        for ((t, p) in listOf(a to pa, b to pb, c to pc)) t.channels(p, "c1", "c2", "c3", "c4")
        // A and B are a group; c2 was removed in it.
        a.favourite(pa, "c1"); a.favourite(pa, "c2")
        link(a, b)
        b.wallMs += 60_000
        b.favourite(pb, "c2")
        assertEquals(SyncOutcome.DONE, b.service().reconcile(a.peer()))
        assertEquals(setOf("c1"), a.favouriteKeys())
        // C holds c2 and c3 and joins; only C prepares.
        c.wallMs = b.wallMs + 60_000
        c.favourite(pc, "c2"); c.favourite(pc, "c3")
        c.writer.enterGroup()
        assertEquals(SyncOutcome.DONE, a.service().reconcile(c.peer()))
        assertEquals(SyncOutcome.DONE, b.service().reconcile(a.peer()))

        val all = setOf("c1", "c2", "c3")
        assertEquals(all, a.favouriteKeys())
        assertEquals(all, b.favouriteKeys())
        assertEquals(all, c.favouriteKeys())
    }

    @Test fun unlinkThenRelinkAlsoUnions() = runBlocking {
        val pa = a.playlist(); val pb = b.playlist()
        a.channels(pa, "c1", "c2"); b.channels(pb, "c1", "c2")
        a.favourite(pa, "c1"); a.favourite(pa, "c2")
        link(a, b)
        assertEquals(setOf("c1", "c2"), b.favouriteKeys())
        // B leaves and removes c2 on its own; A keeps it.
        b.wallMs += 60_000
        b.favourite(pb, "c2")
        assertEquals(setOf("c1"), b.favouriteKeys())

        // B joins A's group again: only B enters.
        b.wallMs += 60_000
        link(b, a, enterX = true, enterY = false)

        assertEquals(setOf("c1", "c2"), a.favouriteKeys())
        assertEquals(setOf("c1", "c2"), b.favouriteKeys())
    }

    @Test fun markFromLockedChannelIsStillWithheldAfterEnteringAGroup() = runBlocking {
        val pa = a.playlist()
        a.channels(pa, "c1", "c2")
        a.favourite(pa, "c1"); a.favourite(pa, "c2")
        a.db.channelPrefsDao().upsert(io.github.loopholetv.data.db.ChannelPrefsEntity(pa, "c1", locked = true))
        io.github.loopholetv.data.repo.ChannelOverlay(a.db).applyChannel(pa, "c1")

        a.writer.enterGroup()

        val sent = a.exchange.outgoing(0).marks.map { it.itemKey }
        assertEquals(listOf("c2"), sent)
    }

    @Test fun offlineCatchUp() = runBlocking {
        val pa = a.playlist(); val pb = b.playlist()
        a.channels(pa, "c1", "c2"); b.channels(pb, "c1", "c2")
        a.favourite(pa, "c1"); a.favourite(pa, "c2")
        val toB = a.service()
        assertEquals(SyncOutcome.DONE, toB.reconcile(b.peer()))
        assertEquals(setOf("c1", "c2"), b.favouriteKeys())

        // B is away: the removal happens on A only, and the exchange to it fails.
        a.wallMs += 60_000
        a.favourite(pa, "c1")
        val down = a.service(via = SyncCaller { _, _, _ -> null })
        assertEquals(SyncOutcome.UNREACHABLE, down.reconcile(b.peer()))
        assertEquals(setOf("c1", "c2"), b.favouriteKeys())

        // B comes back and asks for what it missed.
        assertEquals(SyncOutcome.DONE, b.service().reconcile(a.peer()))
        assertEquals(setOf("c2"), b.favouriteKeys())
    }

    @Test fun addOnOneRemoveOnOtherLaterWins() = runBlocking {
        val pa = a.playlist(); val pb = b.playlist()
        val tag = a.tag(pa)
        b.tag(pb)
        // Key k1: removed later on B than it was added on A. Key k2: added later on A than it was removed on B.
        a.db.syncMarkDao().put(markFor(tag, "k1", true, 1_699_000_001_000L, "tv-a"))
        b.db.syncMarkDao().put(markFor(tag, "k1", false, 1_699_000_002_000L, "tv-b"))
        a.db.syncMarkDao().put(markFor(tag, "k2", true, 1_699_000_004_000L, "tv-a"))
        b.db.syncMarkDao().put(markFor(tag, "k2", false, 1_699_000_003_000L, "tv-b"))

        a.service().reconcile(b.peer())

        for (tv in listOf(a, b)) {
            val k1 = tv.db.syncMarkDao().get(MarkKey(SyncKind.FAVOURITE, "main", tag, "k1"))!!
            val k2 = tv.db.syncMarkDao().get(MarkKey(SyncKind.FAVOURITE, "main", tag, "k2"))!!
            assertFalse(k1.present)
            assertTrue(k2.present)
        }
    }

    @Test fun convergesInAnyMessageOrder() = runBlocking {
        val c = tv("tv-c")
        val all = listOf(a, b, c)
        val tag = "tag-shared"
        val random = Random(7)
        for ((i, tv) in all.withIndex()) {
            for (n in 0 until 600) {
                val key = "k${random.nextInt(900)}"
                val stampMs = 1_699_000_000_000L + random.nextInt(5_000) * 1_000L
                tv.db.syncMarkDao().putIfNewer(markFor(tag, key, random.nextBoolean(), stampMs, all[i].id), 1_700_000_000_000L)
            }
        }
        val services = all.associateWith { it.service() }
        val pairs = all.flatMap { from -> all.filter { it !== from }.map { from to it } }
        val order = pairs.shuffled(Random(11)) + pairs.shuffled(Random(12)) + pairs
        for ((from, to) in order) services.getValue(from).reconcile(to.peer())

        val first = a.table()
        assertTrue(first.size > 500)
        assertEquals(first, b.table())
        assertEquals(first, c.table())
    }

    @Test fun batchesOf500() = runBlocking {
        val tag = "tag-big"
        for (i in 0 until 1_200) a.db.syncMarkDao().put(markFor(tag, "k$i", stampMs = 1_699_000_000_000L + i))
        val counting = RecordingCaller(a.caller)

        assertEquals(SyncOutcome.DONE, a.service(via = counting).reconcile(b.peer()))

        assertEquals(3, counting.count("/l/sync/exchange"))
        assertEquals(1_200, b.db.syncMarkDao().count())
        assertTrue(counting.calls.all { SyncWire.decode(it.second).let { d -> d is SyncWire.Decoded.Ok && d.message.marks.size <= 500 } })
    }

    @Test fun newerVersionIsRefusedWithUpdateNeeded() = runBlocking {
        val tag = "tag-v"
        val reply = a.caller.call(b.peer(), "/l/sync/exchange", bodyOf(3, 0, listOf(markFor(tag, "k1"))))
        assertEquals(409, reply!!.code)
        assertEquals("update_needed", String(reply.body))
        assertEquals(0, b.db.syncMarkDao().count())

        // The sender, told so, leaves that peer alone.
        val refusing = SyncCaller { _, _, _ -> SyncReply(409, "update_needed".toByteArray()) }
        assertEquals(SyncOutcome.PEER_NEEDS_UPDATE, a.service(via = refusing).reconcile(b.peer()))
    }

    @Test fun unsignedExchangeIsRefused() {
        val response = OkHttpClient().newCall(
            Request.Builder().url("http://127.0.0.1:${b.port}/l/sync/exchange").post("{}".toRequestBody()).build(),
        ).execute()
        response.use { assertEquals(401, it.code) }
        assertEquals(0, runBlocking { b.db.syncMarkDao().count() })
    }

    @Test fun foreignGroupExchangeIsRefused() = runBlocking {
        val stranger = io.github.loopholetv.link.LinkGroup("other-group", ByteArray(32) { 9 }, emptyList())
        val outsider = SyncTestTv("tv-x", stranger).also { tvs += it }
        val reply = outsider.caller.call(b.peer(grp = null), "/l/sync/exchange", bodyOf(1, 0, listOf(markFor("t", "k"))))
        assertEquals(403, reply?.code)
        assertEquals(0, b.db.syncMarkDao().count())
    }

    @Test fun replayedExchangeIsRefused() = runBlocking {
        val body = bodyOf(1, 0, listOf(markFor("t", "k1")))
        val first = RawSignedPost(b.port, testGroup, "tv-b").send("/l/sync/exchange", body, reuseChallenge = null)
        assertEquals(200, first.code)
        val replay = RawSignedPost(b.port, testGroup, "tv-b").send("/l/sync/exchange", body, reuseChallenge = first.challenge)
        assertEquals(401, replay.code)
        assertEquals(1, b.db.syncMarkDao().count())
    }

    @Test fun hugeBodyIsRefused() = runBlocking {
        val big = ByteArray(2 * 1024 * 1024) { 'a'.code.toByte() }
        val reply = a.caller.call(b.peer(), "/l/sync/exchange", big)
        assertTrue(reply == null || reply.code == 413)
        assertEquals(0, b.db.syncMarkDao().count())
    }

    @Test fun badBodiesAreRefused() = runBlocking {
        assertEquals(400, a.caller.call(b.peer(), "/l/sync/exchange", "not json".toByteArray())!!.code)
        val tooMany = bodyOf(1, 0, (0 until 501).map { markFor("t", "k$it") })
        assertEquals(400, a.caller.call(b.peer(), "/l/sync/exchange", tooMany)!!.code)
        assertEquals(0, b.db.syncMarkDao().count())
    }

    @Test fun lostCursorOnlyResends() = runBlocking {
        val pa = a.playlist(); val pb = b.playlist()
        a.channels(pa, "c1", "c2"); b.channels(pb, "c1", "c2")
        a.favourite(pa, "c1"); b.favourite(pb, "c2")
        val counting = RecordingCaller(a.caller)
        assertEquals(SyncOutcome.DONE, a.service(via = counting).reconcile(b.peer()))
        val tableA = a.table(); val tableB = b.table()
        val seqA = a.db.syncMarkDao().maxSeq(); val seqB = b.db.syncMarkDao().maxSeq()

        // A new service has no cursors: the same as a restart.
        counting.calls.clear()
        assertEquals(SyncOutcome.DONE, a.service(via = counting).reconcile(b.peer()))

        // Everything was sent again; nothing changed on either side.
        val resent = counting.calls.sumOf { (SyncWire.decode(it.second) as SyncWire.Decoded.Ok).message.marks.size }
        assertEquals(a.db.syncMarkDao().count(), resent)
        assertEquals(tableA, a.table()); assertEquals(tableB, b.table())
        assertEquals(seqA, a.db.syncMarkDao().maxSeq()); assertEquals(seqB, b.db.syncMarkDao().maxSeq())
    }

    @Test fun tombstoneOlderThan90DaysIsNotResurrectedByTheSender() = runBlocking {
        val now = a.wallMs
        val old = now - 100L * 24 * 3600 * 1000
        a.db.syncMarkDao().put(markFor("t", "gone", present = false, stampMs = old, node = "tv-a"))
        a.db.syncMarkDao().put(markFor("t", "fresh", present = false, stampMs = now - 1_000, node = "tv-a"))

        // Purged or not yet purged, the old removal is never sent.
        assertEquals(SyncOutcome.DONE, a.service().reconcile(b.peer()))
        assertNull(b.db.syncMarkDao().get(MarkKey(SyncKind.FAVOURITE, "main", "t", "gone")))
        assertTrue(b.db.syncMarkDao().get(MarkKey(SyncKind.FAVOURITE, "main", "t", "fresh")) != null)

        a.service().purge()
        assertNull(a.db.syncMarkDao().get(MarkKey(SyncKind.FAVOURITE, "main", "t", "gone")))
        assertTrue(a.db.syncMarkDao().get(MarkKey(SyncKind.FAVOURITE, "main", "t", "fresh")) != null)
    }

    @Test fun pagesFitTheReceiversByteLimit() = runBlocking {
        val q = "\"".repeat(250)
        for (i in 0 until 500) {
            a.db.syncMarkDao().put(markFor("t", "k$i${"\"".repeat(400)}", stampMs = 1_699_000_000_000L + i).copy(name = q, group = q, guideId = q))
        }
        var cursor = 0L
        var seen = 0
        var pages = 0
        while (true) {
            val page = a.exchange.outgoing(cursor)
            val bytes = SyncWire.encode(1, cursor, page.marks, more = page.full)
            assertTrue("page of ${bytes.size} bytes", bytes.size <= SyncWire.MAX_BYTES)
            assertTrue(page.marks.size < 500 || pages > 0)
            assertTrue(SyncWire.decode(bytes) is SyncWire.Decoded.Ok)
            seen += page.marks.size
            pages++
            if (!page.full) break
            assertTrue(page.cursor > cursor)
            cursor = page.cursor
        }
        assertTrue(pages > 1)
        assertEquals(500, seen)
    }

    @Test fun markTheReceiverWouldDropDoesNotHoldPagingBack() = runBlocking {
        val dao = a.db.syncMarkDao()
        dao.put(markFor("t", "x".repeat(600)))
        dao.put(markFor("t", "good", name = "n".repeat(300)))
        dao.put(markFor("t", "last"))
        val page = a.exchange.outgoing(0)
        assertEquals(listOf("good", "last"), page.marks.map { it.itemKey })
        // The hint over the limit is left out; the mark itself still goes.
        assertNull(page.marks[0].name)
        assertEquals(dao.maxSeq(), page.cursor)
        assertFalse(page.full)
    }

    @Test fun wireRoundTripKeepsEveryField() {
        val m = SyncMarkEntity(SyncKind.MY_FILM, "main", "tag", "key", true, stamp = 42L, stampNode = "node", name = "Name", group = "G", guideId = "g1", year = 1999)
        val ok = SyncWire.decode(SyncWire.encode(1, 7, listOf(m, m.copy(kind = SyncKind.MY_SHOW, present = false, name = null, group = null, guideId = null, year = null), m.copy(kind = SyncKind.FAVOURITE)), more = true)) as SyncWire.Decoded.Ok
        assertEquals(7L, ok.message.since)
        assertTrue(ok.message.more)
        assertEquals(listOf(SyncKind.MY_FILM, SyncKind.MY_SHOW, SyncKind.FAVOURITE), ok.message.marks.map { it.kind })
        assertEquals(m, ok.message.marks[0])
        assertEquals(false, ok.message.marks[1].present)
    }

    @Test fun wireDropsMarksItCannotUse() {
        val json = """{"v":1,"since":0,"future":{"a":[1]},"marks":[{"k":"ZZ","t":"t","i":"i","p":true,"s":1,"n":"x"},
            {"k":"F","t":"t","i":"${"x".repeat(600)}","p":true,"s":1,"n":"x"},{"k":"F","t":"t","i":"ok","p":true,"s":1,"n":"x","extra":5}]}"""
        val ok = SyncWire.decode(json.toByteArray()) as SyncWire.Decoded.Ok
        assertEquals(listOf("ok"), ok.message.marks.map { it.itemKey })
        assertTrue(SyncWire.decode("""{"v":3,"marks":"whatever"}""".toByteArray()) is SyncWire.Decoded.Newer)
    }

    private val otherProfile = ProfileId.parse("0123456789abcdef")!!

    @Test fun theEchoGuardIncludesTheProfile() {
        val m = markFor("t", "k", node = "tv-a")
        val twin = m.copy(profileId = otherProfile.value)
        // Same item, stamp and node, two profiles: neither stands in for the other.
        assertTrue(SyncExchange.identity(m) != SyncExchange.identity(twin))
        assertEquals(SyncExchange.identity(m), SyncExchange.identity(m.copy(seq = 9, name = "Renamed")))
    }

    @Test fun marksOfOtherProfilesAreNotSentYet() = runBlocking {
        val pa = a.playlist(); val pb = b.playlist()
        a.channels(pa, "c1", "c2"); b.channels(pb, "c1", "c2")
        a.favourite(pa, "c1")
        a.favourites.toggle(otherProfile, a.db.channelDao().byKey(pa, "c2")!!)
        assertEquals(2, a.db.syncMarkDao().count())

        val out = a.exchange.outgoing(0)

        assertEquals(listOf("c1"), out.marks.map { it.itemKey })
        assertEquals("the withheld mark does not hold the cursor back", a.db.syncMarkDao().maxSeq(), out.cursor)

        link(a, b)
        assertEquals(1, b.db.syncMarkDao().count())
        assertNull(b.db.syncMarkDao().get(MarkKey(SyncKind.FAVOURITE, otherProfile.value, a.tag(pa), "c2")))
        assertEquals(setOf("c1"), b.favouriteKeys())
    }

    @Test fun cursorsAdvanceOverWithheldMarks() = runBlocking {
        val dao = a.db.syncMarkDao()
        for (i in 0 until 500) dao.put(markFor("t", "k$i").copy(profileId = otherProfile.value))

        val out = a.exchange.outgoing(0, mainOnly = true)

        assertTrue(out.marks.isEmpty())
        assertEquals(dao.maxSeq(), out.cursor)
        assertTrue("a full page of withheld marks says there may be more", out.full)
    }

    @Test fun mainOnlyPagingNeverStalls() = runBlocking {
        val dao = a.db.syncMarkDao()
        for (i in 0 until 1_200) {
            dao.put(markFor("t", "k$i").copy(profileId = if (i % 3 == 0) "main" else otherProfile.value))
        }
        var cursor = 0L
        var sent = 0
        var pages = 0
        while (true) {
            val page = a.exchange.outgoing(cursor, mainOnly = true)
            assertTrue(page.marks.all { it.profileId == "main" })
            sent += page.marks.size
            pages++
            assertTrue("page $pages", pages < 10)
            if (!page.full) break
            assertTrue(page.cursor > cursor)
            cursor = page.cursor
        }
        assertEquals(400, sent)
    }

    @Test fun anOutgoingPageCarriesEveryProfileWhenNotMainOnly() = runBlocking {
        val dao = a.db.syncMarkDao()
        dao.put(markFor("t", "m"))
        dao.put(markFor("t", "o").copy(profileId = otherProfile.value))
        val out = a.exchange.outgoing(0, mainOnly = false)
        assertEquals(listOf("main", otherProfile.value), out.marks.map { it.profileId })
    }

    @Test fun skipHeardComparesTheProfileToo() = runBlocking {
        val dao = a.db.syncMarkDao()
        val heard = markFor("t", "k1", node = "tv-b")
        dao.put(heard)
        // The same stamp and node under another profile is a different fact: it has not been heard.
        dao.put(markFor("t", "k1", node = "tv-b").copy(profileId = otherProfile.value))
        val at = a.exchange.skipHeard(0, setOf(SyncExchange.provenance(heard)))
        assertEquals(dao.get(MarkKey(SyncKind.FAVOURITE, "main", "t", "k1"))!!.seq, at)
    }

    private fun recordFor(id: ProfileId, name: String) =
        ProfileRecord(id, name, 2, false, false, null, stampAt(1_699_000_000_000L), "tv-x")

    @Test fun aVersion2BodyIsAnsweredInTheVersionThisTvSupportsWithEveryProfile() = runBlocking {
        val pa = a.playlist()
        a.channels(pa, "c1")
        a.profiles.applyRemote(listOf(recordFor(otherProfile, "Ann")), a.wallMs)
        a.favourites.toggle(otherProfile, a.db.channelDao().byKey(pa, "c1")!!)
        a.favourite(pa, "c1")

        val reply = b.caller.call(a.peer(), SyncExchange.EXCHANGE_PATH, SyncWire.encode(2, 0, emptyList()))!!

        assertEquals(200, reply.code)
        val message = (SyncWire.decode(reply.body) as SyncWire.Decoded.Ok).message
        assertEquals(minOf(io.github.loopholetv.cast.CastAnnounce.SYNC_VERSION, 2), message.version)
        assertEquals(setOf("main", otherProfile.value), message.marks.map { it.profileId }.toSet())
        assertEquals(listOf(otherProfile), message.profiles.map { it.id })
    }

    @Test fun aVersion1BodyIsAnsweredInVersion1WithMainMarksAndNoProfiles() = runBlocking {
        val pa = a.playlist()
        a.channels(pa, "c1")
        a.profiles.applyRemote(listOf(recordFor(otherProfile, "Ann")), a.wallMs)
        a.favourites.toggle(otherProfile, a.db.channelDao().byKey(pa, "c1")!!)
        a.favourite(pa, "c1")

        val reply = b.caller.call(a.peer(), SyncExchange.EXCHANGE_PATH, SyncWire.encode(1, 0, emptyList()))!!

        val message = (SyncWire.decode(reply.body) as SyncWire.Decoded.Ok).message
        assertEquals(1, message.version)
        assertEquals(listOf("main"), message.marks.map { it.profileId })
        assertTrue(message.profiles.isEmpty())
        assertFalse(String(reply.body).contains("profiles"))
    }

    @Test fun aFailedProfileApplyAnswers500AndAppliesNoMarkOfTheMessage() = runBlocking {
        val pa = a.playlist()
        a.channels(pa, "c1")
        // Renaming the original updates an existing row; the trigger makes that update fail.
        a.db.openHelper.writableDatabase.execSQL("CREATE TRIGGER no_profile_update BEFORE UPDATE ON profiles BEGIN SELECT RAISE(ABORT, 'x'); END")
        val rename = ProfileRecord(ProfileId.MAIN, "Home", 0, false, false, null, stampAt(1_699_000_000_000L), "tv-x")
        val body = SyncWire.encode(2, 0, listOf(markFor(a.tag(pa), "c1")), listOf(rename))

        val reply = b.caller.call(a.peer(), SyncExchange.EXCHANGE_PATH, body)!!

        assertEquals(500, reply.code)
        assertEquals(0, a.db.syncMarkDao().count())
        assertTrue(a.favouriteKeys().isEmpty())
    }

    private val winner = ProfileId.parse("0123456789abcdef")!!
    private val loser = ProfileId.parse("fedcba9876543210")!!

    private fun twin(id: ProfileId) = recordFor(id, "Twin")

    private suspend fun SyncTestTv.hold(id: ProfileId, playlist: Long) {
        db.favouriteDao().add(id.value, io.github.loopholetv.data.db.ChannelRef(playlist, "c1"), java.time.Instant.ofEpochMilli(1))
    }

    private suspend fun SyncTestTv.heldBy(id: ProfileId) = db.favouriteDao().refs(id.value).first().map { it.key }

    @Test fun applyProfilesReportsThatTheProfileInUseWasTouched() = runBlocking {
        a.profiles.applyRemote(listOf(twin(loser)), a.wallMs)
        a.active = loser
        val newer = ProfileRecord(loser, "Twin", 2, true, false, null, stampAt(1_699_500_000_000L), "tv-x")
        assertTrue(a.exchange.applyProfiles(listOf(newer)).activeAffected)
        a.active = ProfileId.MAIN
        val newest = ProfileRecord(loser, "Twin", 3, true, false, null, stampAt(1_699_600_000_000L), "tv-x")
        assertFalse(a.exchange.applyProfiles(listOf(newest)).activeAffected)
    }

    @Test fun theClientPathHoldsAMergeOfTheProfileInUse() = runBlocking {
        val pa = a.playlist()
        a.channels(pa, "c1")
        a.profiles.applyRemote(listOf(twin(loser)), a.wallMs)
        a.active = loser
        a.hold(loser, pa)
        b.profiles.applyRemote(listOf(twin(winner)), b.wallMs)

        assertEquals(SyncOutcome.DONE, a.service().reconcile(b.peer(sync = 2)))

        // What came back from the other TV merged the profile in use away: stored, but nothing under it moved.
        val row = a.db.profileDao().get(loser.value)!!
        assertTrue(row.deleted)
        assertEquals(winner.value, row.mergedInto)
        assertEquals(listOf("c1"), a.heldBy(loser))
        assertEquals(emptyList<String>(), a.heldBy(winner))
    }

    @Test fun theServePathHoldsAMergeOfTheProfileInUse() = runBlocking {
        val pb = b.playlist()
        b.channels(pb, "c1")
        b.profiles.applyRemote(listOf(twin(loser)), b.wallMs)
        b.active = loser
        b.hold(loser, pb)
        a.profiles.applyRemote(listOf(twin(winner)), a.wallMs)

        assertEquals(SyncOutcome.DONE, a.service().reconcile(b.peer(sync = 2)))

        val row = b.db.profileDao().get(loser.value)!!
        assertTrue(row.deleted)
        assertEquals(listOf("c1"), b.heldBy(loser))
    }

    @Test fun aMergeOfAProfileNotInUseMovesItsRowsAtOnce() = runBlocking {
        val pb = b.playlist()
        b.channels(pb, "c1")
        b.profiles.applyRemote(listOf(twin(loser)), b.wallMs)
        b.hold(loser, pb)
        a.profiles.applyRemote(listOf(twin(winner)), a.wallMs)

        assertEquals(SyncOutcome.DONE, a.service().reconcile(b.peer(sync = 2)))

        assertEquals(listOf("c1"), b.heldBy(winner))
        assertEquals(emptyList<String>(), b.heldBy(loser))
    }

    @Test fun theServicePurgesOldProfileTombstonesButNotTheOneInUse() = runBlocking {
        val oldMs = a.wallMs - 100L * 24 * 3600 * 1000
        fun tomb(id: ProfileId) = io.github.loopholetv.data.db.ProfileEntity(id.value, null, 0, false, true, oldMs shl 16, "tv-x", 0, null)
        a.db.profileDao().upsert(tomb(loser))
        a.db.profileDao().upsert(tomb(winner))
        a.db.profileDao().upsert(io.github.loopholetv.data.db.ProfileEntity("1111111111111111", "Live", 0, false, false, a.wallMs shl 16, "tv-x", 0, null))
        a.active = winner
        a.service().purge()
        assertEquals(setOf("main", winner.value, "1111111111111111"), a.db.profileDao().allOnce().map { it.id }.toSet())
    }

    @Test fun aFailingMergeKeepsTheRecordsAndTheMessageGoing() = runBlocking {
        a.afterHook = { throw IllegalStateException("boom") }
        val result = a.exchange.applyProfiles(listOf(twin(winner)))
        assertTrue(result.changed)
        assertFalse(a.db.profileDao().get(winner.value)!!.deleted)
        // The merge runs at the next opportunity.
        a.afterHook = { a.merger.run(it) }
        a.profiles.applyRemote(listOf(twin(loser)), a.wallMs)
        a.exchange.applyProfiles(listOf(recordFor(ProfileId.parse("1111111111111111")!!, "Other")))
        assertTrue(a.db.profileDao().get(loser.value)!!.deleted)
    }
}
