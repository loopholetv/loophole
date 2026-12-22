package io.github.loopholetv.ui.multiview

import io.github.loopholetv.data.db.ChannelScope
import io.github.loopholetv.data.db.AppDatabase
import io.github.loopholetv.data.db.addPlaylist
import io.github.loopholetv.data.db.channel
import io.github.loopholetv.data.db.inMemoryDb
import io.github.loopholetv.data.db.insertChannels
import io.github.loopholetv.data.db.loadAll
import io.github.loopholetv.data.db.ref
import io.github.loopholetv.data.profile.ProfileId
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
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
class DaoPickerSourceProfileTest {
    private lateinit var db: AppDatabase
    private val other = ProfileId.parse("0123456789abcdef")!!
    private var t = 0L

    @Before fun setUp() { db = inMemoryDb() }

    @After fun tearDown() = db.close()

    @Test fun favouritesAndHistoryTabsArePerProfile() = runTest {
        val p = db.addPlaylist()
        val ch = db.insertChannels(channel(p, "a", 1), channel(p, "b", 2), channel(p, "c", 3))
        val favourites = FavouritesRepository(db) { Instant.ofEpochMilli(++t) }
        val history = HistoryRepository(db) { Instant.ofEpochMilli(++t) }
        favourites.toggle(ProfileId.MAIN, ch.getValue("a"))
        favourites.toggle(other, ch.getValue("b"))
        history.record(ProfileId.MAIN, ch.getValue("c"))
        history.record(other, ch.getValue("a"))

        fun source(who: ProfileId) = DaoPickerSource(db, ScopedChannels(db.channelDao(), db.favouriteDao()), history, who)
        assertEquals(listOf("a"), source(ProfileId.MAIN).channels(ChannelScope.Favourites).loadAll().map { it.key })
        assertEquals(listOf("b"), source(other).channels(ChannelScope.Favourites).loadAll().map { it.key })
        assertEquals(listOf("c"), source(ProfileId.MAIN).history().first().map { it.key })
        assertEquals(listOf("a"), source(other).history().first().map { it.key })
        assertEquals(ch.getValue("a").ref, source(other).history().first().single().ref)
    }
}
