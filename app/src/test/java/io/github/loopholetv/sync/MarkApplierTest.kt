package io.github.loopholetv.sync

import io.github.loopholetv.data.db.AppDatabase
import io.github.loopholetv.data.db.ChannelPrefsEntity
import io.github.loopholetv.data.db.FilmEntity
import io.github.loopholetv.data.db.ProfileEntity
import io.github.loopholetv.data.db.ShowEntity
import io.github.loopholetv.data.db.SyncMarkEntity
import io.github.loopholetv.data.db.addXtreamPlaylist
import io.github.loopholetv.data.db.channel
import io.github.loopholetv.data.db.inMemoryDb
import io.github.loopholetv.data.db.insertChannels
import io.github.loopholetv.data.db.loadAll
import io.github.loopholetv.data.db.rowCount
import io.github.loopholetv.data.profile.ProfileId
import io.github.loopholetv.data.repo.ChannelEdits
import io.github.loopholetv.data.repo.ChannelOverlay
import io.github.loopholetv.data.repo.FavouritesRepository
import io.github.loopholetv.data.repo.ImportResult
import io.github.loopholetv.data.repo.RefreshCoordinator
import io.github.loopholetv.data.settings.AppSettings
import io.github.loopholetv.data.vod.TitleKind
import io.github.loopholetv.data.vod.VodLibraryRepository
import io.github.loopholetv.data.vod.VodRepository
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.flow.first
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

@RunWith(RobolectricTestRunner::class)
class MarkApplierTest {
    private lateinit var db: AppDatabase
    private lateinit var favourites: FavouritesRepository
    private lateinit var library: VodLibraryRepository
    private lateinit var applier: MarkApplier
    private lateinit var writer: MarkWriter
    private var wallMs = 1_700_000_000_000L
    private var added = 0L
    private var clockFailsAt = Int.MAX_VALUE
    private var clockCalls = 0
    private var stampsIssued = 0

    @Before fun setUp() {
        db = inMemoryDb()
        // A writer whose clock counts every stamp it issues: applying a remote mark must never ask for one.
        writer = MarkWriter(db, SyncClock({ "tv-a" }, { wallMs }, { stampsIssued++; db.syncMarkDao().maxStamp() }))
        favourites = FavouritesRepository(db, writer) { tick() }
        library = VodLibraryRepository(db, VodRepository(db) { Instant.ofEpochMilli(added) }, writer) { tick() }
        applier = MarkApplier(db, MarkResolver(), favourites, library) { wallMs }
    }

    @After fun tearDown() = db.close()

    private fun tick(): Instant {
        if (++clockCalls >= clockFailsAt) throw IOException("clock fails")
        return Instant.ofEpochMilli(++added)
    }

    private suspend fun playlist(user: String) = db.addXtreamPlaylist(user = user)

    private suspend fun tagOf(playlistId: Long) = syncTag(db.playlistDao().byId(playlistId)!!)!!

    private suspend fun favouriteKeys(): List<String> = db.favouriteDao().refs("main").first().map { it.key }

    private suspend fun stored(kind: SyncKind, tag: String, key: String) = db.syncMarkDao().get(MarkKey(kind, "main", tag, key))

    @Test fun presentMarkAddsAtTheEndOfFavourites() = runTest {
        val p = playlist("a")
        db.insertChannels(channel(p, "c1", 1, "One"), channel(p, "c2", 2, "Two"), channel(p, "c3", 3, "Three"))
        val tag = tagOf(p)
        favourites.toggle(ProfileId.MAIN, db.channelDao().byKey(p, "c2")!!)
        favourites.toggle(ProfileId.MAIN, db.channelDao().byKey(p, "c3")!!)

        val result = applier.apply(listOf(mark(tag = tag, key = "c1")))

        assertEquals(ApplyResult(applied = 1, unresolved = 0, ignored = 0), result)
        assertEquals(listOf("c2", "c3", "c1"), favouriteKeys())
    }

