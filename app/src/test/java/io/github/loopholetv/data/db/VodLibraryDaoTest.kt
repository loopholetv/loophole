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

@RunWith(RobolectricTestRunner::class)
class VodLibraryDaoTest {
    private lateinit var db: AppDatabase
    private lateinit var dao: VodLibraryDao
    private var p = 0L

    private fun at(ms: Long) = Instant.ofEpochMilli(ms)

    @Before fun setUp() = runTest {
        db = inMemoryDb()
        dao = db.vodLibraryDao()
        p = db.addPlaylist()
    }

    @After fun tearDown() = db.close()

    private suspend fun film(key: String, category: String = "C") = db.vodWriteDao().upsertFilms(
        listOf(FilmEntity(p, key, key, category, null, "http://s.test/$key.mp4", null, null, null, 0, at(0))),
    )

    private suspend fun progress(key: String, positionMs: Long, lastWatched: Long, watched: Boolean = false) =
        db.vodProgressDao().upsert(VodProgressEntity("main", VodKind.MOVIE, p, key, positionMs, 100_000, watched, at(lastWatched)))

    @Test fun myListOrdersNewestFirstAndHidesHiddenCategory() = runTest {
        film("A", "Hidden"); film("B", "Shown")
        dao.add(MyListEntity("main", TitleKind.FILM, p, "A", at(1)))
        dao.add(MyListEntity("main", TitleKind.FILM, p, "B", at(2)))
        assertEquals(listOf("B", "A"), dao.myListFilms("main").first().map { it.key })

        db.groupPrefsDao().upsert(GroupPrefsEntity(p, "Hidden", hidden = true))
        assertEquals(listOf("B"), dao.myListFilms("main").first().map { it.key })
    }

    @Test fun myListUsesDisplayTitle() = runTest {
        film("A")
        db.vodWriteDao().insertShows(listOf(ShowEntity(p, "S1", "Office US", "G", "Cat", null, at(0), 0)))
        dao.add(MyListEntity("main", TitleKind.FILM, p, "A", at(1)))
        dao.add(MyListEntity("main", TitleKind.SHOW, p, "S1", at(1)))
        match(TitleKind.FILM, "A", 949, "Heat", "/h.jpg", "4K")
        match(TitleKind.SHOW, "S1", 2316, "The Office", "/o.jpg", null)

        assertEquals(
            listOf(io.github.loopholetv.data.vod.FilmCard(p, "A", "Heat", "https://image.tmdb.org/t/p/w342/h.jpg", "4K")),
            dao.myListFilms("main").first(),
        )
        assertEquals(
            listOf(io.github.loopholetv.data.vod.ShowCard(p, "S1", "The Office", "https://image.tmdb.org/t/p/w342/o.jpg", null, null)),
            dao.myListShows("main").first(),
        )
    }

    private suspend fun match(kind: TitleKind, key: String, id: Long, title: String, poster: String?, badge: String?) =
        db.matchTitle(p, kind, key, id, title, poster, badge)

    @Test fun myListShowsJoinVisibleShowsNewestFirst() = runTest {
        db.vodWriteDao().insertShows(
            listOf("S1", "S2").map { ShowEntity(p, it, it, "G", "Cat", null, at(0), 0) },
        )
        dao.add(MyListEntity("main", TitleKind.SHOW, p, "S1", at(1)))
        dao.add(MyListEntity("main", TitleKind.SHOW, p, "S2", at(2)))
        dao.add(MyListEntity("main", TitleKind.SHOW, p, "gone", at(3)))
        assertEquals(listOf("S2", "S1"), dao.myListShows("main").first().map { it.key })
    }

    @Test fun addRemoveAndObserve() = runTest {
        assertEquals(false, dao.observeInList("main", TitleKind.FILM, p, "A").first())
        dao.add(MyListEntity("main", TitleKind.FILM, p, "A", at(1)))
        assertEquals(true, dao.observeInList("main", TitleKind.FILM, p, "A").first())
        assertEquals(listOf(KeyRef(p, "A")), dao.observeListKeys("main", TitleKind.FILM).first())
        assertEquals(emptyList<KeyRef>(), dao.observeListKeys("main", TitleKind.SHOW).first())
        dao.remove("main", TitleKind.FILM, p, "A")
        assertEquals(false, dao.observeInList("main", TitleKind.FILM, p, "A").first())
    }

