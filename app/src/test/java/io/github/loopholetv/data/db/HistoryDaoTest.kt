package io.github.loopholetv.data.db

import io.github.loopholetv.data.profile.ProfileId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
class HistoryDaoTest {
    private lateinit var db: AppDatabase
    private lateinit var dao: HistoryDao

    @Before fun setUp() {
        db = inMemoryDb()
        dao = db.historyDao()
    }

    @After fun tearDown() = db.close()

    private val main = ProfileId.MAIN.value
    private val other = "0123456789abcdef"

    private fun at(ms: Long) = Instant.ofEpochMilli(ms)

    private suspend fun rows(): Int = db.rowCount("history")

    @Test fun recordMovesToFrontAndTrimsToKeep() = runTest {
        assertNull(dao.latest(main))
        val p = db.addPlaylist()
        val ch = db.insertChannels(*(1..32).map { channel(p, "k$it", it) }.toTypedArray())
        fun c(n: Int) = ch.getValue("k$n")
        (1..32).forEach { dao.record(main, c(it).ref, at(it.toLong()), keep = 30) }

        assertEquals(30, rows())
        assertEquals((32 downTo 3).toList(), dao.recent(main, 50).first().map { it.number })
        assertEquals(listOf(32, 31), dao.recent(main, 2).first().map { it.number })

        dao.record(main, c(5).ref, at(100), keep = 30)
        assertEquals(30, rows())
        assertEquals(5, dao.recent(main, 50).first().first().number)
        assertEquals(c(5), dao.latest(main))

        dao.record(main, c(1).ref, at(101), keep = 30) // was trimmed: comes back, the oldest (3) goes
        assertEquals(30, rows())
        val recent = dao.recent(main, 50).first().map { it.number }
        assertEquals(listOf(1, 5, 32), recent.take(3))
        assertEquals(4, recent.last())
    }

    @Test fun keepAndLimitMustBePositive() = runTest {
        val p = db.addPlaylist()
        val c = db.insertChannels(channel(p, "k", 1)).getValue("k")
        for (bad in listOf(0, -1)) {
            assertThrows(IllegalArgumentException::class.java) { runBlocking { dao.record(main, c.ref, at(1), keep = bad) } }
            assertThrows(IllegalArgumentException::class.java) { dao.recent(main, bad) }
        }
        assertEquals(0, rows())
    }

    @Test fun latestSkipsVanishedChannel() = runTest {
        M3uPlaylist(db).use { m3u ->
            m3u.add("A", "B")
            dao.record(main, m3u.channel("A").ref, at(1), keep = 30)
            dao.record(main, m3u.channel("B").ref, at(2), keep = 30)
            assertEquals("B", dao.latest(main)?.name)

            m3u.refresh("A")
            assertEquals("A", dao.latest(main)?.name)
            assertEquals(listOf("A"), dao.recent(main, 30).first().map { it.name })

            m3u.refresh("A", "B") // B returns with a new row id; history still finds it
            assertEquals("B", dao.latest(main)?.name)
        }
    }

    private suspend fun rowsOf(profile: String): Int = withContext(Dispatchers.IO) {
        db.query("SELECT COUNT(*) FROM history WHERE profileId = '$profile'", null).use { it.moveToFirst(); it.getInt(0) }
    }

    @Test fun historyTrimLeavesOtherProfilesAlone() = runTest {
        val p = db.addPlaylist()
        val ch = db.insertChannels(*(1..35).map { channel(p, "k$it", it) }.toTypedArray())
        (1..35).forEach { dao.record(main, ch.getValue("k$it").ref, at(it.toLong()), keep = 30) }
        (1..5).forEach { dao.record(other, ch.getValue("k$it").ref, at(100L + it), keep = 30) }
        // A trim after the other profile's writes still leaves it its five.
        dao.record(main, ch.getValue("k1").ref, at(200), keep = 30)

        assertEquals(30, rowsOf(main))
        assertEquals(5, rowsOf(other))
    }

    @Test fun recentAndLatestArePerProfile() = runTest {
        val p = db.addPlaylist()
        val ch = db.insertChannels(channel(p, "a", 1), channel(p, "b", 2), channel(p, "c", 3))
        dao.record(main, ch.getValue("a").ref, at(1), keep = 30)
        dao.record(main, ch.getValue("b").ref, at(2), keep = 30)
        dao.record(other, ch.getValue("c").ref, at(3), keep = 30)

        assertEquals(listOf("b", "a"), dao.recent(main, 10).first().map { it.key })
        assertEquals(listOf("c"), dao.recent(other, 10).first().map { it.key })
        assertEquals("b", dao.latest(main)?.key)
        assertEquals("c", dao.latest(other)?.key)
        assertNull(dao.latest("fedcba9876543210"))
    }

    @Test fun recordMovesToFrontPerProfile() = runTest {
        val p = db.addPlaylist()
        val ch = db.insertChannels(channel(p, "a", 1), channel(p, "b", 2))
        dao.record(main, ch.getValue("a").ref, at(1), keep = 30)
        dao.record(main, ch.getValue("b").ref, at(2), keep = 30)
        dao.record(other, ch.getValue("a").ref, at(3), keep = 30)
        dao.record(other, ch.getValue("b").ref, at(4), keep = 30)

        dao.record(main, ch.getValue("a").ref, at(5), keep = 30)
        assertEquals(listOf("a", "b"), dao.recent(main, 10).first().map { it.key })
        assertEquals("the other profile's order is unchanged", listOf("b", "a"), dao.recent(other, 10).first().map { it.key })
        assertEquals(4, rows())
    }
}
