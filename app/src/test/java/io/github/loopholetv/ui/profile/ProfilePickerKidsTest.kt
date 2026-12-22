package io.github.loopholetv.ui.profile

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.loopholetv.data.parental.KidsKit
import io.github.loopholetv.data.parental.LockState
import io.github.loopholetv.data.parental.PinCheck
import io.github.loopholetv.data.profile.ProfileId
import io.github.loopholetv.ui.MainDispatcherRule
import io.github.loopholetv.ui.nav.StartSlot
import io.github.loopholetv.ui.parental.PinPromptModel
import io.github.loopholetv.ui.parental.PinPurpose
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/** The picker over the real lock, session and Kids binding; the pad is a stand-in that types scripted PINs. */
@RunWith(AndroidJUnit4::class)
class ProfilePickerKidsTest {
    @get:Rule val tmp = TemporaryFolder()
    @get:Rule val main = MainDispatcherRule()

    private var clock = 1_000_000L
    private lateinit var kit: KidsKit
    private val typed = ArrayDeque<String>()
    private var pads = 0

    @Before fun setUp() {
        kit = KidsKit(tmp.root) { clock }
        kit.withLockedPin()
    }

    @After fun tearDown() {
        main.clear()
        kit.close()
    }

    /** What the leave pad does: take the next scripted PIN, check it as the pad does, and answer. */
    private suspend fun scriptedPad(): Boolean {
        pads++
        val pin = typed.removeFirstOrNull() ?: return false
        return kit.lock.verify(pin) == PinCheck.Ok
    }

    private fun vm(current: ProfileId): ProfilePickerViewModel {
        val model = main.keep(
            ProfilePickerViewModel(
                kit.session, kit.repo, { StartSlot(null) }, current,
                leaveKids = { kit.binding.leaveKids(::scriptedPad) },
                relock = kit.lock::relock,
            ),
        )
        val want = runBlocking { kit.repo.liveNow().size }
        runBlocking { withTimeout(10_000) { model.state.first { it.entries.size == want } } }
        return model
    }

    private fun pick(v: ProfilePickerViewModel, id: ProfileId) = runBlocking { withTimeout(10_000) { v.pick(id).join() } }

    /** A Kids profile in use, the lock bound to it, as after the pick that made it active. */
    private fun inKids(): Pair<ProfileId, ProfileId> {
        val kid = kit.make("Kid", kids = true)
        val adult = kit.make("Adult")
        runBlocking {
            kit.session.load()
            kit.binding.start()
            kit.session.switchTo(kid)
        }
        return kid to adult
    }

    @Test fun restartInKidsAsksThePinToLeave() {
        val (kid, adult) = inKids()
        kit.restart()
        assertEquals("a restart returns in Kids", kid, kit.session.activeId.value)
        assertTrue(kit.lock.kids)
        assertTrue(kit.lock.kidsAtExit)
        typed += KidsKit.WRONG
        pick(vm(kid), adult)
        assertEquals(1, pads)
        assertEquals("a wrong PIN keeps the Kids profile", kid, kit.session.activeId.value)
        assertTrue(kit.session.kidsAtExit.value)
        typed += KidsKit.PIN
        pick(vm(kid), adult)
        assertEquals(adult, kit.session.activeId.value)
        assertFalse(kit.session.kidsAtExit.value)
        assertFalse(kit.lock.kidsAtExit)
        assertFalse(kit.lock.kids)
        assertEquals("the lock was never opened on the way", LockState.Locked, kit.lock.state.value)
    }

    @Test fun backFromThePickerLeavesKidsAndTheNextStartStillAsks() {
        val (kid, _) = inKids()
        vm(kid)
        // Back (or closing the app) picks nothing: the profile, the lock and the exit flag are as they were.
        assertEquals(kid, kit.session.activeId.value)
        assertTrue(kit.lock.kids)
        kit.restart()
        assertTrue(kit.session.isKids.value)
        assertTrue(kit.session.kidsAtExit.value)
        assertTrue(kit.lock.kidsAtExit)
    }