    @Test fun continueFilmsSkipsShortAndDismissedAndComesBackAfterNewPlay() = runTest {
        film("short"); film("long")
        progress("short", 10_000, 100)
        assertEquals(emptyList<String>(), dao.continueFilms("main", 30_000, 20).first().map { it.card.key })

        progress("long", 60_000, 200)
        assertEquals(listOf("long"), dao.continueFilms("main", 30_000, 20).first().map { it.card.key })
        assertEquals(60_000L, dao.continueFilms("main", 30_000, 20).first().single().positionMs)

        dao.dismiss(ContinueDismissalEntity("main", TitleKind.FILM, p, "long", at(200)))
        assertEquals(emptyList<String>(), dao.continueFilms("main", 30_000, 20).first().map { it.card.key })
        assertEquals(at(200), dao.dismissedAt("main", TitleKind.FILM, p, "long"))
        assertEquals(1, dao.observeDismissals("main", TitleKind.FILM).first().size)

        progress("long", 70_000, 300)
        assertEquals(listOf("long"), dao.continueFilms("main", 30_000, 20).first().map { it.card.key })
    }

    @Test fun continueFilmsCountsRewatchOfWatchedFilm() = runTest {
        film("seen")
        progress("seen", 50_000, 100, watched = true)
        assertEquals(listOf("seen"), dao.continueFilms("main", 30_000, 20).first().map { it.card.key })
    }

    @Test fun continueFilmsLimitAndOrder() = runTest {
        for (i in 1..25) { film("f$i"); progress("f$i", 60_000, i * 10L) }
        val keys = dao.continueFilms("main", 30_000, 20).first().map { it.card.key }
        assertEquals(20, keys.size)
        assertEquals("f25", keys.first())
        assertEquals("f6", keys.last())
    }

    @Test fun recentEpisodeProgressJoinsVisibleShows() = runTest {
        db.vodWriteDao().insertShows(listOf(ShowEntity(p, "S", "S", "G", "Cat", null, at(0), 0)))
        db.vodWriteDao().upsertEpisodes(
            listOf(EpisodeEntity(p, "e1", "S", "G", "E1", 1, 1, null, "u", null, null, null, 0, at(0))),
        )
        db.vodProgressDao().upsert(VodProgressEntity("main", VodKind.EPISODE, p, "e1", 1000, null, false, at(500)))
        db.vodProgressDao().upsert(VodProgressEntity("main", VodKind.EPISODE, p, "orphan", 1000, null, false, at(600)))
        assertEquals(listOf(EpisodeProgressRow(p, "S", at(500))), dao.recentEpisodeProgress("main", 10).first())
    }

    @Test fun deleteForPlaylistRemovesListAndDismissals() = runTest {
        val other = db.addPlaylist("Other")
        dao.add(MyListEntity("main", TitleKind.FILM, p, "A", at(1)))
        dao.dismiss(ContinueDismissalEntity("main", TitleKind.FILM, p, "A", at(1)))
        dao.add(MyListEntity("main", TitleKind.FILM, other, "A", at(1)))
        dao.dismiss(ContinueDismissalEntity("main", TitleKind.SHOW, other, "A", at(1)))

        dao.deleteForPlaylist(p)

        assertEquals(1, db.rowCount("vod_my_list"))
        assertEquals(1, db.rowCount("vod_continue_dismissed"))
        assertNull(dao.dismissedAt("main", TitleKind.FILM, p, "A"))
    }

    @Test fun deleteOrphansKeepsMatchedAndRecent() = runTest {
        film("kept")
        db.vodWriteDao().insertShows(listOf(ShowEntity(p, "show", "show", "G", null, null, at(0), 0)))
        for ((kind, key) in listOf(TitleKind.FILM to "kept", TitleKind.SHOW to "show", TitleKind.FILM to "old", TitleKind.FILM to "recent")) {
            val t = if (key == "recent") 900L else 100L
            dao.add(MyListEntity("main", kind, p, key, at(t)))
            dao.dismiss(ContinueDismissalEntity("main", kind, p, key, at(t)))
        }
        // A film key does not protect a show key of the same text.
        dao.add(MyListEntity("main", TitleKind.SHOW, p, "kept", at(100)))

        dao.deleteOrphans(at(500))

        assertEquals(listOf("kept", "recent"), dao.observeDismissals("main", TitleKind.FILM).first().map { it.key }.sorted())
        assertEquals(listOf("show"), dao.observeDismissals("main", TitleKind.SHOW).first().map { it.key })
        assertEquals(3, db.rowCount("vod_my_list"))
    }

    @Test fun rekeyFilmMovesBothTablesOnlyForFilms() = runTest {
        dao.add(MyListEntity("main", TitleKind.FILM, p, "old", at(1)))
        dao.dismiss(ContinueDismissalEntity("main", TitleKind.FILM, p, "old", at(1)))
        dao.add(MyListEntity("main", TitleKind.SHOW, p, "old", at(1)))

        dao.rekeyFilm(p, "old", "new")

        assertEquals(listOf(KeyRef(p, "new")), dao.observeListKeys("main", TitleKind.FILM).first())
        assertEquals(listOf(KeyRef(p, "old")), dao.observeListKeys("main", TitleKind.SHOW).first())
        assertEquals(at(1), dao.dismissedAt("main", TitleKind.FILM, p, "new"))
    }

    private val other = "0123456789abcdef"

