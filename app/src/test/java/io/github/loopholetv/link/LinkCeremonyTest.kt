package io.github.loopholetv.link

import io.github.loopholetv.cast.CastAnnounce
import io.github.loopholetv.cast.CastPeer
import io.github.loopholetv.cast.CastStatus
import io.github.loopholetv.cast.PeerTable
import io.github.loopholetv.cast.net.LocalHttpServer
import java.net.InetAddress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLog

private class MemoryStore : LinkGroupStore {
    private val state = MutableStateFlow<LinkGroup?>(null)
    override val group: StateFlow<LinkGroup?> get() = state
    override val loaded: StateFlow<Boolean> = MutableStateFlow(true)
    override suspend fun load(): LinkGroup? = state.value
    override suspend fun save(group: LinkGroup?) {
        state.value = group
    }
}

/** One TV for ceremony tests: its own server, peer list, group store and controller. */
private class LinkTestTv(
    val id: String,
    val name: String,
    scope: CoroutineScope,
    http: OkHttpClient,
    clock: () -> Long,
    lifetimeMs: Long = LinkRequest.LIFETIME_MS,
    isLocal: (InetAddress) -> Boolean = { true },
    waitRetryMs: Long = 3_000L,
    senderGraceMs: Long = 5_000L,
    newCode: () -> String = LinkRequest::newCode,
) {
    val holds = io.github.loopholetv.setup.HoldReasons()
    val server = LocalHttpServer(scope)
    val table = PeerTable(id, clock, expiryMs = Long.MAX_VALUE / 4)
    val store = MemoryStore()
    val controller = LinkController(
        scope = scope, server = server, table = table, http = http, store = store,
        selfId = { id }, selfName = { name }, clock = clock, lifetimeMs = lifetimeMs, isLocal = isLocal,
        waitRetryMs = waitRetryMs, senderGraceMs = senderGraceMs, newCode = newCode, holds = holds,
    )
    val port: Int

    init {
        controller.register()
        controller.register() // a second call is harmless
        port = server.start(listOf(InetAddress.getByName("127.0.0.1")))
    }

    val state: LinkState get() = controller.state.value
    val group: LinkGroup? get() = store.group.value

    fun hold(group: LinkGroup) = runBlocking { store.save(group) }

    /** Lists [other] as a peer seen at [host], saying what group it is in now. */
    fun sees(other: LinkTestTv, sync: Int = CastAnnounce.SYNC_VERSION, host: String = "127.0.0.1") {
        val tag = other.group?.let { groupTag(it.id) }
        table.seen(CastAnnounce(other.id, other.name, other.port, CastStatus.IDLE, true, null, null, null, seq = 1, setup = 2, sync = sync, grp = tag), host)
    }

    fun peer(otherId: String): CastPeer = table.peers.value.first { it.id == otherId }

    fun await(timeoutMs: Long = 30_000, what: (LinkState) -> Boolean): LinkState = runBlocking {
        withTimeout(timeoutMs) { controller.state.first(what) }
    }

    /** The request is on the prompt: the person agrees, and the code shows. */
    fun showing(): LinkState.ShowingCode {
        await { it is LinkState.Requested || it is LinkState.ShowingCode }
        controller.showCode()
        return await { it is LinkState.ShowingCode } as LinkState.ShowingCode
    }

    fun code(): String = showing().code

    fun close() {
        server.stop()
    }
}

@RunWith(RobolectricTestRunner::class)
class LinkCeremonyTest {
    @Volatile private var now = 1_000_000L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val http = OkHttpClient()
    private val tvs = ArrayList<LinkTestTv>()

    @After fun tearDown() {
        tvs.forEach { it.close() }
        scope.cancel()
        http.dispatcher.executorService.shutdown()
        http.connectionPool.evictAll()
    }

    private fun tv(id: String, name: String, lifetimeMs: Long = LinkRequest.LIFETIME_MS, isLocal: (InetAddress) -> Boolean = { true }) =
        LinkTestTv(id, name, scope, http, { now }, lifetimeMs, isLocal).also { tvs += it }

    /** A TV that sends a code typed too early again after 100 ms, and whose code is [code] when it shows one. */
    private fun waiter(
        id: String, name: String, code: String = "4321", client: OkHttpClient = http,
        lifetimeMs: Long = LinkRequest.LIFETIME_MS, senderGraceMs: Long = 5_000L,
    ) = LinkTestTv(id, name, scope, client, { now }, lifetimeMs, { true }, waitRetryMs = 100, senderGraceMs = senderGraceMs, newCode = { code }).also { tvs += it }

    /** Counts the code posts [a]'s TV makes and can hold one of them until released. */
    private class PostGate {
        val posts = java.util.concurrent.atomic.AtomicInteger()
        /** The number of the post to hold (1 is the first), or 0 for none. */
        @Volatile var holdAt = 0
        val held = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val client: OkHttpClient = OkHttpClient.Builder().addInterceptor { chain ->
            if (chain.request().url.encodedPath.endsWith("/group")) {
                if (posts.incrementAndGet() == holdAt) {
                    held.countDown()
                    release.await()
                }
            }
            chain.proceed(chain.request())
        }.build()
    }

    private fun house(id: String, vararg members: Pair<String, String>) =
        LinkGroup(id, ByteArray(32) { (it * 7 + id.length).toByte() }, members.map { LinkedTv(it.first, it.second, 5L) })

    private fun wrong(code: String) = ((code.toInt() + 1) % 10_000).toString().padStart(4, '0')