    @Test fun applyDoesNotRestampOrPush() = runTest {
        val p = playlist("a")
        db.insertChannels(channel(p, "c1", 1, "One"))
        val remote = mark(tag = tagOf(p), key = "c1", name = "One", stampMs = 1_699_000_000_000L, node = "tv-b")
        stampsIssued = 0

        applier.apply(listOf(remote))

        val m = stored(SyncKind.FAVOURITE, remote.tag, "c1")!!
        assertEquals(remote.stamp, m.stamp)
        assertEquals("tv-b", m.stampNode)
        assertEquals(0, stampsIssued)
        assertEquals(1, db.rowCount("sync_marks"))
        assertEquals(listOf("c1"), favouriteKeys())
    }

    @Test fun removedMarkRemovesTheFallbackMatchedFavourite() = runTest {
        val p = playlist("a")
        db.insertChannels(channel(p, "local-1", 1, "BBC News HD"))
        // The other TV knows the channel under its own tag and key.
        val present = mark(tag = "other-tag", key = "r-1", name = "BBC News", stampMs = 1_699_000_000_000L)
        applier.apply(listOf(present))
        assertEquals(listOf("local-1"), favouriteKeys())

        val removed = present.copy(present = false, stamp = stampAt(1_699_000_001_000L))
        val result = applier.apply(listOf(removed))

        assertEquals(1, result.applied)
        assertEquals(emptyList<String>(), favouriteKeys())
    }

    @Test fun olderMarkIsIgnored() = runTest {
        val p = playlist("a")
        db.insertChannels(channel(p, "c1", 1, "One"))
        val tag = tagOf(p)
        applier.apply(listOf(mark(tag = tag, key = "c1", present = false, stampMs = 1_699_000_005_000L)))

        val result = applier.apply(listOf(mark(tag = tag, key = "c1", present = true, stampMs = 1_699_000_001_000L)))

        assertEquals(ApplyResult(applied = 0, unresolved = 0, ignored = 1), result)
        assertEquals(emptyList<String>(), favouriteKeys())
        assertFalse(stored(SyncKind.FAVOURITE, tag, "c1")!!.present)
    }

    @Test fun implausibleMarkIsIgnored() = runTest {
        val p = playlist("a")
        db.insertChannels(channel(p, "c1", 1, "One"))
        val far = mark(tag = tagOf(p), key = "c1", stampMs = wallMs + 3L * 24 * 3600 * 1000)

        assertEquals(1, applier.apply(listOf(far)).ignored)
        assertEquals(0, db.rowCount("sync_marks"))
        assertEquals(emptyList<String>(), favouriteKeys())
    }

    @Test fun unresolvedMarkIsRetriedAfterAPlaylistRefresh() = runTest {
        val p = playlist("a")
        val tag = tagOf(p)
        // The channel is not in the playlist yet.
        val result = applier.apply(listOf(mark(tag = tag, key = "late", name = "Late Show")))
        assertEquals(1, result.unresolved)
        assertTrue(stored(SyncKind.FAVOURITE, tag, "late")!!.unresolved)
        assertEquals(emptyList<String>(), favouriteKeys())

        // A refresh brings the channel; the coordinator's completion hook retries.
        val coordinator = RefreshCoordinator(
            playlists = { emptyList() },
            epgStatus = { null },
            refreshPlaylistFn = { id, _ ->
                db.insertChannels(channel(id, "late", 1, "Late Show"))
                ImportResult.Success(id, 1)
            },
            refreshEpgFn = { _, _ -> error("not used") },
            settings = { AppSettings() },
            onPlaylistRefreshed = { applier.retryUnresolved() },
        )
        coordinator.refreshPlaylist(p, chainEpg = false)

        assertEquals(listOf("late"), favouriteKeys())
        assertFalse(stored(SyncKind.FAVOURITE, tag, "late")!!.unresolved)
    }

    @Test fun unresolvedMarkIsRetriedAfterANewPlaylist() = runTest {
        val first = playlist("a")
        db.insertChannels(channel(first, "x", 1, "Unrelated"))
        // The mark is for a playlist this TV does not have yet.
        val future = db.addXtreamPlaylist(server = "http://other.test", user = "b")
        val futureTag = tagOf(future)
        db.playlistDao().delete(future)
        applier.apply(listOf(mark(tag = futureTag, key = "k9", name = "Nine")))
        assertEquals(1, db.syncMarkDao().unresolvedCount().first())

        val again = db.addXtreamPlaylist(server = "http://other.test", user = "b")
        db.insertChannels(channel(again, "k9", 9, "Nine"))
        assertEquals(1, applier.retryUnresolved())

        assertEquals(listOf("k9"), favouriteKeys())
        assertEquals(0, db.syncMarkDao().unresolvedCount().first())
        assertEquals(0, applier.retryUnresolved())
    }

