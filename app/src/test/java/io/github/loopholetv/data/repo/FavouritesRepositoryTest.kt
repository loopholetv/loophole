package io.github.loopholetv.data.repo

import io.github.loopholetv.data.db.AppDatabase
import io.github.loopholetv.data.db.M3uPlaylist
import io.github.loopholetv.data.db.inMemoryDb
import io.github.loopholetv.data.db.loadAll
import io.github.loopholetv.data.db.ref
import io.github.loopholetv.data.db.rowCount
import io.github.loopholetv.data.profile.ProfileId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
class FavouritesRepositoryTest {
    private lateinit var db: AppDatabase
    private lateinit var m3u: M3uPlaylist
    private lateinit var favourites: FavouritesRepository
    private lateinit var history: HistoryRepository
    private var t = 0L

    @Before fun setUp() {
        db = inMemoryDb()
        m3u = M3uPlaylist(db)
        favourites = FavouritesRepository(db) { Instant.ofEpochMilli(++t) }
        history = HistoryRepository(db) { Instant.ofEpochMilli(++t) }
    }

    @After fun tearDown() {
        m3u.close()
        db.close()
    }

    private suspend fun listed() = db.favouriteDao().channels("main").loadAll().map { it.name }

    private suspend fun rows(table: String): Int = db.rowCount(table)

    @Test fun favouriteSurvivesRefreshAndReturnsWhenChannelReappears() = runTest {
        m3u.add("A", "B", "C")
        for (name in listOf("A", "B", "C")) assertTrue(favourites.toggle(ProfileId.MAIN, m3u.channel(name)))
        val oldB = m3u.channel("B")

        m3u.refresh("A", "C")
        assertEquals(2, favourites.count(ProfileId.MAIN).first())
        assertTrue(oldB.ref in favourites.refs(ProfileId.MAIN).first())
        assertEquals(listOf("A", "C"), listed())

        m3u.refresh("A", "B", "C")
        val newB = m3u.channel("B")
        assertNotEquals("B came back as a new row", oldB.id, newB.id)
        assertEquals(3, favourites.count(ProfileId.MAIN).first())
        assertEquals(listOf("A", "B", "C"), listed())
        assertTrue(favourites.isFavourite(ProfileId.MAIN, newB))
    }

    @Test fun favouriteKeepsRowIdAcrossRefreshWhenKeyStays() = runTest {
        m3u.add("A", "B")
        val a = m3u.channel("A")
        favourites.toggle(ProfileId.MAIN, a)
        m3u.refresh("B", "A") // reordered
        assertEquals(a.id, m3u.channel("A").id)
        assertEquals(listOf("A"), listed())
    }

    @Test fun deletingPlaylistRemovesFavouritesAndHistory() = runTest {
        m3u.add("A", "B")
        favourites.toggle(ProfileId.MAIN, m3u.channel("A"))
        history.record(ProfileId.MAIN, m3u.channel("B"))
        assertEquals("B", history.latest(ProfileId.MAIN)?.name)

        m3u.repo.delete(m3u.id)
        assertEquals(emptySet<Any>(), favourites.refs(ProfileId.MAIN).first())
        assertEquals(0, favourites.count(ProfileId.MAIN).first())
        assertEquals(emptyList<Any>(), history.recent(ProfileId.MAIN).first())
        assertEquals(0, rows("favourites"))
        assertEquals(0, rows("history"))
    }

    @Test fun toggleTwiceRemoves() = runTest {
        m3u.add("A")
        val a = m3u.channel("A")
        assertFalse(favourites.isFavourite(ProfileId.MAIN, a))
        assertTrue(favourites.toggle(ProfileId.MAIN, a))
        assertTrue(favourites.isFavourite(ProfileId.MAIN, a))
        assertEquals(1, favourites.count(ProfileId.MAIN).first())
        assertFalse(favourites.toggle(ProfileId.MAIN, a))
        assertFalse(favourites.isFavourite(ProfileId.MAIN, a))
        assertEquals(0, favourites.count(ProfileId.MAIN).first())
    }

    @Test fun repositoryMoveReordersFavourites() = runTest {
        m3u.add("A", "B")
        favourites.toggle(ProfileId.MAIN, m3u.channel("A"))
        favourites.toggle(ProfileId.MAIN, m3u.channel("B"))
        assertTrue(favourites.move(ProfileId.MAIN, m3u.channel("B"), -1))
        assertEquals(listOf("B", "A"), listed())
        assertFalse(favourites.move(ProfileId.MAIN, m3u.channel("B"), -1))
    }