    /** [a] and [b] see each other; [a] starts and types [b]'s code. */
    private fun link(a: LinkTestTv, b: LinkTestTv) {
        a.sees(b)
        b.sees(a)
        a.controller.start(a.peer(b.id))
        val code = b.code()
        a.await { it is LinkState.EnteringCode }
        a.controller.submitCode(code)
        a.await { it is LinkState.Done }
        b.await { it is LinkState.Done }
    }

    private fun others(tv: LinkTestTv) = tv.group!!.tvs.map { it.id }.toSet()

    @Test fun neitherGroupedCreatesOneOnTheEnteringTv() {
        val a = tv("a", "Living room")
        val b = tv("b", "Bedroom")
        link(a, b)
        val ga = a.group
        val gb = b.group
        assertNotNull(ga)
        assertEquals(32, ga!!.key.size)
        assertEquals(ga.id, gb!!.id)
        assertArrayEquals(ga.key, gb.key)
        assertEquals(LinkState.Done("Bedroom"), a.state)
        assertEquals(LinkState.Done("Living room"), b.state)
    }

    @Test fun onlyEnteringGroupedSendsItsGroup() {
        val a = tv("a", "Living room")
        val b = tv("b", "Bedroom")
        a.hold(house("house-one-0000000", "x" to "Den"))
        link(a, b)
        assertEquals("house-one-0000000", b.group!!.id)
        assertArrayEquals(a.group!!.key, b.group!!.key)
        assertEquals(setOf("x", "b"), others(a))
        assertEquals(setOf("x", "a"), others(b))
    }

    @Test fun onlyTargetGroupedTargetSendsItsGroup() {
        val a = tv("a", "Living room")
        val b = tv("b", "Bedroom")
        b.hold(house("house-two-0000000", "x" to "Den"))
        a.sees(b)
        b.sees(a)
        a.controller.start(a.peer("b"))
        val showing = b.showing()
        assertFalse("the target keeps its group", showing.leavesGroup)
        a.await { it is LinkState.EnteringCode }
        a.controller.submitCode(showing.code)
        a.await { it is LinkState.Done }
        b.await { it is LinkState.Done }
        assertEquals("house-two-0000000", a.group!!.id)
        assertEquals("house-two-0000000", b.group!!.id)
        assertArrayEquals(b.group!!.key, a.group!!.key)
        assertEquals(setOf("x", "b"), others(a))
        assertEquals(setOf("x", "a"), others(b))
    }

    @Test fun bothGroupedEnteringWinsAndTargetWarns() {
        val a = tv("a", "Living room")
        val b = tv("b", "Bedroom")
        a.hold(house("house-one-0000000", "x" to "Den"))
        b.hold(house("house-two-0000000", "y" to "Attic"))
        a.sees(b)
        b.sees(a)
        a.controller.start(a.peer("b"))
        val showing = b.showing()
        assertTrue("the target leaves its group", showing.leavesGroup)
        a.await { it is LinkState.EnteringCode }
        a.controller.submitCode(showing.code)
        a.await { it is LinkState.Done }
        b.await { it is LinkState.Done }
        assertEquals("house-one-0000000", b.group!!.id)
        assertEquals("house-one-0000000", a.group!!.id)
        assertEquals("the target's old house is not carried over", setOf("x", "a"), others(b))
        assertEquals(setOf("x", "b"), others(a))
    }

    @Test fun bothEndsHoldTheSameKeyAndMembers() {
        val a = tv("a", "Living room")
        val b = tv("b", "Bedroom")
        link(a, b)
        assertArrayEquals(a.group!!.key, b.group!!.key)
        assertEquals(a.group!!.id, b.group!!.id)
        assertEquals(listOf(LinkedTv("b", "Bedroom", a.group!!.tvs.single().lastSeenMs)), a.group!!.tvs)
        assertEquals(listOf(LinkedTv("a", "Living room", b.group!!.tvs.single().lastSeenMs)), b.group!!.tvs)
        assertEquals("both TVs now announce the same group", groupTag(a.group!!.id), groupTag(b.group!!.id))
    }

    @Test fun threeWrongCodesCancelBothSides() {
        val a = tv("a", "Living room")
        val b = tv("b", "Bedroom")
        a.sees(b)
        b.sees(a)
        a.controller.start(a.peer("b"))
        val code = b.code()
        a.await { it is LinkState.EnteringCode }
        a.controller.submitCode(wrong(code))
        assertEquals(LinkState.EnteringCode("Bedroom", wrongCodes = 1), a.await { it is LinkState.EnteringCode && it.wrongCodes == 1 })
        a.controller.submitCode(wrong(code))
        a.await { it is LinkState.EnteringCode && it.wrongCodes == 2 }
        a.controller.submitCode(wrong(code))
        assertEquals(LinkState.Failed(LinkFailure.WRONG_CODES), a.await { it is LinkState.Failed })
        assertEquals(LinkState.Failed(LinkFailure.WRONG_CODES), b.await { it is LinkState.Failed })
        assertNull(a.group)
        assertNull(b.group)
        assertNull("the target is free", b.controller.host.current())
        assertNull("the enterer is free", a.controller.host.current())
    }

    @Test fun payloadOpenedWithWrongCodeLeavesNoGroup() {
        val a = tv("a", "Living room")
        val b = tv("b", "Bedroom")
        a.sees(b)
        b.sees(a)
        a.controller.start(a.peer("b"))
        val code = b.code()
        a.await { it is LinkState.EnteringCode }
        a.controller.submitCode(wrong(code))
        a.await { it is LinkState.EnteringCode && it.wrongCodes == 1 }
        assertNull(a.group)
        assertNull(b.group)
        assertTrue("the target still shows its code", b.state is LinkState.ShowingCode)
        // The right code still works afterwards.
        a.controller.submitCode(code)
        a.await { it is LinkState.Done }
        assertNotNull(b.group)
    }