    @Test fun retryLeavesAStillUnresolvedMarkForNextTime() = runTest {
        playlist("a")
        applier.apply(listOf(mark(tag = "nobody", key = "k", name = "Nothing")))
        assertEquals(0, applier.retryUnresolved())
        assertEquals(1, db.syncMarkDao().unresolvedCount().first())
    }

    @Test fun dormantMarkIsNotReappliedByARetry() = runTest {
        val p = playlist("a")
        db.insertChannels(channel(p, "c1", 1, "One"))
        val tag = tagOf(p)
        applier.apply(listOf(mark(tag = tag, key = "c1")))
        // A restore removes the favourite without stamping a removal: the mark stays as it was.
        db.favouriteDao().remove("main", p, "c1")

        assertEquals(0, applier.retryUnresolved())

        assertEquals(emptyList<String>(), favouriteKeys())
        assertTrue(stored(SyncKind.FAVOURITE, tag, "c1")!!.present)
    }

    @Test fun fallbackDoesNotOverrideANewerLocalMark() = runTest {
        val p = playlist("a")
        val c = db.insertChannels(channel(p, "local-1", 1, "BBC News")).getValue("local-1")
        // This TV removed the favourite just now; the other TV's older presence arrives under its own key.
        favourites.toggle(ProfileId.MAIN, c)
        favourites.toggle(ProfileId.MAIN, c)
        val older = mark(tag = "other-tag", key = "r-1", name = "BBC News", stampMs = 1_600_000_000_000L)

        val result = applier.apply(listOf(older))

        assertEquals(1, result.applied)
        assertEquals(emptyList<String>(), favouriteKeys())
        assertEquals(0, result.unresolved)
    }

    @Test fun applyIsSilent() {
        // The applier takes the database, the resolver and the two repositories: nothing that shows anything.
        val owners = MarkApplier::class.java.constructors.flatMap { it.parameterTypes.toList() }.map { it.name }
        assertTrue(owners.toString(), owners.none { it.contains(".ui.") || it.contains("Toast") || it.contains("Banner") })
        assertTrue(MarkApplier::class.java.declaredFields.none { it.type.name.contains(".ui.") })
    }

    @Test fun appliedOnAnotherTvsLockedItemIsHiddenByLocks() = runTest {
        val p = playlist("a")
        db.insertChannels(channel(p, "c1", 1, "One"))
        db.channelPrefsDao().upsert(ChannelPrefsEntity(p, "c1", locked = true))
        ChannelOverlay(db).applyChannel(p, "c1")

        applier.apply(listOf(mark(tag = tagOf(p), key = "c1")))

        assertEquals(listOf("c1"), favouriteKeys())
        assertTrue(db.favouriteDao().channels("main").loadAll().isEmpty())
    }

    @Test fun hugeMarkSetIsBatched() = runTest {
        val p = playlist("a")
        val tag = tagOf(p)
        db.insertChannels(*(0 until 5_000).map { channel(p, "k$it", it + 1, "Channel $it") }.toTypedArray())
        val marks = (0 until 5_000).map { mark(tag = tag, key = "k$it") }
        // The 1,200th favourite fails: batches 1 and 2 (1,000 marks) are kept, batch 3 rolls back whole.
        clockFailsAt = 1_200

        assertThrows(IOException::class.java) { kotlinx.coroutines.runBlocking { applier.apply(marks) } }

        assertEquals(1_000, db.rowCount("favourites"))
        assertEquals(1_000, db.rowCount("sync_marks"))

        clockFailsAt = Int.MAX_VALUE
        val result = applier.apply(marks)
        assertEquals(4_000, result.applied)
        assertEquals(1_000, result.ignored)
        assertEquals(5_000, db.rowCount("favourites"))
    }

