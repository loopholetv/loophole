package io.github.loopholetv.sync

import androidx.room.withTransaction
import io.github.loopholetv.data.db.AppDatabase
import io.github.loopholetv.data.db.ChannelEntity
import io.github.loopholetv.data.db.MyListEntity
import io.github.loopholetv.data.db.SyncMarkEntity
import io.github.loopholetv.data.db.addPlaylist
import io.github.loopholetv.data.db.addXtreamPlaylist
import io.github.loopholetv.data.db.channel
import io.github.loopholetv.data.db.insertChannels
import io.github.loopholetv.data.db.rowCount
import io.github.loopholetv.data.repo.FavouritesRepository
import io.github.loopholetv.data.vod.TitleKind
import io.github.loopholetv.data.vod.VodLibraryRepository
import io.github.loopholetv.data.vod.VodRepository
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MarkWriterTest {
    private lateinit var db: AppDatabase
    private var wallMs = 1_700_000_000_000L
    private var added = 0L

    private lateinit var writer: MarkWriter
    private lateinit var favourites: FavouritesRepository
    private lateinit var library: VodLibraryRepository

    private fun clock(highest: suspend () -> Long? = { db.syncMarkDao().maxStamp() }) =
        SyncClock({ "tv-a" }, { wallMs }, highest)

    @Before fun setUp() {
        db = io.github.loopholetv.data.db.inMemoryDb()
        wire(clock())
    }

    @After fun tearDown() = db.close()

    private fun wire(c: SyncClock) {
        writer = MarkWriter(db, c)
        favourites = FavouritesRepository(db, writer) { Instant.ofEpochMilli(++added) }
        library = VodLibraryRepository(db, VodRepository(db) { Instant.ofEpochMilli(added) }, writer) { Instant.ofEpochMilli(++added) }
    }

    private suspend fun xtreamChannel(key: String = "a"): ChannelEntity {
        val p = db.addXtreamPlaylist()
        return db.insertChannels(channel(p, key, 1, name = "Channel $key", groupTitle = "News")).getValue(key)
    }

    private suspend fun markOf(c: ChannelEntity): SyncMarkEntity? {
        val p = db.playlistDao().byId(c.playlistId)!!
        return db.syncMarkDao().get(SyncKind.FAVOURITE, syncTag(p)!!, c.key)
    }

    @Test fun newsOfAMarkWaitsForTheTransactionToCommit() = runBlocking {
        val fired = java.util.concurrent.atomic.AtomicInteger()
        val w = MarkWriter(db, clock(), onStamp = { fired.incrementAndGet() })
        val c = xtreamChannel()
        val tag = w.tagOf(c.playlistId)

        db.withTransaction {
            w.stampFavourite(c, tag, present = true)
            kotlinx.coroutines.delay(300)
            assertEquals(0, fired.get())
        }

        awaitTrue(what = "news after the commit") { fired.get() >= 1 }
    }

    @Test fun anInvalidationWhileAStampIsUncommittedDoesNotUseUpTheNews() {
        var committed = 5L
        val fired = java.util.concurrent.atomic.AtomicInteger()
        val announcer = StampAnnouncer(maxLocalSeq = { committed }, fire = { fired.incrementAndGet() })
        announcer.invalidated()
        assertEquals("the first look finds the table as it is", 1, fired.get())

        // Another commit's news arrives while the stamping transaction is still open: the committed table is unchanged.
        announcer.invalidated()
        assertEquals(1, fired.get())
        committed = 6L // the stamping transaction commits
        announcer.invalidated()
        assertEquals(2, fired.get())
        announcer.invalidated()
        assertEquals("a look that finds nothing new says nothing", 2, fired.get())
    }

    @Test fun aTableThatCannotBeReadStillSaysThereIsNews() {
        val fired = java.util.concurrent.atomic.AtomicInteger()
        StampAnnouncer(maxLocalSeq = { throw IllegalStateException("not ready") }, fire = { fired.incrementAndGet() }).invalidated()
        assertEquals(1, fired.get())
    }

    @Test fun otherTVsMarksAreNotNewsOfALocalStamp() = runBlocking {
        val fired = java.util.concurrent.atomic.AtomicInteger()
        MarkWriter(db, clock(), onStamp = { fired.incrementAndGet() })
        db.syncMarkDao().put(markFor("t", "k", node = "tv-other"))
        kotlinx.coroutines.delay(400)
        assertEquals(0, fired.get())
    }

    @Test fun togglingWritesRowAndMarkInOneTransaction() = runTest {
        val c = xtreamChannel()
        wire(clock(highest = { throw IOException("mark insert fails") }))

        assertThrows(IOException::class.java) { kotlinx.coroutines.runBlocking { favourites.toggle(c) } }

        assertEquals("the row went with the failed mark", 0, db.rowCount("favourites"))
        assertEquals(0, db.rowCount("sync_marks"))
    }

    @Test fun togglingOnWritesAPresentMarkWithHints() = runTest {
        val c = xtreamChannel()
        assertTrue(favourites.toggle(c))

        val m = markOf(c)!!
        assertTrue(m.present)
        assertEquals("tv-a", m.stampNode)
        assertEquals("Channel a", m.name)
        assertEquals("News", m.group)
        assertEquals(1, db.rowCount("favourites"))
    }

    @Test fun removeWritesATombstone() = runTest {
        val c = xtreamChannel()
        favourites.toggle(c)
        val present = markOf(c)!!
        assertFalse(favourites.toggle(c))

        val gone = markOf(c)!!
        assertFalse(gone.present)
        assertTrue(gone.stamp > present.stamp)
        assertEquals(0, db.rowCount("favourites"))
        assertEquals(1, db.rowCount("sync_marks"))
    }

    @Test fun marksAreWrittenWhetherOrNotThisTvIsLinked() = runTest {
        // The writer has no notion of a group: every change is marked.
        val c = xtreamChannel()
        favourites.toggle(c)
        assertTrue(markOf(c)!!.present)
        favourites.toggle(c)
        assertFalse(markOf(c)!!.present)
        library.setInMyList(TitleKind.FILM, c.playlistId, "f", true)
        assertEquals(2, db.rowCount("sync_marks"))
    }

    @Test fun leavingAGroupChangingThingsAndRelinkingLeavesConsistentMarks() = runTest {
        val a = xtreamChannel("a")
        val b = db.insertChannels(channel(a.playlistId, "b", 2)).getValue("b")
        favourites.toggle(a)
        favourites.toggle(b)
        // Out of the group: a is removed, b stays, a new favourite c is added.
        val c = db.insertChannels(channel(a.playlistId, "c", 3)).getValue("c")
        favourites.toggle(a)
        favourites.toggle(c)

        writer.backfill() // the re-link

        assertFalse(markOf(a)!!.present)
        assertTrue(markOf(b)!!.present)
        assertTrue(markOf(c)!!.present)
        assertEquals(listOf("b", "c"), db.favouriteDao().refs().first().map { it.key })
    }

    @Test fun playlistWithoutTagWritesNoMark() = runTest {
        // A playlist with no address has no identity.
        val p = db.addPlaylist()
        val c = db.insertChannels(channel(p, "a", 1)).getValue("a")
        favourites.toggle(c)
        library.setInMyList(TitleKind.SHOW, p, "s", true)

        assertEquals(1, db.rowCount("favourites"))
        assertEquals(1, db.rowCount("vod_my_list"))
        assertEquals(0, db.rowCount("sync_marks"))
    }

    @Test fun stampsAreIncreasing() = runTest {
        val c = xtreamChannel()
        val stamps = ArrayList<Long>()
        repeat(4) {
            favourites.toggle(c)
            stamps += markOf(c)!!.stamp
        }
        assertEquals(stamps.sorted().distinct(), stamps)
    }

    @Test fun myListWritesItsOwnKinds() = runTest {
        val p = db.addXtreamPlaylist()
        library.setInMyList(TitleKind.FILM, p, "k", true)
        library.setInMyList(TitleKind.SHOW, p, "k", true)
        library.setInMyList(TitleKind.FILM, p, "k", false)

        val tag = syncTag(db.playlistDao().byId(p)!!)!!
        assertFalse(db.syncMarkDao().get(SyncKind.MY_FILM, tag, "k")!!.present)
        assertTrue(db.syncMarkDao().get(SyncKind.MY_SHOW, tag, "k")!!.present)
    }

    @Test fun backfillStampsFromAddedAt() = runTest {
        val c = xtreamChannel()
        db.favouriteDao().add(io.github.loopholetv.data.db.ChannelRef(c.playlistId, c.key), Instant.ofEpochMilli(3))
        db.vodLibraryDao().add(MyListEntity(TitleKind.FILM, c.playlistId, "film", Instant.ofEpochMilli(7_000_000)))

        writer.backfill()

        val fav = markOf(c)!!
        assertTrue(fav.present)
        assertEquals("the row's added time as wall time", 3L shl 16, fav.stamp)
        assertEquals("tv-a", fav.stampNode)
        val tag = syncTag(db.playlistDao().byId(c.playlistId)!!)!!
        val film = db.syncMarkDao().get(SyncKind.MY_FILM, tag, "film")!!
        assertEquals(7_000_000L shl 16, film.stamp)
        assertTrue(film.present)
    }

    @Test fun backfillWithAnImplausibleAddedTimeUsesTheClock() = runTest {
        val c = xtreamChannel()
        db.favouriteDao().add(io.github.loopholetv.data.db.ChannelRef(c.playlistId, c.key), Instant.ofEpochMilli(Long.MAX_VALUE / 2))

        writer.backfill()

        assertEquals(wallMs shl 16, markOf(c)!!.stamp)
    }

    @Test fun backfillSkipsExistingMarks() = runTest {
        val c = xtreamChannel()
        favourites.toggle(c)
        val before = markOf(c)!!

        writer.backfill()
        writer.backfill()

        assertEquals(before, markOf(c))
        assertEquals(1, db.rowCount("sync_marks"))
    }

    @Test fun backfillSkipsLocalFilePlaylists() = runTest {
        val p = db.addPlaylist()
        val c = db.insertChannels(channel(p, "a", 1)).getValue("a")
        favourites.toggle(c)
        library.setInMyList(TitleKind.FILM, p, "f", true)

        writer.backfill()

        assertEquals(0, db.rowCount("sync_marks"))
    }

    @Test fun aLiveRowWithARemovalByThisTvGetsAFreshPresentMark() = runTest {
        val c = xtreamChannel()
        favourites.toggle(c)
        favourites.toggle(c)
        val removal = markOf(c)!!
        // The row is live again but its mark says removed (a write that never completed).
        db.favouriteDao().add(io.github.loopholetv.data.db.ChannelRef(c.playlistId, c.key), Instant.ofEpochMilli(9))

        writer.backfill()

        val fixed = markOf(c)!!
        assertTrue(fixed.present)
        assertTrue(fixed.stamp > removal.stamp)
    }

    @Test fun aLiveRowWithARemovalByAnotherTvIsLeftAlone() = runTest {
        val c = xtreamChannel()
        val tag = syncTag(db.playlistDao().byId(c.playlistId)!!)!!
        val theirs = SyncMarkEntity(SyncKind.FAVOURITE, tag, c.key, false, 5L shl 16, "tv-b")
        db.syncMarkDao().put(theirs)
        db.favouriteDao().add(io.github.loopholetv.data.db.ChannelRef(c.playlistId, c.key), Instant.ofEpochMilli(9))

        writer.backfill()

        assertEquals(theirs.copy(seq = 1), markOf(c))
    }

    @Test fun aPresentMarkWhoseRowIsAbsentIsNotTombstoned() = runTest {
        val p = db.addXtreamPlaylist()
        val tag = syncTag(db.playlistDao().byId(p)!!)!!
        db.syncMarkDao().put(SyncMarkEntity(SyncKind.FAVOURITE, tag, "gone", true, 5L shl 16, "tv-a"))
        db.syncMarkDao().put(SyncMarkEntity(SyncKind.MY_FILM, "othertagxxxxxxxx", "film", true, 6L shl 16, "tv-b"))

        writer.backfill()

        assertTrue(db.syncMarkDao().get(SyncKind.FAVOURITE, tag, "gone")!!.present)
        assertTrue(db.syncMarkDao().get(SyncKind.MY_FILM, "othertagxxxxxxxx", "film")!!.present)
        assertEquals(2, db.syncMarkDao().count())
    }

    @Test fun backfillWritesNothingWhenNoHintWouldChange() = runTest {
        val c = xtreamChannel()
        val tag = syncTag(db.playlistDao().byId(c.playlistId)!!)!!
        // Hints complete as far as this TV can tell: the row offers no year, so a missing year is not a change.
        db.syncMarkDao().put(SyncMarkEntity(SyncKind.FAVOURITE, tag, c.key, true, 5L shl 16, "tv-b", "Other", "Grp", "gid", 1999))
        db.favouriteDao().add(io.github.loopholetv.data.db.ChannelRef(c.playlistId, c.key), Instant.ofEpochMilli(9))
        val before = markOf(c)!!

        writer.backfill()

        assertEquals(before, markOf(c))
    }

    @Test fun backfillFillsMissingHintsWithoutChangingStampOrArrival() = runTest {
        val c = xtreamChannel()
        val tag = syncTag(db.playlistDao().byId(c.playlistId)!!)!!
        db.syncMarkDao().put(SyncMarkEntity(SyncKind.FAVOURITE, tag, c.key, true, 5L shl 16, "tv-b"))
        db.favouriteDao().add(io.github.loopholetv.data.db.ChannelRef(c.playlistId, c.key), Instant.ofEpochMilli(9))
        val before = markOf(c)!!

        writer.backfill()

        val after = markOf(c)!!
        assertEquals("Channel a", after.name)
        assertEquals("News", after.group)
        assertEquals(before.stamp, after.stamp)
        assertEquals(before.stampNode, after.stampNode)
        assertEquals(before.seq, after.seq)
    }

    @Test fun hiddenAndLockedItemsStillGetHints() = runTest {
        val p = db.addXtreamPlaylist()
        db.vodWriteDao().insertShows(
            listOf(io.github.loopholetv.data.db.ShowEntity(p, "s", "A Show", "Drama", null, null, Instant.EPOCH, 0, year = 2001)),
        )
        // Locked, and its category hidden: browse would not show it, the hints still come from the row.
        db.setupDao().insertShowPrefs(listOf(io.github.loopholetv.data.db.ShowPrefsEntity(p, "s", locked = true)))
        db.setupDao().insertGroupPrefs(listOf(io.github.loopholetv.data.db.GroupPrefsEntity(p, "Drama", hidden = true)))
        library.setInMyList(TitleKind.SHOW, p, "s", true)

        val m = db.syncMarkDao().get(SyncKind.MY_SHOW, syncTag(db.playlistDao().byId(p)!!)!!, "s")!!
        assertEquals("A Show", m.name)
        assertEquals(2001, m.year)
    }

    @Test fun markToStringShowsNothingOfTheItem() = runTest {
        val c = xtreamChannel("secretkey")
        favourites.toggle(c)
        assertFalse(markOf(c)!!.toString().contains("secretkey"))
    }
}