    @Test fun expiresAfterTwoMinutes() {
        assertEquals(2 * 60 * 1000L, LinkRequest.LIFETIME_MS)
        assertEquals(3, LinkRequest.MAX_ATTEMPTS)
        val a = tv("a", "Living room", lifetimeMs = 400)
        val b = tv("b", "Bedroom", lifetimeMs = 400)
        a.sees(b)
        b.sees(a)
        a.controller.start(a.peer("b"))
        b.code()
        assertEquals(LinkState.Failed(LinkFailure.EXPIRED), b.await { it is LinkState.Failed })
        assertEquals(LinkState.Failed(LinkFailure.EXPIRED), a.await { it is LinkState.Failed })
        assertNull(b.controller.host.current())
        assertNull(a.controller.host.current())
    }

    @Test fun aCodeTypedAfterTheRequestExpiredIsRefused() {
        val a = tv("a", "Living room")
        val b = tv("b", "Bedroom")
        a.sees(b)
        b.sees(a)
        a.controller.start(a.peer("b"))
        val code = b.code()
        a.await { it is LinkState.EnteringCode }
        now += LinkRequest.LIFETIME_MS + 1
        a.controller.submitCode(code)
        assertEquals(LinkState.Failed(LinkFailure.EXPIRED), a.await { it is LinkState.Failed })
        assertNull(a.group)
        assertNull(b.group)
    }

    @Test fun eitherSideCanCancel() {
        val a = tv("a", "Living room")
        val b = tv("b", "Bedroom")
        a.sees(b)
        b.sees(a)
        a.controller.start(a.peer("b"))
        b.code()
        a.await { it is LinkState.EnteringCode }
        a.controller.cancel()
        assertEquals(LinkState.Idle, a.state)
        assertEquals(LinkState.Failed(LinkFailure.CANCELLED), b.await { it is LinkState.Failed })
        assertNull(b.controller.host.current())
        b.controller.cancel()
        assertEquals(LinkState.Idle, b.state)

        now += 60_000
        a.controller.start(a.peer("b"))
        b.code()
        a.await { it is LinkState.EnteringCode }
        b.controller.cancel()
        assertEquals(LinkState.Idle, b.state)
        assertEquals(LinkState.Failed(LinkFailure.CANCELLED), a.await { it is LinkState.Failed })
        assertNull(a.controller.host.current())
        assertNull(a.group)
        assertNull(b.group)
    }

    @Test fun secondRequestWhileBusyIsRefused() {
        val a = tv("a", "Living room")
        val b = tv("b", "Bedroom")
        val c = tv("c", "Den")
        a.sees(b)
        b.sees(a)
        c.sees(b)
        b.sees(c)
        a.controller.start(a.peer("b"))
        val first = b.showing()
        assertEquals("Living room", first.peerName)
        c.controller.start(c.peer("b"))
        assertEquals(LinkState.Failed(LinkFailure.BUSY), c.await { it is LinkState.Failed })
        assertEquals("the first request is untouched", first, b.state)
        a.await { it is LinkState.EnteringCode }
        a.controller.submitCode(first.code)
        a.await { it is LinkState.Done }
    }

    @Test fun linkRequestsAreRefusedWhileThePickerIsUp() {
        val a = tv("a", "Living room")
        val b = tv("b", "Bedroom")
        a.sees(b)
        b.sees(a)
        b.holds.set(io.github.loopholetv.setup.HoldReasons.Reason.PICKER, true)
        a.controller.start(a.peer("b"))
        assertEquals(LinkState.Failed(LinkFailure.BUSY), a.await { it is LinkState.Failed })
        assertEquals(LinkState.Idle, b.state)
        a.controller.cancel()
        b.holds.set(io.github.loopholetv.setup.HoldReasons.Reason.PICKER, false)
        a.controller.start(a.peer("b"))
        b.showing()
    }

    @Test fun olderTvIsNotLinked() {
        val a = tv("a", "Living room")
        val b = tv("b", "Bedroom")
        a.sees(b, sync = 0)
        b.sees(a)
        a.controller.start(a.peer("b"))
        assertEquals(LinkState.Failed(LinkFailure.OLDER_VERSION), a.await { it is LinkState.Failed })
        assertEquals("nothing was sent", LinkState.Idle, b.state)
        assertNull(a.controller.host.current())
    }

    @Test fun aTargetTurnsAwayAnAskerThatPredatesLinking() {
        val a = tv("a", "Living room")
        val b = tv("b", "Bedroom")
        a.sees(b)
        b.sees(a, sync = 0)
        a.controller.start(a.peer("b"))
        assertEquals(LinkState.Failed(LinkFailure.OLDER_VERSION), a.await { it is LinkState.Failed })
        assertEquals(LinkState.Idle, b.state)
    }

    @Test fun anUnreachableTvIsOffline() {
        val a = tv("a", "Living room")
        val b = tv("b", "Bedroom")
        a.sees(b)
        b.close()
        a.controller.start(a.peer("b"))
        assertEquals(LinkState.Failed(LinkFailure.OFFLINE), a.await { it is LinkState.Failed })
    }