    @Test fun filmOnMyListIsAddedOnceAndRemoved() = runTest {
        val p = playlist("a")
        db.vodWriteDao().upsertFilms(listOf(FilmEntity(p, "f1", "Dune", "C", null, "http://s.test/f1", null, null, null, 0, Instant.EPOCH, providerYear = 2021)))
        val tag = tagOf(p)

        applier.apply(listOf(mark(SyncKind.MY_FILM, tag, "x-other", name = "Dune", year = 2021)))
        assertTrue(db.vodLibraryDao().isInList("main", TitleKind.FILM, p, "f1"))
        val addedAt = db.vodLibraryDao().myListRows("main").single().addedAt

        // The same fact again (a later mark, still present) does not move the entry.
        applier.apply(listOf(mark(SyncKind.MY_FILM, tag, "x-other", name = "Dune", year = 2021, stampMs = 1_699_000_009_000L)))
        assertEquals(addedAt, db.vodLibraryDao().myListRows("main").single().addedAt)

        applier.apply(listOf(mark(SyncKind.MY_FILM, tag, "x-other", present = false, name = "Dune", year = 2021, stampMs = 1_699_000_019_000L)))
        assertFalse(db.vodLibraryDao().isInList("main", TitleKind.FILM, p, "f1"))
    }

    @Test fun showOnMyListResolvesByTitle() = runTest {
        val p = playlist("a")
        db.vodWriteDao().insertShows(listOf(ShowEntity(p, "s1", "The Show", "G", null, null, Instant.EPOCH, 0)))

        val result = applier.apply(listOf(mark(SyncKind.MY_SHOW, "other", "r-s", name = "the show")))

        assertEquals(1, result.applied)
        assertTrue(db.vodLibraryDao().isInList("main", TitleKind.SHOW, p, "s1"))
    }

    @Test fun ambiguousMarkIsKeptAndNeverGuessed() = runTest {
        val p = playlist("a")
        db.insertChannels(channel(p, "a", 1, "Twin"), channel(p, "b", 2, "Twin"))

        val result = applier.apply(listOf(mark(tag = "other", key = "x", name = "Twin")))

        assertEquals(1, result.unresolved)
        assertEquals(emptyList<String>(), favouriteKeys())
        assertTrue(stored(SyncKind.FAVOURITE, "other", "x")!!.unresolved)
    }
    @Test fun largePlaylistsStayFast() = runTest {
        val p = playlist("a")
        db.insertChannels(*(0 until 30_000).map { channel(p, "k$it", it + 1, "Channel number $it", epgChannelId = "g$it") }.toTypedArray())
        db.vodWriteDao().upsertFilms((0 until 4_000).map { FilmEntity(p, "f$it", "Film $it", "C", null, "http://s.test/$it", null, null, null, it, Instant.EPOCH) })
        // Every mark comes from a TV with other keys, so each one is found by guide id, name or title.
        val marks = (0 until 1_500).map { mark(tag = "other", key = "x$it", name = "Channel number $it", guide = "g$it") } +
            (0 until 1_500).map { mark(tag = "other", key = "y$it", name = "channel number ${it + 2_000}") } +
            (0 until 1_000).map { mark(SyncKind.MY_FILM, "other", "z$it", name = "Film $it") }

        val started = System.nanoTime()
        val result = applier.apply(marks)
        val ms = (System.nanoTime() - started) / 1_000_000

        assertEquals(4_000, result.applied)
        assertEquals(3_000, db.rowCount("favourites"))
        assertEquals(1_000, db.rowCount("vod_my_list"))
        assertTrue("took $ms ms", ms < 20_000)
    }
    @Test fun fallbackApplyIsNotStampedAgainByTheNextReconcile() = runTest {
        val p = playlist("a")
        db.insertChannels(channel(p, "local-1", 1, "BBC News"))
        val remote = mark(tag = "other-tag", key = "r-1", name = "BBC News", stampMs = 1_699_000_000_000L)
        applier.apply(listOf(remote))
        val cursor = db.syncMarkDao().maxSeq()!!

        writer.backfill()

        assertEquals(emptyList<SyncMarkEntity>(), db.syncMarkDao().above(cursor, 100))
        val own = stored(SyncKind.FAVOURITE, tagOf(p), "local-1")!!
        assertEquals(remote.stamp, own.stamp)
        assertEquals("tv-b", own.stampNode)
        assertFalse(own.unresolved)
    }

