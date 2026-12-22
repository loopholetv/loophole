package io.github.loopholetv.data.db

import io.github.loopholetv.data.profile.ProfileId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
class FavouriteDaoTest {
    private lateinit var db: AppDatabase
    private lateinit var dao: FavouriteDao
    private lateinit var ch: Map<String, ChannelEntity>
    private var t = 0L
    private val main = ProfileId.MAIN.value
    private val other = "0123456789abcdef"

    @Before fun setUp() = runTest {
        db = inMemoryDb()
        dao = db.favouriteDao()
        val p = db.addPlaylist()
        ch = db.insertChannels(*listOf("a", "b", "c", "d", "e", "f").mapIndexed { i, k -> channel(p, k, i + 1) }.toTypedArray())
    }

    @After fun tearDown() = db.close()

    private suspend fun fav(vararg keys: String) = keys.forEach { dao.add(main, c(it).ref, Instant.ofEpochMilli(++t)) }
    private suspend fun listed() = dao.channels(main).loadAll().map { it.key }
    private fun c(key: String) = ch.getValue(key)

    @Test fun newFavouritesAppendInOrderAdded() = runTest {
        fav("c", "a", "b")
        assertEquals(listOf("c", "a", "b"), listed())
        fav("c") // already present: ignored, keeps its place
        assertEquals(listOf("c", "a", "b"), listed())
        assertEquals(3, dao.count(main).first())
        assertEquals(listOf("c", "a", "b").map { c(it).ref }, dao.refs(main).first())
        assertTrue(dao.contains(main, c("a").playlistId, "a"))
        assertFalse(dao.contains(main, c("d").playlistId, "d"))
        dao.remove(main, c("a").playlistId, "a")
        assertEquals(listOf("c", "b"), listed())
        fav("a") // re-added: goes to the end
        assertEquals(listOf("c", "b", "a"), listed())
    }

    @Test fun moveSwapsWithVisibleNeighbourAndStopsAtEnds() = runTest {
        fav("a", "b", "c")
        assertTrue(dao.move(main, c("b").ref, -1))
        assertEquals(listOf("b", "a", "c"), listed())
        assertFalse(dao.move(main, c("b").ref, -1))
        assertFalse(dao.move(main, c("c").ref, +1))
        assertTrue(dao.move(main, c("a").ref, +1))
        assertEquals(listOf("b", "c", "a"), listed())
        assertFalse("not a favourite", dao.move(main, c("d").ref, -1))
    }

    @Test fun moveSkipsHiddenFavourites() = runTest {
        fav("a")
        dao.add(main, ChannelRef(c("a").playlistId, "x"), Instant.ofEpochMilli(++t)) // its channel is absent
        fav("c")
        assertEquals(2, dao.count(main).first())
        assertTrue(dao.move(main, c("c").ref, -1))
        assertEquals(listOf("c", "a"), listed())
        assertFalse(dao.move(main, c("c").ref, -1))
        assertEquals(3, dao.refs(main).first().size)
    }

    @Test fun favouriteNeighbourWrapsAndAroundCentres() = runTest {
        assertNull("no favourites", dao.neighbour(main, c("a"), +1))
        assertEquals(listOf(c("a")), dao.around(main, c("a"), 2))

        fav("a", "c", "e")
        assertEquals(c("c"), dao.neighbour(main, c("a"), +1))
        assertEquals(c("a"), dao.neighbour(main, c("e"), +1))
        assertEquals(c("e"), dao.neighbour(main, c("a"), -1))
        assertEquals(c("a"), dao.neighbour(main, c("c"), -1))
        // current not a favourite → first / last
        assertEquals(c("a"), dao.neighbour(main, c("d"), +1))
        assertEquals(c("e"), dao.neighbour(main, c("d"), -1))

        fav("b", "d") // order a, c, e, b, d
        assertEquals(listOf("c", "e", "b"), dao.around(main, c("e"), 1).map { it.key })
        assertEquals(listOf("a", "c", "e"), dao.around(main, c("a"), 2).map { it.key })
        assertEquals(listOf("e", "b", "d"), dao.around(main, c("d"), 2).map { it.key })
        assertEquals(listOf("f", "a", "c"), dao.around(main, c("f"), 2).map { it.key })
        assertEquals(listOf("e"), dao.around(main, c("e"), 0).map { it.key })
        assertThrows(IllegalArgumentException::class.java) { runBlocking { dao.around(main, c("e"), -1) } }
    }