    @Test fun startingOnATvInTheSameGroupDoesNothing() {
        val a = tv("a", "Living room")
        val b = tv("b", "Bedroom")
        val shared = house("house-one-0000000")
        a.hold(shared)
        b.hold(shared)
        a.sees(b)
        b.sees(a)
        a.controller.start(a.peer("b"))
        assertEquals(LinkState.Idle, a.state)
        assertEquals(LinkState.Idle, b.state)
        assertNull(a.controller.host.current())
    }

    @Test fun anAskFromAnUnknownTvIsRefused() {
        val b = tv("b", "Bedroom")
        assertEquals(403, post(b, LinkCeremonyHost.ASK, """{"from":"nobody"}"""))
        assertEquals(LinkState.Idle, b.state)
    }

    @Test fun anAskFromAnotherAddressThanTheAnnouncedOneIsRefused() {
        val a = tv("a", "Living room")
        val b = tv("b", "Bedroom")
        // B believes A lives elsewhere; the request arrives from loopback.
        b.sees(a, host = "10.0.0.5")
        assertEquals(403, post(b, LinkCeremonyHost.ASK, """{"from":"a"}"""))
        assertEquals(LinkState.Idle, b.state)
    }

    @Test fun asksFromOneAddressComeOneAtATime() {
        val a = tv("a", "Living room")
        val b = tv("b", "Bedroom")
        a.sees(b)
        b.sees(a)
        a.controller.start(a.peer("b"))
        b.code()
        a.controller.cancel()
        b.await { it is LinkState.Failed }
        b.controller.cancel()
        a.controller.start(a.peer("b"))
        assertEquals("too soon after the last ask", LinkState.Failed(LinkFailure.THROTTLED), a.await { it is LinkState.Failed })
        a.controller.cancel()
        now += LinkCeremonyHost.GLOBAL_ASK_GAP_MS + 1
        a.controller.start(a.peer("b"))
        b.code()
    }

    @Test fun wrongCodesThrottleTheAddress() {
        val a = tv("a", "Living room")
        val b = tv("b", "Bedroom")
        a.sees(b)
        b.sees(a)
        repeat(2) {
            now += LinkCeremonyHost.GLOBAL_ASK_GAP_MS + 1
            a.controller.start(a.peer("b"))
            val code = b.code()
            a.await { it is LinkState.EnteringCode }
            repeat(LinkRequest.MAX_ATTEMPTS) { i ->
                a.controller.submitCode(wrong(code))
                if (i < LinkRequest.MAX_ATTEMPTS - 1) a.await { it is LinkState.EnteringCode && it.wrongCodes == i + 1 }
            }
            assertEquals(LinkState.Failed(LinkFailure.WRONG_CODES), a.await { it is LinkState.Failed })
            a.controller.cancel()
            b.controller.cancel()
        }
        now += LinkCeremonyHost.GLOBAL_ASK_GAP_MS + 1
        a.controller.start(a.peer("b"))
        assertEquals("six wrong codes from one address", LinkState.Failed(LinkFailure.THROTTLED), a.await { it is LinkState.Failed })
        assertEquals(LinkState.Idle, b.state)
    }

    @Test fun groupKeyNeverAppearsInStateOrLogs() {
        ShadowLog.clear()
        val a = tv("a", "Living room")
        val b = tv("b", "Bedroom")
        a.sees(b)
        b.sees(a)
        a.controller.start(a.peer("b"))
        val code = b.code()
        val showingText = b.state.toString()
        a.await { it is LinkState.EnteringCode }
        val enteringText = a.state.toString()
        a.controller.submitCode(code)
        a.await { it is LinkState.Done }
        b.await { it is LinkState.Done }
        val key = a.group!!.key
        val secrets = listOf(
            key.joinToString("") { "%02x".format(it) },
            android.util.Base64.encodeToString(key, android.util.Base64.NO_WRAP),
            android.util.Base64.encodeToString(key, android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP),
            a.group!!.id,
        )
        val texts = listOf(
            a.state.toString(), b.state.toString(), a.controller.toString(), b.controller.toString(),
            a.group.toString(), b.group.toString(), showingText, enteringText,
        ) + ShadowLog.getLogs().map { it.msg.orEmpty() }
        for (text in texts) for (secret in secrets) assertFalse("a secret leaked into: $text", text.contains(secret))
        assertFalse("the code is never in a state's text", showingText.contains(code))
        assertTrue("nothing is logged", ShadowLog.getLogs().none { it.msg.orEmpty().contains(code) })
    }

    @Test fun ceremonyRoutesRefuseNonLocalRemotes() {
        val b = tv("b", "Bedroom", isLocal = { false })
        val a = tv("a", "Living room")
        b.sees(a)
        for (route in listOf(LinkCeremonyHost.ASK, LinkCeremonyHost.GROUP, LinkCeremonyHost.CANCEL)) {
            assertEquals(route, 403, post(b, "$route?id=0123456789abcdef0123456789abcdef", """{"from":"a","id":"0123456789abcdef0123456789abcdef"}"""))
        }
        assertEquals(LinkState.Idle, b.state)
    }

    @Test fun nothingIsShownUntilThePersonAgrees() {
        val a = tv("a", "Living room")
        val b = tv("b", "Bedroom")
        a.sees(b)
        b.sees(a)
        a.controller.start(a.peer("b"))
        assertEquals(LinkState.Requested("Living room", leavesGroup = false), b.await { it is LinkState.Requested })
        b.controller.decline()
        assertEquals(LinkState.Idle, b.state)
        assertEquals(LinkState.Failed(LinkFailure.DECLINED), a.await { it is LinkState.Failed })
        assertNull(b.controller.host.current())
    }

