package io.github.loopholetv.link

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EnteringGroupStoreTest {
    private class MemoryStore(initial: LinkGroup?) : LinkGroupStore {
        val events = mutableListOf<String>()
        private val state = MutableStateFlow(initial)
        override val group: StateFlow<LinkGroup?> get() = state
        override val loaded: StateFlow<Boolean> = MutableStateFlow(true)
        override suspend fun load(): LinkGroup? = state.value
        override suspend fun save(group: LinkGroup?) {
            events += "save"
            state.value = group
        }
    }

    private fun group(id: String, tvs: Int = 0) = LinkGroup(id, ByteArray(32), List(tvs) { LinkedTv("t$it", "T$it", 0) })

    private fun wrap(inner: MemoryStore, fail: Boolean = false, failures: MutableList<Exception> = mutableListOf()) =
        EnteringGroupStore(inner, beforeEntering = {
            inner.events += "enter"
            if (fail) throw IllegalStateException("boom")
        }, onFailure = { failures += it })

    @Test fun creatingOrJoiningAGroupPreparesFirst() = runBlocking {
        val inner = MemoryStore(null)
        val store = wrap(inner)
        store.save(group("g1"))
        assertEquals(listOf("enter", "save"), inner.events)
        // Switching to another group prepares again.
        store.save(group("g2"))
        assertEquals(listOf("enter", "save", "enter", "save"), inner.events)
    }

    @Test fun sameGroupAndLeavingPrepareNothing() = runBlocking {
        val inner = MemoryStore(group("g1"))
        val store = wrap(inner)
        store.save(group("g1", tvs = 2))
        store.save(null)
        assertEquals(listOf("save", "save"), inner.events)
        assertNull(store.group.value)
    }

    @Test fun aFailingStepStillStoresTheGroup() = runBlocking {
        val inner = MemoryStore(null)
        val failures = mutableListOf<Exception>()
        wrap(inner, fail = true, failures = failures).save(group("g1"))
        assertEquals(listOf("enter", "save"), inner.events)
        assertEquals(1, failures.size)
    }
}