    private suspend fun favFor(profile: String, vararg keys: String) =
        keys.forEach { dao.add(profile, c(it).ref, Instant.ofEpochMilli(++t)) }

    private suspend fun listedFor(profile: String) = dao.channels(profile).loadAll().map { it.key }

    @Test fun favouritesOrderAndMoveArePerProfile() = runTest {
        favFor(main, "a", "b", "c")
        favFor(other, "c", "b")
        assertEquals(listOf("a", "b", "c"), listedFor(main))
        assertEquals(listOf("c", "b"), listedFor(other))

        assertTrue(dao.move(other, c("b").ref, -1))
        assertEquals(listOf("b", "c"), listedFor(other))
        assertEquals("main is untouched", listOf("a", "b", "c"), listedFor(main))
        assertFalse("a has no place in the other profile", dao.move(other, c("a").ref, +1))
    }

    @Test fun insertLastReallyInsertsForTwoProfilesOnTheSameChannel() = runTest {
        favFor(main, "a", "b")
        favFor(other, "a")
        assertEquals(3, db.rowCount("favourites"))
        assertTrue(dao.contains(main, c("a").playlistId, "a"))
        assertTrue(dao.contains(other, c("a").playlistId, "a"))
        // The other profile's first favourite starts at 1: its position is the maximum of its own rows.
        favFor(other, "b")
        assertEquals(listOf("a", "b"), listedFor(other))
    }

    @Test fun countAndChannelsSeeOnlyTheirProfile() = runTest {
        favFor(main, "a", "b", "c")
        favFor(other, "d")
        assertEquals(3, dao.count(main).first())
        assertEquals(1, dao.count(other).first())
        assertEquals(listOf("d"), listedFor(other))
        assertEquals(listOf(c("d").ref), dao.refs(other).first())
        assertEquals(emptyList<ChannelRef>(), dao.refs("fedcba9876543210").first())
    }

    @Test fun neighbourAndAroundWrapWithinTheProfile() = runTest {
        favFor(main, "a", "c", "e")
        favFor(other, "b", "d")
        assertEquals(c("c"), dao.neighbour(main, c("a"), +1))
        assertEquals(c("d"), dao.neighbour(other, c("b"), +1))
        assertEquals(c("b"), dao.neighbour(other, c("d"), +1))
        assertEquals(c("b"), dao.neighbour(other, c("a"), +1))
        assertEquals(listOf("b", "d"), dao.around(other, c("b"), 3).map { it.key })
        assertNull(dao.neighbour("fedcba9876543210", c("a"), +1))
    }

    @Test fun removeAffectsOnlyThatProfile() = runTest {
        favFor(main, "a", "b")
        favFor(other, "a", "b")
        dao.remove(other, c("a").playlistId, "a")
        assertEquals(listOf("a", "b"), listedFor(main))
        assertEquals(listOf("b"), listedFor(other))
    }

    @Test fun profilesHoldingListsEveryProfileWithTheRow() = runTest {
        favFor(main, "a", "b")
        favFor(other, "a")
        val playlist = c("a").playlistId
        assertEquals(listOf(main, other).sorted(), dao.profilesHolding(playlist, "a"))
        assertEquals(listOf(main), dao.profilesHolding(playlist, "b"))
        assertEquals(emptyList<String>(), dao.profilesHolding(playlist, "c"))
    }
}