    @Test fun aRequestNobodyAnswersIsDeclined() {
        val a = tv("a", "Living room", lifetimeMs = 300)
        val b = tv("b", "Bedroom", lifetimeMs = 300)
        a.sees(b)
        b.sees(a)
        a.controller.start(a.peer("b"))
        assertEquals(LinkState.Failed(LinkFailure.DECLINED), a.await { it is LinkState.Failed })
        assertEquals(LinkState.Idle, b.state)
    }

    @Test fun aCodeTypedBeforeThePersonAgreedIsNotCountedWhileWaiting() {
        val a = waiter("a", "Living room"); val b = waiter("b", "Bedroom")
        a.sees(b)
        b.sees(a)
        a.controller.start(a.peer("b"))
        b.await { it is LinkState.Requested }
        a.await { it is LinkState.EnteringCode }
        a.controller.submitCode("1234")
        a.await { it is LinkState.Waiting }
        assertEquals(LinkState.Requested("Living room", false), b.state)
        val code = b.code()
        // The code typed early goes again once a code shows; it is one wrong try, and the person types the shown one.
        assertEquals(LinkState.EnteringCode("Bedroom", 1), a.await { it is LinkState.EnteringCode })
        a.controller.submitCode(code)
        a.await { it is LinkState.Done }
    }

    @Test fun promptsAreLimitedForAllAskersTogether() {
        val a = tv("a", "Living room")
        val b = tv("b", "Bedroom")
        a.sees(b)
        b.sees(a)
        a.controller.start(a.peer("b"))
        b.await { it is LinkState.Requested }
        a.controller.cancel()
        b.await { it is LinkState.Failed }
        b.controller.cancel()
        // Past the per-address gap, inside the gap for everyone.
        now += LinkCeremonyHost.MIN_ASK_GAP_MS + 1
        a.controller.start(a.peer("b"))
        assertEquals(LinkState.Failed(LinkFailure.THROTTLED), a.await { it is LinkState.Failed })
        assertEquals("nothing was shown", LinkState.Idle, b.state)
        a.controller.cancel()
        // Five prompts in ten minutes, spaced out: the sixth is refused.
        repeat(LinkCeremonyHost.MAX_PROMPTS - 1) {
            now += LinkCeremonyHost.GLOBAL_ASK_GAP_MS + 1
            a.controller.start(a.peer("b"))
            b.await { it is LinkState.Requested }
            a.controller.cancel()
            b.await { it is LinkState.Failed }
            b.controller.cancel()
        }
        now += LinkCeremonyHost.GLOBAL_ASK_GAP_MS + 1
        a.controller.start(a.peer("b"))
        assertEquals(LinkState.Failed(LinkFailure.THROTTLED), a.await { it is LinkState.Failed })
        assertEquals(LinkState.Idle, b.state)
        now += LinkCeremonyHost.PROMPT_WINDOW_MS
        a.controller.cancel()
        a.controller.start(a.peer("b"))
        b.await { it is LinkState.Requested }
    }

    @Test fun wrongGuessesFromManyAddressesTogetherThrottleEveryAddress() {
        val host = LinkCeremonyHost(
            peerById = { null }, isPeerHost = { true }, clock = { now }, isLocal = { true }, currentGroup = { null },
            self = { LinkedTv("b", "Bedroom", 0) }, saveGroup = {}, newGroup = { error("unused") }, wallClock = { now },
            listener = object : LinkCeremonyHost.Listener {
                override fun requested(slot: LinkCeremonyHost.Slot, leavesGroup: Boolean) {}
                override fun warned(slot: LinkCeremonyHost.Slot) {}
                override fun accepted(slot: LinkCeremonyHost.Slot) {}
                override fun linked(slot: LinkCeremonyHost.Slot) {}
                override fun ended(slot: LinkCeremonyHost.Slot, reason: LinkCeremonyHost.End) {}
            },
        )
        for (i in 1 until LinkCeremonyHost.ALL_WRONG_GUESSES_BEFORE_THROTTLE) host.recordWrongGuess("10.0.0.$i")
        assertFalse("each address stayed under its own limit", host.throttled("10.0.1.1"))
        host.recordWrongGuess("10.0.0.200")
        assertTrue("together they crossed the limit", host.throttled("10.0.1.1"))
        now += LinkCeremonyHost.THROTTLE_MS + 1
        assertFalse(host.throttled("10.0.1.1"))
    }

    // A TV announcing no group, while the other holds one: the stale-announce race.

    @Test fun anUngroupedTvTakesTheTargetsGroupWhenItsAnnounceHidIt() {
        val a = tv("a", "Living room")
        val b = tv("b", "Bedroom")
        b.sees(a) // B hears A without a group
        a.sees(b) // A believes B has no group...
        b.hold(house("house-two-0000000", "x" to "Den")) // ...but it has.
        a.controller.start(a.peer("b"))
        val code = b.code()
        a.await { it is LinkState.EnteringCode }
        a.controller.submitCode(code)
        a.await { it is LinkState.Done }
        b.await { it is LinkState.Done }
        assertEquals("house-two-0000000", a.group!!.id)
        assertEquals("house-two-0000000", b.group!!.id)
        assertEquals(setOf("x", "b"), others(a))
    }