    @Test fun aWrongPinFiveTimesWaitsThirtySeconds() {
        val (kid, adult) = inKids()
        val v = vm(kid)
        repeat(5) {
            typed += KidsKit.WRONG
            pick(v, adult)
        }
        assertEquals(kid, kit.session.activeId.value)
        typed += KidsKit.PIN
        pick(v, adult)
        assertEquals("the right PIN is refused during the wait", kid, kit.session.activeId.value)
        clock += 30_000L
        typed += KidsKit.PIN
        pick(v, adult)
        assertEquals(adult, kit.session.activeId.value)
    }

    @Test fun pickingAnotherKidsProfileNeverAsks() {
        val (kid, _) = inKids()
        val other = kit.make("Other kid", kids = true)
        val v = vm(kid)
        pick(v, other)
        assertEquals(0, pads)
        assertEquals(other, kit.session.activeId.value)
        assertTrue(kit.session.kidsAtExit.value)
    }

    @Test fun pickingANonKidsProfileWhenTheLastWasNotKidsIsFree() {
        val adult = kit.make("Adult")
        val other = kit.make("Other")
        runBlocking {
            kit.session.load()
            kit.binding.start()
        }
        pick(vm(ProfileId.MAIN), adult)
        pick(vm(adult), other)
        assertEquals(0, pads)
        assertEquals(other, kit.session.activeId.value)
    }

    @Test fun thePickerPadNeverOffersForgotPin() {
        inKids()
        kit.restart()
        for (purpose in PinPurpose.entries) {
            assertFalse("$purpose", PinPromptModel(purpose, kit.lock, kit.scope) {}.forgotAvailable)
        }
    }

    @Test fun kidsAtExitSurvivesARemoteDeleteOrUnKids() {
        val (kid, adult) = inKids()
        // The profile is un-Kidsed, then deleted, from another TV: the records apply under the running TV.
        runBlocking {
            val row = kit.repo.rowsNow().single { it.id == kid.value }
            kit.db.profileDao().upsert(row.copy(kids = false, stamp = row.stamp + 10))
            kit.db.profileDao().upsert(row.copy(kids = false, deleted = true, stamp = row.stamp + 20))
        }
        kit.restart()
        assertEquals("the deleted profile falls back to the original", ProfileId.MAIN, kit.session.activeId.value)
        assertFalse(kit.session.isKids.value)
        assertTrue("the stored flag does not follow the record", kit.session.kidsAtExit.value)
        assertTrue(kit.lock.kidsAtExit)
        // The first page after the start still asks, for the fallback profile and any other.
        typed += KidsKit.WRONG
        pick(vm(ProfileId.MAIN), ProfileId.MAIN)
        assertEquals(1, pads)
        typed += KidsKit.WRONG
        pick(vm(ProfileId.MAIN), adult)
        assertEquals(2, pads)
        assertEquals(ProfileId.MAIN, kit.session.activeId.value)
        typed += KidsKit.PIN
        pick(vm(ProfileId.MAIN), adult)
        assertEquals(adult, kit.session.activeId.value)
    }

    @Test fun leaveKidsClearsKidsAtExitOnlyOnSuccess() {
        val (kid, adult) = inKids()
        val v = vm(kid)
        typed += KidsKit.WRONG
        pick(v, adult)
        assertTrue(kit.session.kidsAtExit.value)
        assertTrue(runBlocking { kit.store.current().kidsAtExit })
        assertFalse("a pad that is cancelled answers false", runBlocking { kit.binding.leaveKids { false } })
        assertFalse("a pad that breaks answers false", runBlocking { kit.binding.leaveKids { error("pad") } })
        assertTrue(kit.session.kidsAtExit.value)
        typed += KidsKit.PIN
        pick(v, adult)
        assertFalse(kit.session.kidsAtExit.value)
        assertFalse(runBlocking { kit.store.current().kidsAtExit })
    }

