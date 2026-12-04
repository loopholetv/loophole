package io.github.loopholetv.link

import io.github.loopholetv.cast.PeerTable
import io.github.loopholetv.cast.net.LocalHttpServer
import io.github.loopholetv.sync.RecordingCaller
import io.github.loopholetv.sync.SyncTestTv
import io.github.loopholetv.sync.SyncWire
import io.github.loopholetv.sync.awaitTrue
import io.github.loopholetv.sync.markFor
import io.github.loopholetv.sync.testGroup
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LinkUnlinkTest {
    private class MemoryStore(initial: LinkGroup?) : LinkGroupStore {
        private val state = MutableStateFlow(initial)
        val saves = mutableListOf<LinkGroup?>()
        override val group: StateFlow<LinkGroup?> get() = state
        override val loaded: StateFlow<Boolean> = MutableStateFlow(true)
        override suspend fun load(): LinkGroup? = state.value
        override suspend fun save(group: LinkGroup?) {
            saves += group
            state.value = group
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val http = OkHttpClient()
    private val tvs = mutableListOf<SyncTestTv>()

    @After fun tearDown() {
        tvs.forEach { it.close() }
        scope.cancel()
        http.dispatcher.executorService.shutdown()
        http.connectionPool.evictAll()
    }

    private fun tv(id: String, heldGroup: () -> LinkGroup? = { testGroup }) = SyncTestTv(id, heldGroup = heldGroup).also { tvs += it }

    private fun controller(store: LinkGroupStore) = LinkController(
        scope = scope, server = LocalHttpServer(scope), table = PeerTable("tv-a", { 0L }), http = http, store = store,
        selfId = { "tv-a" }, selfName = { "A" }, clock = { 0L },
    )

    private val house = LinkGroup(testGroup.id, testGroup.key, listOf(LinkedTv("tv-b", "Bedroom", 1)))

    @Test fun unlinkForgetsOnlyTheGroup() = runBlocking {
        val a = tv("tv-a")
        val pa = a.playlist()
        a.channels(pa, "c1", "c2")
        a.favourite(pa, "c1")
        a.db.syncMarkDao().put(markFor("t", "k"))
        val store = MemoryStore(house)
        val marksBefore = a.table()
        val favouritesBefore = a.favouriteKeys()
        val playlistsBefore = a.db.setupDao().playlists().map { it.id }

        controller(store).unlink()

        assertNull(store.group.value)
        assertEquals(listOf<LinkGroup?>(null), store.saves)
        assertTrue(store.loaded.value)
        assertEquals(favouritesBefore, a.favouriteKeys())
        assertEquals(marksBefore, a.table())
        assertEquals(playlistsBefore, a.db.setupDao().playlists().map { it.id })
        assertEquals(setOf("c1"), a.favouriteKeys())
    }

    @Test fun unlinkingATvWithoutAGroupChangesNothing() = runBlocking {
        val store = MemoryStore(null)
        controller(store).unlink()
        assertNull(store.group.value)
    }

    @Test fun afterUnlinkNoSyncTrafficIsSent() = runBlocking {
        val a = tv("tv-a"); val b = tv("tv-b")
        val pa = a.playlist(); val pb = b.playlist()
        a.channels(pa, "c1", "c2"); b.channels(pb, "c1", "c2")
        val store = MemoryStore(house)
        val counting = RecordingCaller(a.caller)
        val peers = MutableStateFlow(listOf(b.peer(lastSeen = 1)))
        val svc = a.service(peers, held = store.group, via = counting)
        svc.start()
        try {
            awaitTrue(what = "first exchange") { counting.count("/l/sync/exchange") >= 1 }
            kotlinx.coroutines.withTimeout(10_000) { svc.status().first { l -> l.any { it.state == io.github.loopholetv.sync.LinkedTvState.IN_STEP } } }

            controller(store).unlink()
            // The service has seen the group go: from here on it holds no TV to talk to.
            kotlinx.coroutines.withTimeout(10_000) { svc.status().first { it.isEmpty() } }
            counting.calls.clear()
            a.favourite(pa, "c2")
            a.signal.fire()
            peers.value = listOf(b.peer(lastSeen = 2))
            // Wait for the service's own reaction to the stamp (its debounce is 20 ms) to have come and gone.
            delay(200)

            assertEquals(0, counting.calls.size)
            assertTrue(b.favouriteKeys().isEmpty())
        } finally {
            svc.stop()
        }
    }

    @Test fun unlinkedTvAnswers410ToOthers() = runBlocking {
        val store = MemoryStore(testGroup)
        val a = tv("tv-a")
        val b = tv("tv-b", heldGroup = { store.group.value })
        val body = SyncWire.encode(1, 0, emptyList())
        assertEquals(200, a.caller.call(b.peer(), "/l/sync/exchange", body)?.code)

        val onB = LinkController(
            scope = scope, server = LocalHttpServer(scope), table = PeerTable("tv-b", { 0L }), http = http, store = store,
            selfId = { "tv-b" }, selfName = { "B" }, clock = { 0L },
        )
        onB.unlink()

        assertEquals(410, a.caller.call(b.peer(), "/l/sync/exchange", body)?.code)
        assertEquals(410, a.caller.call(b.peer(), "/l/sync/push", body)?.code)
    }
}