    @Test fun aGroupedTvThatWouldReplaceAnotherTvsHiddenGroupMustSayItFirst() {
        val a = tv("a", "Living room")
        val b = tv("b", "Bedroom")
        b.sees(a) // B hears A before it has a group
        a.hold(house("house-one-0000000", "x" to "Den"))
        a.sees(b) // A believes B has no group...
        b.hold(house("house-two-0000000", "y" to "Attic")) // ...but it has
        a.controller.start(a.peer("b"))
        val first = b.showing()
        assertFalse("B was not told it would leave", first.leavesGroup)
        a.await { it is LinkState.EnteringCode }
        a.controller.submitCode(first.code)
        assertEquals(LinkState.EnteringCode("Bedroom", 0, otherLeaves = true), a.await { it is LinkState.EnteringCode && it.otherLeaves })
        assertEquals("B now says it leaves", true, (b.await { it is LinkState.ShowingCode && it.leavesGroup } as LinkState.ShowingCode).leavesGroup)
        assertEquals("nothing was replaced", "house-two-0000000", b.group!!.id)
        a.controller.submitCode(first.code)
        a.await { it is LinkState.Done }
        b.await { it is LinkState.Done }
        assertEquals("house-one-0000000", b.group!!.id)
    }

    // The exchange itself, from a TV that speaks the protocol by hand.