    @Test fun aPinSetUnderAKidsProfileMakesTheSessionSetKidsAtExitAndThePickStillAsks() {
        // A PIN set under a Kids profile that was in use without one makes Kids effective with no switch: the
        // session sets the exit flag when it works that out, and the gate asks either way.
        val kid = kit.make("Kid", kids = true)
        val adult = kit.make("Adult")
        runBlocking {
            kit.lock.removeAll()
            kit.session.load()
            kit.session.switchTo(kid)
            assertFalse(kit.session.isKids.value)
            kit.lock.setPin(KidsKit.PIN)
            kit.lock.relock()
            kit.binding.start()
            kit.session.refresh()
        }
        assertTrue(kit.session.isKids.value)
        assertTrue(kit.session.kidsAtExit.value)
        typed += KidsKit.WRONG
        pick(vm(kid), adult)
        assertEquals(1, pads)
        assertEquals(kid, kit.session.activeId.value)
    }

    @Test fun aRestartAfterTheKidsProfileWasDeletedRemotelyStillAsksBeforeMain() {
        // Main and one Kids profile: the Kids profile is deleted from another TV while it is in use, then the TV restarts.
        val kid = kit.make("Kid", kids = true)
        runBlocking {
            kit.session.load()
            kit.binding.start()
            kit.session.switchTo(kid)
            val row = kit.repo.rowsNow().single { it.id == kid.value }
            kit.db.profileDao().upsert(row.copy(deleted = true, stamp = row.stamp + 10))
        }
        kit.restart()
        assertEquals(1, kit.session.profiles.value.size)
        assertEquals(ProfileId.MAIN, kit.session.activeId.value)
        assertFalse(kit.session.isKids.value)
        assertTrue(kit.session.kidsAtExit.value)
        assertTrue(
            "one live profile left, and the start still shows the picker",
            io.github.loopholetv.ui.nav.showsProfilePicker(true, kit.session.profiles.value.size, kit.session.kidsAtExit.value),
        )
        val v = vm(ProfileId.MAIN)
        typed += KidsKit.WRONG
        pick(v, ProfileId.MAIN)
        assertEquals("picking Main asks the PIN", 1, pads)
        assertTrue("a wrong PIN keeps the exit flag, and the picker stays up", kit.session.kidsAtExit.value)
        assertTrue(kit.lock.kidsAtExit)
        typed += KidsKit.PIN
        pick(v, ProfileId.MAIN)
        assertEquals(2, pads)
        assertFalse(kit.session.kidsAtExit.value)
    }

    @Test fun aHouseWithOneProfileAndNoKidsHistoryNeverAsks() {
        runBlocking {
            kit.session.load()
            kit.binding.start()
        }
        assertFalse(io.github.loopholetv.ui.nav.showsProfilePicker(true, kit.session.profiles.value.size, kit.session.kidsAtExit.value))
        pick(vm(ProfileId.MAIN), ProfileId.MAIN)
        assertEquals(0, pads)
    }

    @Test fun theTargetIsJudgedByItsEffectiveKidsNotItsStoredFlag() {
        // Every live profile is flagged Kids, so Main is not Kids in effect: choosing it from Kids needs the PIN.
        val kid = kit.make("Kid", kids = true)
        runBlocking {
            kit.session.load()
            kit.binding.start()
            val main = kit.repo.rowsNow().single { it.id == ProfileId.MAIN.value }
            kit.db.profileDao().upsert(main.copy(kids = true, stamp = main.stamp + 10))
            kit.session.switchTo(kid)
        }
        typed += KidsKit.WRONG
        pick(vm(kid), ProfileId.MAIN)
        assertEquals(1, pads)
        assertEquals(kid, kit.session.activeId.value)
    }
}