    @Test fun ownOlderRemovalMetByARemotePresenceByFallbackIsNotRestamped() = runTest {
        val p = playlist("a")
        val c = db.insertChannels(channel(p, "local-1", 1, "BBC News")).getValue("local-1")
        favourites.toggle(ProfileId.MAIN, c)
        favourites.toggle(ProfileId.MAIN, c)
        val remote = mark(tag = "other-tag", key = "r-1", name = "BBC News", stampMs = wallMs + 1_000)
        applier.apply(listOf(remote))
        assertEquals(listOf("local-1"), favouriteKeys())
        val cursor = db.syncMarkDao().maxSeq()!!

        writer.backfill()

        assertEquals(emptyList<SyncMarkEntity>(), db.syncMarkDao().above(cursor, 100))
        assertEquals("tv-b", stored(SyncKind.FAVOURITE, tagOf(p), "local-1")!!.stampNode)
    }

    @Test fun waitingMarkIsRetriedWhenAPlaylistIsTurnedOn() = runTest {
        val p = playlist("a")
        db.insertChannels(channel(p, "k", 1, "Late Show"))
        val edits = ChannelEdits(db, ChannelOverlay(db), onEnabled = { applier.retryUnresolved() })
        edits.setPlaylistEnabled(p, false)
        applier.apply(listOf(mark(tag = tagOf(p), key = "k", name = "Late Show")))
        assertEquals(1, db.syncMarkDao().unresolvedCount().first())

        edits.setPlaylistEnabled(p, true)

        assertEquals(listOf("k"), favouriteKeys())
        assertEquals(0, db.syncMarkDao().unresolvedCount().first())
    }

    private val other = "0123456789abcdef"
    private val winner = "fedcba9876543210"

    private suspend fun profile(id: String, deleted: Boolean = false, mergedInto: String? = null) =
        db.profileDao().upsert(ProfileEntity(id, "Name", 0, false, deleted, 1L, "tv-a", 1L, mergedInto))

    private suspend fun favouriteKeysOf(profile: String): List<String> = db.favouriteDao().refs(profile).first().map { it.key }

    private suspend fun storedFor(profile: String, tag: String, key: String) =
        db.syncMarkDao().get(MarkKey(SyncKind.FAVOURITE, profile, tag, key))

    @Test fun markApplierWritesUnderTheMarksProfileNotTheActiveOne() = runTest {
        val p = playlist("a")
        db.insertChannels(channel(p, "c1", 1, "One"))
        profile(other)
        val tag = tagOf(p)

        val result = applier.apply(listOf(mark(tag = tag, key = "c1").copy(profileId = other)))

        assertEquals(ApplyResult(applied = 1, unresolved = 0, ignored = 0), result)
        assertEquals(listOf("c1"), favouriteKeysOf(other))
        assertEquals(emptyList<String>(), favouriteKeys())
        assertTrue(storedFor(other, tag, "c1")!!.present)
        assertNull(stored(SyncKind.FAVOURITE, tag, "c1"))

        // A removal for the profile removes its row only.
        favourites.toggle(ProfileId.MAIN, db.channelDao().byKey(p, "c1")!!)
        applier.apply(listOf(mark(tag = tag, key = "c1", present = false, stampMs = 1_699_000_001_000L).copy(profileId = other)))
        assertEquals(emptyList<String>(), favouriteKeysOf(other))
        assertEquals(listOf("c1"), favouriteKeys())
    }

    @Test fun markApplierWritesMyListUnderTheMarksProfile() = runTest {
        val p = playlist("a")
        db.vodWriteDao().upsertFilms(listOf(FilmEntity(p, "f1", "Dune", "C", null, "http://s.test/f1", null, null, null, 0, Instant.EPOCH, providerYear = 2021)))
        profile(other)

        applier.apply(listOf(mark(SyncKind.MY_FILM, tagOf(p), "f1", name = "Dune", year = 2021).copy(profileId = other)))

        assertTrue(db.vodLibraryDao().isInList(other, TitleKind.FILM, p, "f1"))
        assertFalse(db.vodLibraryDao().isInList("main", TitleKind.FILM, p, "f1"))
    }

