package io.github.loopholetv.ui.profile

import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.emptyPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.loopholetv.data.db.AppDatabase
import io.github.loopholetv.data.db.ChannelScope
import io.github.loopholetv.data.db.inMemoryDb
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
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File
import java.security.SecureRandom

@RunWith(AndroidJUnit4::class)
class ProfilePickerViewModelTest {
    @get:Rule val tmp = TemporaryFolder()
    @get:Rule val main = MainDispatcherRule()

    private lateinit var db: AppDatabase
    private lateinit var repo: ProfileRepository
    private lateinit var session: ProfileSession
    private lateinit var store: SettingsStore
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var tick = 1L
    private val relocks = mutableListOf<String>()

    @Before fun setUp() {
        db = inMemoryDb()
        store = SettingsStore(
            PreferenceDataStoreFactory.create(
                corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
                scope = scope,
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

    private fun pickAndWait(v: ProfilePickerViewModel, id: ProfileId) = runBlocking { withTimeout(10_000) { v.pick(id).join() } }

    private fun make(name: String, kids: Boolean = false): ProfileId =
        runBlocking { (repo.create(name, 0, kids) as CreateResult.Created).id }

    private fun vm(
        slot: StartSlot = StartSlot(null),
        current: ProfileId = ProfileId.MAIN,
        leave: suspend () -> Boolean = { false },
        start: (suspend (ProfileId) -> StartPlayback?)? = null,
    ): ProfilePickerViewModel {
        val model = main.keep(ProfilePickerViewModel(session, repo, { slot }, current, leave, { relocks += "relock" }, start))
        // The list arrives from the database on its own thread.
        val want = runBlocking { repo.liveNow().size }
        runBlocking { withTimeout(10_000) { model.state.first { it.entries.size == want } } }
        return model
    }

    @Test fun focusStartsOnTheLastUsedProfile() {
        val anna = make("Anna")
        make("Ben")
        assertEquals(anna, vm(current = anna).state.value.focusId)
        assertEquals(listOf(null, "Anna", "Ben"), vm().state.value.entries.map { it.name })
    }

    @Test fun aPickSetsTheProfileAndClosesTheLockAgain() {
        val anna = make("Anna")
        val slot = StartSlot(null)
        val channel = StartPlayback(7, ChannelScope.All)
        val seen = mutableListOf<ProfileId>()
        val v = vm(slot, start = { seen += it; channel })
        pickAndWait(v, anna)
        assertEquals(anna, session.activeId.value)
        assertEquals(listOf("relock"), relocks)
        assertEquals(listOf(anna), seen)
        assertEquals(channel, slot.take("guide"))
    }

    @Test fun pickingFreeWhenTheLastProfileWasNotKids() {
        val anna = make("Anna")
        var asked = 0
        pickAndWait(vm(leave = { asked++; false }), anna)
        assertEquals(0, asked)
        assertEquals(anna, session.activeId.value)
    }

    @Test fun afterAKidsProfileANonKidsPickAsksForLeaveKids() {
        val kid = make("Kid", kids = true)
        val adult = make("Adult")
        runBlocking { session.switchTo(kid) }
        assertTrue(session.kidsAtExit.value)
        var asked = 0
        val refused = vm(current = kid, leave = { asked++; false })
        pickAndWait(refused, adult)
        assertEquals(1, asked)
        assertEquals("a refused PIN keeps the Kids profile", kid, session.activeId.value)
        assertTrue(session.isKids.value)
        assertTrue(session.kidsAtExit.value)
        assertTrue(relocks.isEmpty())

        pickAndWait(vm(current = kid, leave = { session.clearKidsAtExit(); true }), adult)
        assertEquals(adult, session.activeId.value)
        assertFalse(session.kidsAtExit.value)
    }

    @Test fun pickingAnotherKidsProfileNeverAsks() {
        val a = make("A", kids = true)
        val b = make("B", kids = true)
        runBlocking { session.switchTo(a) }
        var asked = 0
        pickAndWait(vm(current = a, leave = { asked++; false }), b)
        assertEquals(0, asked)
        assertEquals(b, session.activeId.value)
        pickAndWait(vm(current = b, leave = { asked++; false }), b)
        assertEquals(0, asked)
    }

    @Test fun aPickChangesNoProfileAndTheStartSlotStaysEmptyWithoutAResolver() {
        val anna = make("Anna")
        val slot = StartSlot(null)
        val before = runBlocking { repo.rowsNow() }
        pickAndWait(vm(slot), anna)
        assertEquals("nothing is added, renamed or deleted", before, runBlocking { repo.rowsNow() })
        assertNull(slot.take("guide"))
    }

    @Test fun aLeaveGateThatThrowsRefusesAndKeepsKids() {
        val kid = make("Kid", kids = true)
        val adult = make("Adult")
        runBlocking { session.switchTo(kid) }
        pickAndWait(vm(current = kid, leave = { throw IllegalStateException("pad broke") }), adult)
        assertEquals(kid, session.activeId.value)
        assertTrue(session.kidsAtExit.value)
        // And the page still works afterwards.
        val v = vm(current = kid, leave = { true })
        pickAndWait(v, adult)
        assertEquals(adult, session.activeId.value)
    }

    @Test fun theSlotIsReadWhenTheChoiceIsMade() {
        val anna = make("Anna")
        val first = StartSlot(null)
        val second = StartSlot(null)
        var current = first
        val channel = StartPlayback(3, ChannelScope.All)
        val v = main.keep(ProfilePickerViewModel(session, repo, { current }, ProfileId.MAIN, { false }, {}, { channel }))
        runBlocking { withTimeout(10_000) { v.state.first { it.entries.size == 2 } } }
        current = second
        pickAndWait(v, anna)
        assertNull(first.take("guide"))
        assertEquals(channel, second.take("guide"))
    }

    @Test fun theLeaveGateIsRequiredAndNeverAlwaysTrue() {
        val dir = listOf("src/main/java", "app/src/main/java").map(::File).first { it.isDirectory }.resolve("io/github/loopholetv/ui")
        val model = dir.resolve("profile/ProfilePickerViewModel.kt").readText()
        assertFalse("no default for the gate", Regex("""leaveKids: suspend \(\) -> Boolean\s*=""").containsMatchIn(model))
        val nav = dir.resolve("nav/AppNav.kt").readText()
        assertFalse(Regex("""leaveKids = \{\s*true\s*\}""").containsMatchIn(nav))
        assertTrue("the leave-Kids pad is asked", "ask(PinPurpose.LEAVE_KIDS)" in nav.substringAfter("leaveKids = {").substringBefore("),"))
    }
}
