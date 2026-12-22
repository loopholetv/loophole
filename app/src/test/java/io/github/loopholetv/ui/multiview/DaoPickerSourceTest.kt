package io.github.loopholetv.ui.multiview

import io.github.loopholetv.data.db.AppDatabase
import io.github.loopholetv.data.db.ChannelEntity
import io.github.loopholetv.data.db.ChannelPrefsEntity
import io.github.loopholetv.data.db.ChannelScope
import io.github.loopholetv.data.db.GroupPrefsEntity
import io.github.loopholetv.data.db.addPlaylist
import io.github.loopholetv.data.db.channel
import io.github.loopholetv.data.db.inMemoryDb
import io.github.loopholetv.data.db.insertChannels
import io.github.loopholetv.data.db.loadAll
import io.github.loopholetv.data.profile.ProfileId
import io.github.loopholetv.data.repo.ChannelOverlay
import io.github.loopholetv.data.repo.FavouritesRepository
import io.github.loopholetv.data.repo.HistoryRepository
import io.github.loopholetv.data.repo.ScopedChannels
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The picker's lists over the real tables: what the player's own lists hide, they hide. */
@RunWith(RobolectricTestRunner::class)
class DaoPickerSourceTest {
    private lateinit var db: AppDatabase
    private var p = 0L
    private lateinit var byKey: Map<String, ChannelEntity>

    @Before fun setUp() = runTest {
        db = inMemoryDb()
        p = db.addPlaylist()
        byKey = db.insertChannels(
            channel(p, "open", 1, groupTitle = "News"),
            channel(p, "secret", 2, groupTitle = "News"),
            channel(p, "kid", 3, groupTitle = "Kids"),
        )
        db.channelPrefsDao().upsert(ChannelPrefsEntity(p, "secret", locked = true))
        db.groupPrefsDao().upsert(GroupPrefsEntity(p, "Kids", locked = true))
        for (key in byKey.keys) ChannelOverlay(db).applyChannel(p, key)
    }

    @After fun tearDown() = db.close()

    private fun source() = DaoPickerSource(db, ScopedChannels(db.channelDao(), db.favouriteDao()), HistoryRepository(db), ProfileId.MAIN)

    @Test fun lockedChannelsAndGroupsAreHiddenWhileLocked() = runTest {
        val source = source()
        val favourites = FavouritesRepository(db)
        for (c in byKey.values) favourites.toggle(ProfileId.MAIN, c)
        val history = HistoryRepository(db)
        for (c in byKey.values) history.record(ProfileId.MAIN, c)

        assertEquals(listOf("open"), source.channels(ChannelScope.All).loadAll().map { it.key })
        assertEquals(listOf("open"), source.channels(ChannelScope.Favourites).loadAll().map { it.key })
        assertEquals(listOf("open"), source.channels(ChannelScope.Group(p, "News")).loadAll().map { it.key })
        assertEquals(emptyList<String>(), source.channels(ChannelScope.Group(p, "Kids")).loadAll().map { it.key })
        assertEquals(listOf("open"), source.history().first().map { it.key })
        assertEquals(listOf("News"), source.groups().first().map { it.title })

        ChannelOverlay(db).setLockState(unlocked = true)

        assertEquals(setOf("open", "secret", "kid"), source.channels(ChannelScope.All).loadAll().map { it.key }.toSet())
        assertEquals(setOf("News", "Kids"), source.groups().first().map { it.title }.toSet())
    }

    @Test fun aLegacyGroupResolvesAndAnEmptyOneBecomesAll() = runTest {
        val source = source()

        assertEquals(ChannelScope.Group(p, "News"), source.resolve(ChannelScope.Group(0, "News")))
        assertEquals(ChannelScope.All, source.resolve(ChannelScope.Group(p, "Kids")))
        assertEquals(ChannelScope.Favourites, source.resolve(ChannelScope.Favourites))
    }

    @Test fun recordingsComeFromTheRecordingsTable() = runTest {
        val dao = db.recordDao()
        val id = dao.insertRecording(pickerRecording(0, title = "Late film").copy(playlistId = p))

        assertEquals(listOf(id), source().recordings().first().map { it.id })
    }
}