    @Test fun historyRecordsNewestFirstWithClock() = runTest {
        m3u.add("A", "B")
        history.record(ProfileId.MAIN, m3u.channel("A"))
        history.record(ProfileId.MAIN, m3u.channel("B"))
        history.record(ProfileId.MAIN, m3u.channel("A"))
        assertEquals(listOf("A", "B"), history.recent(ProfileId.MAIN).first().map { it.name })
        assertEquals(30, HISTORY_SIZE)
        assertEquals(2, rows("history"))
    }

    private fun stamping(): FavouritesRepository {
        val clock = io.github.loopholetv.sync.SyncClock({ "tv-a" }, { 1_700_000_000_000L }, { db.syncMarkDao().maxStamp() })
        return FavouritesRepository(db, io.github.loopholetv.sync.MarkWriter(db, clock)) { Instant.ofEpochMilli(++t) }
    }

    private suspend fun markOf(key: String, profile: String = "main") = db.syncMarkDao().get(
        io.github.loopholetv.sync.MarkKey(
            io.github.loopholetv.sync.SyncKind.FAVOURITE,
            profile,
            io.github.loopholetv.sync.syncTag(db.playlistDao().byId(m3u.id)!!)!!,
            m3u.channel(key).key,
        ),
    )

    @Test fun addThenRemoveLeavesATombstone() = runTest {
        m3u.add("A")
        val repo = stamping()
        assertTrue(repo.toggle(ProfileId.MAIN, m3u.channel("A")))
        val present = markOf("A")!!
        assertTrue(present.present)

        assertFalse(repo.toggle(ProfileId.MAIN, m3u.channel("A")))
        val gone = markOf("A")!!
        assertFalse(gone.present)
        assertTrue(gone.stamp > present.stamp)
        assertEquals(0, rows("favourites"))
    }

    @Test fun anUnlinkedTvMarksToo() = runTest {
        m3u.add("A", "B")
        val repo = stamping()
        repo.toggle(ProfileId.MAIN, m3u.channel("A"))
        repo.toggle(ProfileId.MAIN, m3u.channel("B"))
        repo.toggle(ProfileId.MAIN, m3u.channel("A"))

        assertEquals(listOf("B"), listed())
        assertFalse(markOf("A")!!.present)
        assertTrue(markOf("B")!!.present)
    }

    private val other = ProfileId.parse("0123456789abcdef")!!

    @Test fun repositoriesTakeTheProfileGiven() = runTest {
        m3u.add("A", "B")
        favourites.toggle(ProfileId.MAIN, m3u.channel("A"))
        favourites.toggle(other, m3u.channel("A"))
        favourites.toggle(other, m3u.channel("B"))

        assertTrue(favourites.isFavourite(ProfileId.MAIN, m3u.channel("A")))
        assertFalse(favourites.isFavourite(ProfileId.MAIN, m3u.channel("B")))
        assertEquals(1, favourites.count(ProfileId.MAIN).first())
        assertEquals(2, favourites.count(other).first())
        assertTrue(favourites.move(other, m3u.channel("B"), -1))
        assertEquals(listOf("B", "A"), db.favouriteDao().channels(other.value).loadAll().map { it.name })
        assertEquals(listOf("A"), listed())

        history.record(other, m3u.channel("B"))
        assertEquals(listOf("B"), history.recent(other).first().map { it.name })
        assertEquals(emptyList<String>(), history.recent(ProfileId.MAIN).first().map { it.name })
        assertEquals("B", history.latest(other)?.name)
        assertEquals(null, history.latest(ProfileId.MAIN))
    }

    @Test fun aWriteForAnotherProfileStampsTheMarkUnderThatProfileOnly() = runTest {
        m3u.add("A", "B")
        val repo = stamping()
        repo.toggle(other, m3u.channel("A"))
        assertEquals("the original profile has no mark for it", null, markOf("A"))
        assertTrue(markOf("A", other.value)!!.present)

        repo.toggle(ProfileId.MAIN, m3u.channel("B"))
        assertTrue(markOf("B")!!.present)
        assertEquals(listOf("A"), db.favouriteDao().channels(other.value).loadAll().map { it.name })
    }
}