    private inner class Hand(val target: LinkTestTv, val asId: String = "a", val asName: String = "Living room") {
        val pair = LinkExchange.newKeyPair()
        var id = ""
        var theirPublic = ByteArray(0)

        fun ask(pub: ByteArray = pair.public.encoded): Int {
            val body = """{"from":"$asId","pub":"${LinkExchange.hex(pub)}"}"""
            val request = Request.Builder().url("http://127.0.0.1:${target.port}${LinkCeremonyHost.ASK}")
                .post(body.toRequestBody("application/json".toMediaType())).build()
            return http.newCall(request).execute().use { r ->
                val text = r.body.string()
                if (r.code == 200) {
                    id = Regex(""""id":"([^"]+)"""").find(text)!!.groupValues[1]
                    theirPublic = LinkExchange.unhex(Regex(""""pub":"([0-9a-f]+)"""").find(text)!!.groupValues[1])!!
                }
                r.code
            }
        }

        fun transcript(pub: ByteArray = pair.public.encoded) = LinkExchange.transcript(id, pub, theirPublic, asId, target.id)

        fun keys(code: String, pub: ByteArray = pair.public.encoded): LinkExchange.Keys {
            val z = LinkExchange.secret(pair.private, LinkExchange.decodePublic(theirPublic)!!)!!
            return LinkExchange.derive(z, transcript(pub), code)
        }

        fun payload(id: String = asId, withGroup: Boolean = true) =
            LinkPayload(id, asName, emptyList(), "house-hand-000000".takeIf { withGroup }, ByteArray(32) { 9 }.takeIf { withGroup })

        fun message(code: String, payload: LinkPayload = payload(), requestId: String = id): ByteArray {
            val t = transcript()
            val k = keys(code)
            return LinkExchange.confirmation(k, LinkExchange.ENTERS, t) +
                LinkExchange.seal(k.entersToShows, payload.encode(), requestId, LinkExchange.ENTERS, t)
        }

        fun group(message: ByteArray, requestId: String = id): Pair<Int, ByteArray> {
            val request = Request.Builder().url("http://127.0.0.1:${target.port}${LinkCeremonyHost.GROUP}?id=$requestId")
                .post(message.toRequestBody("application/octet-stream".toMediaType())).build()
            return http.newCall(request).execute().use { it.code to it.body.bytes() }
        }
    }

    private fun handTarget(): Pair<LinkTestTv, Hand> {
        val a = tv("a", "Living room")
        val b = tv("b", "Bedroom")
        b.sees(a)
        return b to Hand(b)
    }

    @Test fun aRecordedExchangeHoldsNothingToTryCodesAgainst() {
        val (b, hand) = handTarget()
        assertEquals(200, hand.ask())
        val code = b.code()
        val message = hand.message(code)
        val (status, reply) = hand.group(message)
        assertEquals(200, status)
        b.await { it is LinkState.Done }

        // Everything on the wire: both public keys, the confirmation, the sealed payloads.
        val ownPublic = hand.pair.public.encoded
        val transcript = hand.transcript()
        val confirm = message.copyOfRange(0, LinkExchange.CONFIRM_BYTES)
        val sealed = message.copyOfRange(LinkExchange.CONFIRM_BYTES, message.size)
        val real = hand.keys(code)
        assertArrayEquals("with the secret and the code it opens", hand.payload().encode(), LinkExchange.open(real.entersToShows, sealed, hand.id, LinkExchange.ENTERS, transcript))
        assertTrue(LinkExchange.same(LinkExchange.confirmation(real, LinkExchange.SHOWS, transcript), reply.copyOfRange(0, LinkExchange.CONFIRM_BYTES)))
        // Without the secret, whatever an observer derives from the public values and a code opens nothing.
        val seen = java.security.MessageDigest.getInstance("SHA-256").digest(ownPublic + hand.theirPublic + hand.id.toByteArray())
        for (guess in 0..9999) {
            val c = guess.toString().padStart(4, '0')
            val k = LinkExchange.derive(seen, transcript, c)
            assertNull(c, LinkExchange.open(k.entersToShows, sealed, hand.id, LinkExchange.ENTERS, transcript))
            assertFalse(c, LinkExchange.same(LinkExchange.confirmation(k, LinkExchange.ENTERS, transcript), confirm))
        }
        assertFalse("the group key is not on the wire", String(message, Charsets.ISO_8859_1).contains(String(ByteArray(32) { 9 }, Charsets.ISO_8859_1)))
    }

    @Test fun aWrongConfirmationCountsAndTheRequestBurnsAfterThree() {
        val (b, hand) = handTarget()
        hand.ask()
        val code = b.code()
        val bad = wrong(code)
        val first = hand.group(hand.message(bad))
        assertEquals(409, first.first)
        assertEquals(409, hand.group(hand.message(bad)).first)
        assertEquals(410, hand.group(hand.message(bad)).first)
        assertEquals(LinkState.Failed(LinkFailure.WRONG_CODES), b.await { it is LinkState.Failed })
        assertEquals("a right one is too late", 410, hand.group(hand.message(code)).first)
        assertNull(b.group)
    }

    @Test fun aCapturedMessageReplayedIntoANewRequestFails() {
        val (b, hand) = handTarget()
        hand.ask()
        val code = b.code()
        val captured = hand.message(code)
        assertEquals(200, hand.group(captured).first)
        b.await { it is LinkState.Done }
        b.controller.cancel()
        now += LinkCeremonyHost.GLOBAL_ASK_GAP_MS + 1
        val again = Hand(b)
        assertEquals(200, again.ask())
        b.showing()
        val before = b.group
        assertEquals(409, again.group(captured, requestId = again.id).first)
        assertEquals("the old group is untouched", before, b.group)
    }

    @Test fun aTamperedPublicKeyFails() {
        val (b, hand) = handTarget()
        val good = hand.pair.public.encoded
        val offCurve = good.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        assertNull(LinkExchange.decodePublic(offCurve))
        assertNull(LinkExchange.decodePublic(ByteArray(10)))
        assertEquals(400, hand.ask(offCurve))
        assertEquals(LinkState.Idle, b.state)
        // A key that is not the one the exchange was made with: the confirmation does not hold.
        now += LinkCeremonyHost.GLOBAL_ASK_GAP_MS + 1
        assertEquals(200, hand.ask())
        val code = b.code()
        val other = LinkExchange.newKeyPair().public.encoded
        val t = hand.transcript(other)
        val k = hand.keys(code, other)
        val message = LinkExchange.confirmation(k, LinkExchange.ENTERS, t) +
            LinkExchange.seal(k.entersToShows, hand.payload().encode(), hand.id, LinkExchange.ENTERS, t)
        assertEquals(409, hand.group(message).first)
        assertNull(b.group)
    }

    @Test fun aPayloadSpeakingForAnotherTvIsRefused() {
        val (b, hand) = handTarget()
        hand.ask()
        val code = b.code()
        assertEquals(400, hand.group(hand.message(code, hand.payload(id = "evil"))).first)
        assertNull(b.group)
        assertEquals(LinkState.Failed(LinkFailure.CANCELLED), b.await { it is LinkState.Failed })
    }

    private fun post(tv: LinkTestTv, route: String, json: String): Int {
        val request = Request.Builder()
            .url("http://127.0.0.1:${tv.port}$route")
            .post(json.toRequestBody("application/json".toMediaType()))
            .build()
        return http.newCall(request).execute().use { it.code }
    }

    /** [a] asked [b] and typed [code] before [b]'s person agreed to show one. */
    private fun typedEarly(a: LinkTestTv, b: LinkTestTv, code: String) {
        a.sees(b)
        b.sees(a)
        a.controller.start(a.peer(b.id))
        b.await { it is LinkState.Requested }
        a.await { it is LinkState.EnteringCode }
        a.controller.submitCode(code)
        a.await { it is LinkState.Waiting }
    }

    private fun settled(gate: PostGate): Int {
        val posts = gate.posts.get()
        Thread.sleep(500)
        return posts
    }

    @Test fun aCodeTypedBeforeTheOtherTvShowsItWaitsAndLinksOnceItDoes() {
        val a = waiter("tv-a", "A"); val b = waiter("tv-b", "B")
        typedEarly(a, b, "4321")

        b.code()

        a.await { it is LinkState.Done }
        b.await { it is LinkState.Done }
        assertEquals(a.group!!.id, b.group!!.id)
    }

    @Test fun aWrongCodeTypedEarlyIsOneWrongTryOnceTheCodeShows() {
        val a = waiter("tv-a", "A"); val b = waiter("tv-b", "B")
        typedEarly(a, b, "0000")

        b.code()

        assertEquals(LinkState.EnteringCode("B", 1), a.await { it is LinkState.EnteringCode })
    }

    @Test fun backBetweenTriesEndsTheLinkAndTheTriesStop() {
        val gate = PostGate()
        val a = waiter("tv-a", "A", client = gate.client); val b = waiter("tv-b", "B")
        typedEarly(a, b, "4321")

        a.controller.cancel()

        a.await { it is LinkState.Idle }
        b.await { it is LinkState.Failed }
        val posts = settled(gate)
        assertEquals(posts, gate.posts.get())
    }

    @Test fun backWhileATryIsOnItsWayLetsItFinish() {
        val gate = PostGate()
        val a = waiter("tv-a", "A", client = gate.client); val b = waiter("tv-b", "B")
        // Holds the first retry, which carries the right code once the other TV shows it.
        gate.holdAt = 2
        typedEarly(a, b, "4321")
        assertTrue(gate.held.await(10, java.util.concurrent.TimeUnit.SECONDS))
        b.code()

        a.controller.cancel()
        gate.release.countDown()

        // The other TV accepted it, so both TVs hold the group: no half-made link.
        a.await { it is LinkState.Done }
        b.await { it is LinkState.Done }
        assertEquals(a.group!!.id, b.group!!.id)
        assertEquals(setOf("tv-b"), a.group!!.tvs.map { it.id }.toSet())
        assertEquals(setOf("tv-a"), b.group!!.tvs.map { it.id }.toSet())
    }

    @Test fun backWhileATryThatFailsIsOnItsWayEndsTheLink() {
        val gate = PostGate()
        val a = waiter("tv-a", "A", client = gate.client); val b = waiter("tv-b", "B")
        gate.holdAt = 2
        typedEarly(a, b, "0000")
        assertTrue(gate.held.await(10, java.util.concurrent.TimeUnit.SECONDS))
        b.code()

        a.controller.cancel()
        gate.release.countDown()

        a.await { it is LinkState.Idle }
        assertNull(a.group)
        assertNull(b.group)
        val posts = settled(gate)
        assertEquals(posts, gate.posts.get())
    }

    @Test fun triesStopWhenTheTimeRunsOut() {
        val gate = PostGate()
        val a = waiter("tv-a", "A", client = gate.client, lifetimeMs = 1_500, senderGraceMs = 0)
        val b = waiter("tv-b", "B")
        typedEarly(a, b, "4321")

        val failed = a.await { it is LinkState.Failed } as LinkState.Failed
        assertEquals(LinkFailure.EXPIRED, failed.reason)
        val posts = settled(gate)
        assertEquals(posts, gate.posts.get())
        assertNull(a.group)
    }

    @Test fun aCodeSentAtTheEndOfTheTimeAnsweredNotYetEndsTheLinkAndTheTriesStop() {
        val gate = PostGate()
        val a = waiter("tv-a", "A", client = gate.client, lifetimeMs = 600, senderGraceMs = 0)
        val b = waiter("tv-b", "B")
        gate.holdAt = 1
        a.sees(b)
        b.sees(a)
        a.controller.start(a.peer("tv-b"))
        b.await { it is LinkState.Requested }
        a.await { it is LinkState.EnteringCode }
        a.controller.submitCode("4321")
        assertTrue(gate.held.await(10, java.util.concurrent.TimeUnit.SECONDS))
        // The time runs out while the first send is still out; the other TV then answers "not yet".
        Thread.sleep(900)
        gate.release.countDown()

        val failed = a.await { it is LinkState.Failed } as LinkState.Failed
        assertEquals(LinkFailure.EXPIRED, failed.reason)
        val posts = settled(gate)
        assertEquals(posts, gate.posts.get())
        assertNull(a.group)
    }

    @Test fun notNowWhileWaitingEndsAsDeclinedAndTheTriesStop() {
        val gate = PostGate()
        val a = waiter("tv-a", "A", client = gate.client); val b = waiter("tv-b", "B")
        typedEarly(a, b, "4321")

        b.controller.decline()

        val failed = a.await { it is LinkState.Failed } as LinkState.Failed
        assertEquals(LinkFailure.DECLINED, failed.reason)
        val posts = settled(gate)
        assertEquals(posts, gate.posts.get())
    }

    @Test fun linkingATvWithSync1IsAllowedAtAllFourSites() {
        // Both ends of the ceremony (the asking controller and the answering ceremony) accept a TV from before profiles.
        val a = tv("a", "Living room")
        val b = tv("b", "Bedroom")
        a.sees(b, sync = CastAnnounce.MIN_LINK_SYNC)
        b.sees(a, sync = CastAnnounce.MIN_LINK_SYNC)
        a.controller.start(a.peer("b"))
        val code = b.code()
        a.await { it is LinkState.EnteringCode }
        a.controller.submitCode(code)
        a.await { it is LinkState.Done }
        b.await { it is LinkState.Done }
    }

    @Test fun aTvBelowSync1IsStillTurnedAway() {
        val a = tv("a", "Living room")
        val b = tv("b", "Bedroom")
        a.sees(b, sync = CastAnnounce.MIN_LINK_SYNC - 1)
        b.sees(a)
        a.controller.start(a.peer("b"))
        assertEquals(LinkState.Failed(LinkFailure.OLDER_VERSION), a.await { it is LinkState.Failed })
    }

    @Test fun incomingLinkRequestsAreRefusedInKids() {
        val a = tv("a", "Living room")
        val b = tv("b", "Bedroom")
        a.sees(b)
        b.sees(a)
        b.holds.set(io.github.loopholetv.setup.HoldReasons.Reason.KIDS, true)
        a.controller.start(a.peer("b"))
        assertEquals(LinkState.Failed(LinkFailure.BUSY), a.await { it is LinkState.Failed })
        assertEquals(LinkState.Idle, b.state)
        a.controller.cancel()
    }

    @Test fun kidsPlusOnResumeStillRefusesLink() {
        val a = tv("a", "Living room")
        val b = tv("b", "Bedroom")
        a.sees(b)
        b.sees(a)
        b.holds.set(io.github.loopholetv.setup.HoldReasons.Reason.KIDS, true)
        b.holds.set(io.github.loopholetv.setup.HoldReasons.Reason.PIP, true)
        b.holds.set(io.github.loopholetv.setup.HoldReasons.Reason.PIP, false)
        a.controller.start(a.peer("b"))
        assertEquals(LinkState.Failed(LinkFailure.BUSY), a.await { it is LinkState.Failed })
        a.controller.cancel()
        b.holds.set(io.github.loopholetv.setup.HoldReasons.Reason.KIDS, false)
        a.controller.start(a.peer("b"))
        b.showing()
    }
}
