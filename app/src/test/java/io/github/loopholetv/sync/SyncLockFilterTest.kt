package io.github.loopholetv.sync

import io.github.loopholetv.data.db.ChannelPrefsEntity
import io.github.loopholetv.data.db.FilmEntity
import io.github.loopholetv.data.db.GroupPrefsEntity
import io.github.loopholetv.data.db.ShowEntity
import io.github.loopholetv.data.db.ShowPrefsEntity
import io.github.loopholetv.data.db.SyncMarkEntity
import io.github.loopholetv.data.db.loadAll
import io.github.loopholetv.data.repo.ChannelOverlay
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SyncLockFilterTest {
    private val tvs = mutableListOf<SyncTestTv>()
    private lateinit var tv: SyncTestTv
    private var playlist = 0L
    private lateinit var tag: String

    @Before fun setUp(): Unit = runBlocking {
        tv = SyncTestTv("tv-b").also { tvs += it }
        playlist = tv.playlist()
        tag = tv.tag(playlist)
        tv.channels(playlist, "c1", "c2")
        tv.db.vodWriteDao().upsertFilms(
            listOf(
                FilmEntity(playlist, "f1", "Dune", "C", null, "http://s.test/f1", null, null, null, 0, Instant.EPOCH, providerYear = 2021),
                FilmEntity(playlist, "f2", "Heat", "Open", null, "http://s.test/f2", null, null, null, 1, Instant.EPOCH, providerYear = 1995),
            ),
        )
        tv.db.vodWriteDao().insertShows(
            listOf(
                ShowEntity(playlist, "s1", "The Show", "G", null, null, Instant.EPOCH, 0),
                ShowEntity(playlist, "s2", "Other Show", "G2", null, null, Instant.EPOCH, 0),
            ),
        )
    }

    @After fun tearDown() = tvs.forEach { it.close() }

    private suspend fun send(vararg marks: SyncMarkEntity): List<SyncMarkEntity> =
        tv.filter.sendable(marks.toList(), ResolutionIndex.load(tv.db))

    private suspend fun lockChannel(key: String) {
        tv.db.channelPrefsDao().upsert(ChannelPrefsEntity(playlist, key, locked = true))
        ChannelOverlay(tv.db).applyChannel(playlist, key)
    }

    private fun fav(key: String, present: Boolean = true, name: String? = null, node: String = "tv-a") =
        mark(SyncKind.FAVOURITE, tag, key, present, name = name, node = node)

    @Test fun lockedChannelIsNeverSent() = runBlocking {
        lockChannel("c1")
        assertEquals(listOf("c2"), send(fav("c1"), fav("c2")).map { it.itemKey })
    }

    @Test fun channelInLockedGroupIsNeverSent() = runBlocking {
        tv.db.groupPrefsDao().upsert(GroupPrefsEntity(playlist, "G", locked = true))
        assertTrue(send(fav("c1"), fav("c2")).isEmpty())
    }

    @Test fun lockedFilmAndShowAreNeverSent() = runBlocking {
        tv.db.channelPrefsDao().upsert(ChannelPrefsEntity(playlist, "f1", locked = true))
        tv.db.lockDao().upsertShowPrefs(ShowPrefsEntity(playlist, "s1", locked = true))
        val sent = send(
            mark(SyncKind.MY_FILM, tag, "f1"), mark(SyncKind.MY_FILM, tag, "f2"),
            mark(SyncKind.MY_SHOW, tag, "s1"), mark(SyncKind.MY_SHOW, tag, "s2"),
        )
        assertEquals(listOf("f2", "s2"), sent.map { it.itemKey })
    }

    @Test fun lockedCategoryItemIsNeverSent() = runBlocking {
        tv.db.groupPrefsDao().upsert(GroupPrefsEntity(playlist, "C", locked = true))
        tv.db.groupPrefsDao().upsert(GroupPrefsEntity(playlist, "G2", locked = true))
        val sent = send(
            mark(SyncKind.MY_FILM, tag, "f1"), mark(SyncKind.MY_FILM, tag, "f2"),
            mark(SyncKind.MY_SHOW, tag, "s1"), mark(SyncKind.MY_SHOW, tag, "s2"),
        )
        assertEquals(listOf("f2", "s1"), sent.map { it.itemKey })
    }

    @Test fun lockedRemovalIsNeverSent() = runBlocking {
        lockChannel("c1")
        assertTrue(send(fav("c1", present = false)).isEmpty())
        // Found by name on another TV's key: still the locked channel here.
        assertTrue(send(mark(tag = "someone-elses-tag", key = "zz", present = false, name = "Channel c1")).isEmpty())
    }

    @Test fun relayedMarkForLockedItemIsWithheld() = runBlocking {
        val c = SyncTestTv("tv-c").also { tvs += it }
        val pc = c.playlist(); c.channels(pc, "c1", "c2")
        lockChannel("c1")
        // TV A stamped both marks; this TV received them and now meets C.
        tv.applier.apply(listOf(fav("c1"), fav("c2")))
        assertEquals(setOf("c1", "c2"), tv.favouriteKeys())

        assertEquals(SyncOutcome.DONE, c.service().reconcile(tv.peer()))

        assertEquals(setOf("c2"), c.favouriteKeys())
        assertNull(c.db.syncMarkDao().get(MarkKey(SyncKind.FAVOURITE, "main", tag, "c1")))
        // And the other way: this TV pushing to C holds the locked mark back too.
        assertEquals(SyncOutcome.DONE, tv.service().reconcile(c.peer()))
        assertNull(c.db.syncMarkDao().get(MarkKey(SyncKind.FAVOURITE, "main", tag, "c1")))
    }

    @Test fun unlockedTvStillWithholds() = runBlocking {
        lockChannel("c1")
        tv.db.lockDao().setUnlocked(true)
        assertTrue(send(fav("c1")).isEmpty())
        assertEquals(listOf("c2"), send(fav("c1"), fav("c2")).map { it.itemKey })
    }

    @Test fun lockingAfterSharingDoesNotRetract() = runBlocking {
        val other = SyncTestTv("tv-a").also { tvs += it }
        val po = other.playlist(); other.channels(po, "c1", "c2")
        tv.favourite(playlist, "c1")
        assertEquals(SyncOutcome.DONE, tv.service().reconcile(other.peer()))
        assertEquals(setOf("c1"), other.favouriteKeys())
        val before = tv.db.syncMarkDao().maxSeq()

        lockChannel("c1")

        // Nothing new is stamped or sent: the other TV keeps what it has.
        assertEquals(before, tv.db.syncMarkDao().maxSeq())
        assertEquals(emptyList<SyncMarkEntity>(), tv.db.syncMarkDao().above(before ?: 0L, 10))
        assertEquals(setOf("c1"), other.favouriteKeys())
        assertTrue(tv.db.syncMarkDao().get(MarkKey(SyncKind.FAVOURITE, "main", tag, "c1"))!!.present)
    }

    @Test fun unresolvedMarkIsSent() = runBlocking {
        lockChannel("c1")
        val sent = send(fav("nowhere"), mark(SyncKind.MY_FILM, "foreign", "x", name = "Unknown Film"))
        assertEquals(2, sent.size)
    }

    @Test fun incomingMarkForLockedLocalItemIsAppliedButHidden() = runBlocking {
        lockChannel("c1")
        tv.applier.apply(listOf(fav("c1")))
        assertEquals(setOf("c1"), tv.favouriteKeys())
        assertTrue(tv.db.favouriteDao().channels("main").loadAll().isEmpty())
    }

    @Test fun cursorAdvancesOverWithheldMarks() = runBlocking {
        lockChannel("c1")
        for (i in 0 until 3) tv.db.syncMarkDao().put(fav("c1", name = "n$i").copy(itemKey = "c1", stamp = stampAt(1_699_000_000_000L + i)))
        tv.db.syncMarkDao().put(fav("c2"))
        val page = tv.exchange.outgoing(0)
        assertEquals(listOf("c2"), page.marks.map { it.itemKey })
        assertEquals(tv.db.syncMarkDao().maxSeq(), page.cursor)
    }
}