    @Test fun progressContinueAndDismissalsArePerProfile() = runTest {
        film("long")
        progress("long", 60_000, 100)
        db.vodProgressDao().upsert(VodProgressEntity(other, VodKind.MOVIE, p, "long", 90_000, 100_000, false, at(150)))

        assertEquals(60_000L, dao.continueFilms("main", 30_000, 20).first().single().positionMs)
        assertEquals(90_000L, dao.continueFilms(other, 30_000, 20).first().single().positionMs)
        assertEquals(60_000L, db.vodProgressDao().get("main", VodKind.MOVIE, p, "long")!!.positionMs)
        assertEquals(90_000L, db.vodProgressDao().get(other, VodKind.MOVIE, p, "long")!!.positionMs)
        assertNull(db.vodProgressDao().get("fedcba9876543210", VodKind.MOVIE, p, "long"))
    }

    @Test fun dismissingInOneProfileLeavesTheOtherContinueRowVisible() = runTest {
        film("long")
        progress("long", 60_000, 100)
        db.vodProgressDao().upsert(VodProgressEntity(other, VodKind.MOVIE, p, "long", 60_000, 100_000, false, at(100)))

        dao.dismiss(ContinueDismissalEntity("main", TitleKind.FILM, p, "long", at(200)))

        assertEquals(emptyList<String>(), dao.continueFilms("main", 30_000, 20).first().map { it.card.key })
        assertEquals(listOf("long"), dao.continueFilms(other, 30_000, 20).first().map { it.card.key })
        assertNull(dao.dismissedAt(other, TitleKind.FILM, p, "long"))
        assertEquals(1, dao.observeDismissals("main", TitleKind.FILM).first().size)
        assertEquals(0, dao.observeDismissals(other, TitleKind.FILM).first().size)
    }

    @Test fun myListIsPerProfileAndAddingTwiceKeepsOneRowEach() = runTest {
        film("A")
        dao.add(MyListEntity("main", TitleKind.FILM, p, "A", at(1)))
        dao.add(MyListEntity("main", TitleKind.FILM, p, "A", at(2)))
        dao.add(MyListEntity(other, TitleKind.FILM, p, "A", at(3)))

        assertEquals(2, db.rowCount("vod_my_list"))
        assertEquals(listOf("A"), dao.myListFilms("main").first().map { it.key })
        assertEquals(listOf("A"), dao.myListFilms(other).first().map { it.key })
        assertEquals(listOf(other, "main").sorted(), dao.profilesHoldingTitle(TitleKind.FILM, p, "A"))

        dao.remove(other, TitleKind.FILM, p, "A")
        assertEquals(listOf("main"), dao.profilesHoldingTitle(TitleKind.FILM, p, "A"))
        assertEquals(true, dao.observeInList("main", TitleKind.FILM, p, "A").first())
        assertEquals(false, dao.observeInList(other, TitleKind.FILM, p, "A").first())
        assertEquals(1, dao.myListRows("main").size)
        assertEquals(0, dao.myListRows(other).size)
    }

    private suspend fun showWithEpisode() {
        db.vodWriteDao().insertShows(listOf(ShowEntity(p, "S", "S", "G", "Cat", null, at(0), 0)))
        db.vodWriteDao().upsertEpisodes(
            listOf(EpisodeEntity(p, "e1", "S", "G", "E1", 1, 1, null, "u", null, null, null, 0, at(0))),
        )
    }

    @Test fun recentEpisodeProgressAndShowProgressArePerProfile() = runTest {
        showWithEpisode()
        db.vodProgressDao().upsert(VodProgressEntity("main", VodKind.EPISODE, p, "e1", 1000, null, false, at(500)))

        assertEquals(listOf(EpisodeProgressRow(p, "S", at(500))), dao.recentEpisodeProgress("main", 10).first())
        assertEquals(emptyList<EpisodeProgressRow>(), dao.recentEpisodeProgress(other, 10).first())
        assertEquals(1, db.vodProgressDao().observeForShow("main", VodKind.EPISODE, p, "S").first().size)
        assertEquals(0, db.vodProgressDao().observeForShow(other, VodKind.EPISODE, p, "S").first().size)
        assertNull(db.vodProgressDao().observe(other, VodKind.EPISODE, p, "e1").first())

        db.vodProgressDao().upsert(VodProgressEntity(other, VodKind.EPISODE, p, "e1", 7000, null, false, at(900)))
        assertEquals(at(900), dao.recentEpisodeProgress(other, 10).first().single().lastWatchedAt)
        assertEquals(at(500), dao.recentEpisodeProgress("main", 10).first().single().lastWatchedAt)
        assertEquals(7000L, db.vodProgressDao().observeForShow(other, VodKind.EPISODE, p, "S").first().single().positionMs)
        assertEquals(1000L, db.vodProgressDao().observeForShow("main", VodKind.EPISODE, p, "S").first().single().positionMs)
    }
}
