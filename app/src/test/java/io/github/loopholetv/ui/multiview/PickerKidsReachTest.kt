package io.github.loopholetv.ui.multiview

import io.github.loopholetv.data.db.ChannelEntity
import io.github.loopholetv.data.db.ChannelPrefsEntity
import io.github.loopholetv.data.db.ChannelScope
import io.github.loopholetv.data.db.GroupPrefsEntity
import io.github.loopholetv.data.db.addPlaylist
import io.github.loopholetv.data.db.channel
import io.github.loopholetv.data.db.insertChannels
import io.github.loopholetv.data.db.loadAll
import io.github.loopholetv.data.db.MyListEntity
import io.github.loopholetv.data.db.ShowEntity
import io.github.loopholetv.data.vod.TitleKind
import io.github.loopholetv.data.db.VodProgressEntity
import io.github.loopholetv.data.vod.VodKind
import io.github.loopholetv.data.parental.KidsKit
import io.github.loopholetv.data.parental.LockState
import io.github.loopholetv.data.parental.PinCheck
import io.github.loopholetv.data.profile.ProfileId
import io.github.loopholetv.data.repo.ChannelOverlay
import io.github.loopholetv.data.repo.HistoryRepository
import io.github.loopholetv.data.repo.ScopedChannels
import java.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Locked things after a parent typed the PIN in another profile and switched to a Kids profile: the switch relocks and
 * the PIN opens nothing there, for every reader that consults the stored lock.
 */
@RunWith(RobolectricTestRunner::class)
class PickerKidsReachTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var kit: KidsKit
    private var p = 0L
    private lateinit var byKey: Map<String, ChannelEntity>

    @Before fun setUp() {
        kit = KidsKit(tmp.root)
        runBlocking {
            p = kit.db.addPlaylist()
            byKey = kit.db.insertChannels(
                channel(p, "open", 1, groupTitle = "News"),
                channel(p, "secret", 2, groupTitle = "News"),
                channel(p, "kid", 3, groupTitle = "Locked"),
            )
            kit.db.channelPrefsDao().upsert(ChannelPrefsEntity(p, "secret", locked = true))
            kit.db.groupPrefsDao().upsert(GroupPrefsEntity(p, "Locked", locked = true))
            kit.db.channelPrefsDao().upsert(ChannelPrefsEntity(p, "film-locked", locked = true))
            kit.db.openHelper.writableDatabase.execSQL(
                """INSERT INTO vod_films (playlistId, `key`, name, category, streamUrl, position, firstSeenAt)
                   VALUES ($p, 'film-locked', 'Film', 'C', 'http://s.test/f.mp4', 0, 5)""",
            )
            kit.db.vodWriteDao().insertShows(listOf(ShowEntity(p, "show", "Show", "G", null, null, Instant.EPOCH, 0)))
            kit.db.lockDao().upsertShowPrefs(io.github.loopholetv.data.db.ShowPrefsEntity(p, "show", locked = true))
        }
        kit.withLockedPin()
        kit.restart()
        runBlocking { for (key in byKey.keys) ChannelOverlay(kit.db).applyChannel(p, key) }
    }

    @After fun tearDown() = kit.close()

    private fun source() = DaoPickerSource(kit.db, ScopedChannels(kit.db.channelDao(), kit.db.favouriteDao()), HistoryRepository(kit.db), ProfileId.MAIN)

    private fun channelKeys() = runBlocking { source().channels(ChannelScope.All).loadAll().map { it.key }.toSet() }

    private fun hasFilms() = runBlocking { kit.db.vodBrowseDao().hasFilms().first() }

    private fun hasShows() = runBlocking { kit.db.vodBrowseDao().hasShows().first() }

    private fun until(what: String, check: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!check()) {
            check(System.currentTimeMillis() < end) { "timed out waiting for $what" }
            Thread.sleep(20)
        }
    }

    @Test fun multiviewKeepsLockedChannelsClosedInKids() {
        // The parent opens everything in the main profile.
        assertEquals(PinCheck.Ok, runBlocking { kit.lock.check(KidsKit.PIN) })
        assertTrue(kit.lock.state.value is LockState.Unlocked)
        assertEquals(setOf("open", "secret", "kid"), channelKeys())
        assertTrue(hasFilms() && hasShows())

        // The switch to a Kids profile relocks.
        val child = kit.make("Child", kids = true)
        runBlocking { kit.session.switchTo(child) }
        until("the relock") { kit.lock.state.value == LockState.Locked }

        assertEquals(setOf("open"), channelKeys())
        assertEquals(listOf("News"), runBlocking { source().groups().first().map { it.title } })
        assertFalse("a locked film is not offered", hasFilms())
        assertFalse("a locked show is not offered", hasShows())

        // A right PIN typed there opens nothing, for the picker or any other reader.
        assertEquals(PinCheck.Ok, runBlocking { kit.lock.check(KidsKit.PIN) })
        assertEquals(LockState.Locked, kit.lock.state.value)
        assertEquals(setOf("open"), channelKeys())
        assertFalse(hasFilms())
        assertFalse(hasShows())
    }

    @Test fun continueWatchingMyListSearchAndGuideHideLockedInKids() {
        runBlocking {
            kit.db.vodLibraryDao().add(MyListEntity("main", TitleKind.FILM, p, "film-locked", Instant.EPOCH))
            kit.db.vodProgressDao().upsert(
                VodProgressEntity("main", VodKind.MOVIE, p, "film-locked", 120_000, 600_000, false, Instant.parse("2026-12-01T00:00:00Z")),
            )
        }
        fun myList() = runBlocking { kit.db.vodLibraryDao().myListFilms("main").first().map { it.key } }
        fun continued() = runBlocking { kit.db.vodLibraryDao().continueFilms("main", 0, 20).first().map { it.card.key } }
        fun found() = runBlocking { kit.db.searchDao().channels("%", 20).map { it.key }.toSet() }
        fun guide() = runBlocking { kit.db.channelDao().allChannels().loadAll().map { it.key }.toSet() }

        assertEquals(PinCheck.Ok, runBlocking { kit.lock.check(KidsKit.PIN) })
        assertEquals(listOf("film-locked"), myList())
        assertEquals(listOf("film-locked"), continued())
        assertEquals(setOf("open", "secret", "kid"), found())
        assertEquals(setOf("open", "secret", "kid"), guide())

        val child = kit.make("Child", kids = true)
        runBlocking { kit.session.switchTo(child) }
        until("the relock") { kit.lock.state.value == LockState.Locked }
        assertEquals(PinCheck.Ok, runBlocking { kit.lock.check(KidsKit.PIN) })

        assertEquals(emptyList<String>(), myList())
        assertEquals(emptyList<String>(), continued())
        assertEquals(setOf("open"), found())
        assertEquals(setOf("open"), guide())
    }

    @Test fun backInAnotherProfileThePinOpensThemAgain() {
        val child = kit.make("Child", kids = true)
        runBlocking { kit.session.switchTo(child) }
        until("kids on") { kit.lock.kids }
        runBlocking { kit.session.switchTo(ProfileId.MAIN) }
        until("kids off") { !kit.lock.kids }
        assertEquals(PinCheck.Ok, runBlocking { kit.lock.check(KidsKit.PIN) })
        assertEquals(setOf("open", "secret", "kid"), channelKeys())
        assertTrue(hasFilms() && hasShows())
    }
}