    @Test fun aMarkForADeletedProfileIsDropped() = runTest {
        val p = playlist("a")
        db.insertChannels(channel(p, "c1", 1, "One"))
        profile(other, deleted = true)

        val result = applier.apply(listOf(mark(tag = tagOf(p), key = "c1").copy(profileId = other)))

        assertEquals(ApplyResult(applied = 0, unresolved = 0, ignored = 1), result)
        assertEquals(0, db.rowCount("sync_marks"))
        assertEquals(0, db.rowCount("favourites"))
    }

    @Test fun aMarkForAnUnknownProfileIsDropped() = runTest {
        val p = playlist("a")
        db.insertChannels(channel(p, "c1", 1, "One"))

        val result = applier.apply(listOf(mark(tag = tagOf(p), key = "c1").copy(profileId = other)))

        assertEquals(1, result.ignored)
        assertEquals(0, db.rowCount("sync_marks"))
        assertEquals(0, db.rowCount("favourites"))
    }

    @Test fun aMarkForAMergedLoserGoesToTheWinnerWithItsOriginalStamp() = runTest {
        val p = playlist("a")
        db.insertChannels(channel(p, "c1", 1, "One"))
        profile(winner)
        profile(other, deleted = true, mergedInto = winner)
        val tag = tagOf(p)
        val incoming = mark(tag = tag, key = "c1", stampMs = 1_699_000_000_000L, node = "tv-b").copy(profileId = other)

        val result = applier.apply(listOf(incoming))

        assertEquals(1, result.applied)
        assertEquals(listOf("c1"), favouriteKeysOf(winner))
        assertEquals(emptyList<String>(), favouriteKeysOf(other))
        val kept = storedFor(winner, tag, "c1")!!
        assertEquals(incoming.stamp, kept.stamp)
        assertEquals("tv-b", kept.stampNode)
        assertNull(storedFor(other, tag, "c1"))
    }

    @Test fun waitingMarksSettleUnderTheirOwnProfile() = runTest {
        val p = playlist("a")
        val tag = tagOf(p)
        profile(other)
        applier.apply(
            listOf(
                mark(tag = tag, key = "late", name = "Late Show"),
                mark(tag = tag, key = "late", name = "Late Show").copy(profileId = other, stamp = stampAt(1_699_000_001_000L)),
            ),
        )
        assertEquals(2, db.syncMarkDao().unresolvedCount().first())

        db.insertChannels(channel(p, "late", 1, "Late Show"))
        assertEquals(2, applier.retryUnresolved())

        assertEquals(listOf("late"), favouriteKeys())
        assertEquals(listOf("late"), favouriteKeysOf(other))
        assertEquals(0, db.syncMarkDao().unresolvedCount().first())
    }

    @Test fun aWaitingMarkOfAProfileThatIsGoneIsLeftAlone() = runTest {
        val p = playlist("a")
        val tag = tagOf(p)
        profile(other)
        applier.apply(listOf(mark(tag = tag, key = "late", name = "Late Show").copy(profileId = other)))
        profile(other, deleted = true)

        db.insertChannels(channel(p, "late", 1, "Late Show"))

        assertEquals(0, applier.retryUnresolved())
        assertEquals(emptyList<String>(), favouriteKeysOf(other))
    }

    @Test fun newerLocalMarkComparesWithinTheProfile() = runTest {
        val p = playlist("a")
        val c = db.insertChannels(channel(p, "local-1", 1, "BBC News")).getValue("local-1")
        profile(other)
        // The original profile removed the favourite just now; only its own marks can outrank an older fact.
        favourites.toggle(ProfileId.MAIN, c)
        favourites.toggle(ProfileId.MAIN, c)
        val older = mark(tag = "other-tag", key = "r-1", name = "BBC News", stampMs = 1_600_000_000_000L)

        applier.apply(listOf(older, older.copy(profileId = other)))

        assertEquals("the profile's own newer removal still wins", emptyList<String>(), favouriteKeys())
        assertEquals("another profile's newer removal does not", listOf("local-1"), favouriteKeysOf(other))
    }
}
