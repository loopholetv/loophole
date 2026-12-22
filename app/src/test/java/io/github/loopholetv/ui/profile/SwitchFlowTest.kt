package io.github.loopholetv.ui.profile

import android.os.Looper
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.emptyPreferences
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.loopholetv.LoopholeApp
import io.github.loopholetv.data.db.AppDatabase
import io.github.loopholetv.data.db.ChannelRef
import io.github.loopholetv.data.db.FilmEntity
import io.github.loopholetv.data.db.ProfileEntity
import io.github.loopholetv.data.vod.TitleKind
import io.github.loopholetv.data.vod.VodKind
import io.github.loopholetv.data.db.VodProgressEntity
import io.github.loopholetv.data.db.addPlaylist
import io.github.loopholetv.data.db.channel
import io.github.loopholetv.data.db.inMemoryDb
import io.github.loopholetv.data.db.insertChannels
import io.github.loopholetv.data.profile.CreateResult
import io.github.loopholetv.data.profile.ProfileId
import io.github.loopholetv.data.profile.ProfileRepository
import io.github.loopholetv.data.profile.ProfileSession
import io.github.loopholetv.data.profile.ProfilesSignal
import io.github.loopholetv.data.settings.SettingsStore
import io.github.loopholetv.sync.SyncClock
import io.github.loopholetv.ui.MainDispatcherRule
import io.github.loopholetv.ui.nav.StartPlayback
import io.github.loopholetv.ui.nav.StartSlot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.security.SecureRandom
import java.time.Instant

/** The picker opened over the running app: what a choice closes, and what stays put until it is made. */
@RunWith(AndroidJUnit4::class)
class SwitchFlowTest {
    @get:Rule val tmp = TemporaryFolder()
    @get:Rule val main = MainDispatcherRule()

    private lateinit var db: AppDatabase
    private lateinit var repo: ProfileRepository
    private lateinit var session: ProfileSession
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val calls = mutableListOf<String>()
    private var tick = 1L

    @Before fun setUp() {
        db = inMemoryDb()
        val store = SettingsStore(
            PreferenceDataStoreFactory.create(
                corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }, scope = scope,
            ) { File(tmp.root, "settings.preferences_pb") },
        )
        repo = ProfileRepository(
            db, SyncClock({ "node-a" }, { 1_000L }, { db.profileDao().maxStamp() }), { true }, ProfilesSignal(), SecureRandom(),
            now = { tick++ },
        )
        session = ProfileSession(repo, store, { true }, scope)
        runBlocking { session.load() }
    }

    @After fun tearDown() {
        main.clear()
        scope.cancel()
        db.close()
    }

    private fun make(name: String): ProfileId = runBlocking { (repo.create(name, 0, false) as CreateResult.Created).id }

    private val switcher by lazy {
        ProfileSwitcher(
            stopPlayback = { calls += "stop" },
            endBuffer = { calls += "endBuffer" },
            releaseMultiview = { calls += "release" },
            relock = { calls += "relock" },
            current = { session.activeId.value },
            setProfile = { session.switchTo(it) },
        )
    }

    private fun picker(slot: StartSlot = StartSlot(null)): ProfilePickerViewModel {
        val vm = main.keep(
            ProfilePickerViewModel(
                session, repo, { slot }, ProfileId.MAIN, { false }, { calls += "pickerRelock" },
                resolveStart = { StartPlayback(9, io.github.loopholetv.data.db.ChannelScope.All) },
                switcher = switcher,
            ),
        )
        val want = runBlocking { repo.liveNow().size }
        runBlocking { withTimeout(10_000) { vm.state.first { it.entries.size == want } } }
        return vm
    }

    private fun pickAndWait(v: ProfilePickerViewModel, id: ProfileId) = runBlocking { withTimeout(10_000) { v.pick(id).join() } }

    @Test fun aSwitchClosesPlayerMultiviewMoviesSeriesAndSearchAndLandsOnTheGuide() {
        val anna = make("Anna")
        val slot = StartSlot(null)
        val v = picker(slot)
        var picked = 0
        val collect = scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { v.picked.collect { picked++ } }
        pickAndWait(v, anna)
        runBlocking { withTimeout(5_000) { while (picked == 0) kotlinx.coroutines.yield() } }
        collect.cancel()
        // Everything that plays or previews is closed through the switcher, in its order, and the page leaves.
        assertEquals(listOf("stop", "endBuffer", "release", "relock"), calls)
        assertEquals(anna, session.activeId.value)
        assertEquals(1, picked)
        // No last channel is looked up or queued for the guide.
        assertNull(slot.take("guide"))
    }

    @Test fun openingThePickerStopsNothingAndAChoiceStopsPlaybackOnce() {
        val anna = make("Anna")
        val v = picker()
        assertTrue("opening the page stops nothing", calls.isEmpty())
        assertEquals(ProfileId.MAIN, session.activeId.value)
        pickAndWait(v, anna)
        assertEquals("stop", calls.first())
        assertEquals(1, calls.count { it == "stop" })
    }

    @Test fun backFromTheSwitchPickerReturnsToWhereThePersonWas() {
        val anna = make("Anna")
        val v = picker()
        var stayed = 0
        var picked = 0
        val a = scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { v.stayed.collect { stayed++ } }
        val b = scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { v.picked.collect { picked++ } }
        // Choosing the profile in use closes the page and nothing else: no stop, no relock, no change.
        pickAndWait(v, ProfileId.MAIN)
        runBlocking { withTimeout(5_000) { while (stayed == 0) kotlinx.coroutines.yield() } }
        a.cancel()
        b.cancel()
        assertEquals(1, stayed)
        assertEquals(0, picked)
        assertTrue(calls.isEmpty())
        assertEquals(ProfileId.MAIN, session.activeId.value)
        assertEquals(setOf(ProfileId.MAIN, anna), v.state.value.entries.map { it.id }.toSet())
    }
}

