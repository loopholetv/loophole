package io.github.loopholetv.data.db

import io.github.loopholetv.data.vod.TitleKind
import io.github.loopholetv.data.vod.VodKind
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Instant

/** Maintenance that rewrites keys or removes rows acts on the rows of every profile, not only the active one. */
@RunWith(RobolectricTestRunner::class)
class MaintenanceAcrossProfilesTest {
    private lateinit var db: AppDatabase
    private var p = 0L
    private val profiles = listOf("main", "0123456789abcdef")

    private fun at(ms: Long) = Instant.ofEpochMilli(ms)

    @Before fun setUp() = runTest {
        db = inMemoryDb()
        p = db.addPlaylist()
    }

    @After fun tearDown() = db.close()

    @Test fun keyCarryOverMovesTheRowsOfEveryProfile() = runTest {
        val ch = db.insertChannels(channel(p, "old", 1)).getValue("old")
        for (id in profiles) {
            db.favouriteDao().add(id, ch.ref, at(1))
            db.historyDao().record(id, ch.ref, at(2), keep = 30)
            db.vodProgressDao().upsert(VodProgressEntity(id, VodKind.MOVIE, p, "old", 5_000, null, false, at(3)))
            db.vodLibraryDao().add(MyListEntity(id, TitleKind.FILM, p, "old", at(4)))
            db.vodLibraryDao().dismiss(ContinueDismissalEntity(id, TitleKind.FILM, p, "old", at(5)))
        }

        db.maintenanceDao().rekey(p, "old", "new")
        db.vodProgressDao().rekey(VodKind.MOVIE, p, "old", "new")
        db.vodLibraryDao().rekeyFilm(p, "old", "new")

        for (id in profiles) {
            assertEquals(id, listOf(ChannelRef(p, "new")), db.favouriteDao().refs(id).first())
            assertEquals(id, 1, db.countWhere("history", "profileId = '$id' AND channelKey = 'new'"))
            assertEquals(id, 5_000L, db.vodProgressDao().get(id, VodKind.MOVIE, p, "new")!!.positionMs)
            assertNull(id, db.vodProgressDao().get(id, VodKind.MOVIE, p, "old"))
            assertEquals(id, listOf(KeyRef(p, "new")), db.vodLibraryDao().observeListKeys(id, TitleKind.FILM).first())
            assertEquals(id, at(5), db.vodLibraryDao().dismissedAt(id, TitleKind.FILM, p, "new"))
        }
    }

    @Test fun orphanCleanUpActsOnEveryProfile() = runTest {
        for (id in profiles) {
            db.vodProgressDao().upsert(VodProgressEntity(id, VodKind.MOVIE, p, "gone", 5_000, null, false, at(3)))
            db.vodLibraryDao().add(MyListEntity(id, TitleKind.FILM, p, "gone", at(4)))
            db.vodLibraryDao().dismiss(ContinueDismissalEntity(id, TitleKind.FILM, p, "gone", at(5)))
        }

        db.vodProgressDao().deleteOrphans(at(1_000))
        db.vodLibraryDao().deleteOrphans(at(1_000))

        assertEquals(0, db.rowCount("vod_progress"))
        assertEquals(0, db.rowCount("vod_my_list"))
        assertEquals(0, db.rowCount("vod_continue_dismissed"))
    }

    @Test fun playlistDeleteCascadesFavouritesAndHistoryOfEveryProfile() = runTest {
        val ch = db.insertChannels(channel(p, "k", 1)).getValue("k")
        for (id in profiles) {
            db.favouriteDao().add(id, ch.ref, at(1))
            db.historyDao().record(id, ch.ref, at(2), keep = 30)
            db.vodProgressDao().upsert(VodProgressEntity(id, VodKind.MOVIE, p, "f", 5_000, null, false, at(3)))
            db.vodLibraryDao().add(MyListEntity(id, TitleKind.FILM, p, "f", at(4)))
        }
        assertEquals(2, db.rowCount("favourites"))

        db.openHelper.writableDatabase.execSQL("DELETE FROM playlists WHERE id = $p")
        db.vodProgressDao().deleteForPlaylist(p)
        db.vodLibraryDao().deleteForPlaylist(p)

        for (table in listOf("favourites", "history", "vod_progress", "vod_my_list")) {
            assertEquals(table, 0, db.rowCount(table))
        }
    }
}