/** Through the real container: a screen that opens after a switch reads the new profile, whatever the old one held. */
@RunWith(AndroidJUnit4::class)
class SwitchFlowDataTest {
    private val app get() = ApplicationProvider.getApplicationContext<LoopholeApp>()
    private val anna = ProfileId.parse("00000000000000aa")!!
    private val ben = ProfileId.parse("00000000000000bb")!!

    @After fun settleUi() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun noScreenShowsTheOldProfilesDataAfterASwitch() = runBlocking {
        val c = app.container
        c.parentalReady.await()
        for ((id, name) in listOf(anna to "Anna", ben to "Ben")) {
            c.db.profileDao().upsert(ProfileEntity(id.value, name, 1, false, false, 1, "n", 1, null))
        }
        c.profiles.refresh()
        val p = c.db.addPlaylist()
        val rows = c.db.insertChannels(channel(p, "a", 1), channel(p, "b", 2))
        c.db.vodWriteDao().upsertFilms(
            listOf("f1", "f2").map {
                FilmEntity(p, it, it, "C", null, "http://s.test/$it.mp4", null, null, null, 0, Instant.ofEpochMilli(0))
            },
        )
        // Anna: favourite a, My list f1, progress on f1. Ben: favourite b, My list f2, progress on f2.
        c.favourites.toggle(anna, rows.getValue("a"))
        c.favourites.toggle(ben, rows.getValue("b"))
        c.vodLibrary.setInMyList(anna, TitleKind.FILM, p, "f1", true)
        c.vodLibrary.setInMyList(ben, TitleKind.FILM, p, "f2", true)
        c.db.vodProgressDao().upsert(VodProgressEntity(anna.value, VodKind.MOVIE, p, "f1", 30_000, 120_000, false, Instant.ofEpochMilli(5)))
        c.db.vodProgressDao().upsert(VodProgressEntity(ben.value, VodKind.MOVIE, p, "f2", 30_000, 120_000, false, Instant.ofEpochMilli(5)))

        suspend fun screen() = Triple(
            c.favourites.refs(c.currentProfile()).first(),
            c.vodLibrary.myListKeys(c.currentProfile(), TitleKind.FILM).first(),
            c.vodLibrary.continueFilms(c.currentProfile()).first().map { it.key },
        )

        c.profiles.switchTo(anna)
        assertEquals(Triple(setOf(ChannelRef(p, "a")), setOf(io.github.loopholetv.data.db.KeyRef(p, "f1")), listOf("f1")), screen())
        assertEquals(SwitchOutcome.Switched, withTimeout(10_000) { c.profileSwitcher.switchTo(ben) })
        assertEquals(Triple(setOf(ChannelRef(p, "b")), setOf(io.github.loopholetv.data.db.KeyRef(p, "f2")), listOf("f2")), screen())
        assertEquals(Triple(emptySet<ChannelRef>(), emptySet<io.github.loopholetv.data.db.KeyRef>(), emptyList<String>()), run {
            c.profiles.switchTo(ProfileId.MAIN)
            screen()
        })
    }
}
