package io.github.loopholetv.data.parental

import io.github.loopholetv.data.profile.KidsBinding
import io.github.loopholetv.setup.HoldReasons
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

@RunWith(RobolectricTestRunner::class)
class ParentalLockKidsTest {
    @get:Rule val tmp = TemporaryFolder()
    private var clock = 1_000_000L
    private lateinit var kit: KidsKit
    private val lock get() = kit.lock

    @Before fun setUp() {
        kit = KidsKit(tmp.root) { clock }
    }

    @After fun tearDown() = kit.close()

    private suspend fun dbUnlocked() = kit.db.lockDao().unlocked().first()

    @Test fun aRightPinInKidsNeverUnlocks() = runBlocking {
        kit.withLockedPin()
        lock.kids = true
        assertEquals(PinCheck.Ok, lock.check(KidsKit.PIN))
        assertEquals(LockState.Locked, lock.state.value)
        assertFalse(lock.isUnlocked)
        assertFalse("the channel visibility stays closed too", dbUnlocked())
    }

    @Test fun unlockTimerAndSetPinCannotOpenInKids() = runBlocking {
        kit.withLockedPin()
        lock.kids = true
        assertFalse("a new PIN is refused", lock.setPin("4321"))
        assertEquals(LockState.Locked, lock.state.value)
        assertTrue("and the old one stays", lock.matches(KidsKit.PIN))
        assertFalse(lock.matches("4321"))
        // An unlock made before Kids began ends in a lock, and a later unlock cannot restart the timer.
        lock.kids = false
        assertEquals(PinCheck.Ok, lock.check(KidsKit.PIN))
        assertTrue(lock.isUnlocked)
        lock.kids = true
        lock.relock()
        clock += 60 * 60_000L
        lock.unlock()
        assertEquals(LockState.Locked, lock.state.value)
        assertFalse(dbUnlocked())
    }

    @Test fun unlockCannotBeCalledInKids() = runBlocking {
        kit.withLockedPin()
        lock.kids = true
        lock.unlock()
        assertEquals(LockState.Locked, lock.state.value)
        assertFalse(lock.isUnlocked)
        assertFalse(dbUnlocked())
    }

    @Test fun verifyNeverUnlocksAndSharesTheTries() = runBlocking {
        kit.withLockedPin()
        assertEquals(PinCheck.Ok, lock.verify(KidsKit.PIN))
        assertEquals("a right PIN as proof opens nothing", LockState.Locked, lock.state.value)
        repeat(3) { assertEquals(PinCheck.Wrong, lock.check(KidsKit.WRONG)) }
        assertEquals(PinCheck.Wrong, lock.verify(KidsKit.WRONG))
        assertEquals("the fifth wrong try, from either, starts the wait", PinCheck.Wait(30), lock.verify(KidsKit.WRONG))
        assertEquals(PinCheck.Wait(30), lock.check(KidsKit.PIN))
        assertEquals(PinCheck.Wait(30), lock.verify(KidsKit.PIN))
        clock += 30_000L
        assertEquals(PinCheck.Ok, lock.verify(KidsKit.PIN))
        assertFalse(lock.isUnlocked)
    }

    @Test fun aFailingForgotHookNeverUndoesOrFailsTheRemoval() = runBlocking {
        kit.withLockedPin()
        lock.onForgot = { error("hook broke") }
        lock.removeAll()
        assertFalse(lock.hasPin())
        assertEquals(LockState.NoPin, lock.state.value)
    }

    @Test fun verifyWithNoPinIsNeverRight() = runBlocking {
        assertEquals(PinCheck.Wrong, lock.verify(KidsKit.PIN))
    }

    @Test fun startSetsTheFlagsBeforeItReturns() = runBlocking {
        kit.withLockedPin()
        val kid = kit.make("Kid", kids = true)
        kit.session.load()
        kit.session.switchTo(kid)
        // A new process: the lock has never heard of Kids until the binding starts.
        val fresh = KidsKit.Restored(kit)
        assertFalse(fresh.lock.kids)
        fresh.start()
        assertTrue(fresh.lock.kids)
        assertTrue(fresh.lock.kidsAtExit)
        assertTrue(fresh.holds.has(HoldReasons.Reason.KIDS))
        assertEquals(LockState.Locked, fresh.lock.state.value)
    }

    @Test fun removeAllLeavesKidsFlagsAndClearsKidsAtExit() = runBlocking {
        kit.withLockedPin()
        val kid = kit.make("Kid", kids = true)
        kit.session.load()
        kit.binding.start()
        kit.session.switchTo(kid)
        assertTrue(lock.kids)
        assertTrue(lock.kidsAtExit)
        lock.removeAll()
        assertFalse(kit.session.kidsAtExit.value)
        assertFalse("effective Kids turns false by itself without a PIN", kit.session.isKids.value)
        assertFalse(lock.kids)
        assertFalse(lock.kidsAtExit)
        assertFalse(kit.holds.has(HoldReasons.Reason.KIDS))
        assertTrue("the stored Kids flag stays", kit.repo.rowsNow().single { it.id == kid.value }.kids)
        assertFalse(kit.store.current().kidsAtExit)
    }

    @Test fun effectiveKidsIsFalseWithoutAPin() = runBlocking {
        kit.withLockedPin()
        val kid = kit.make("Kid", kids = true)
        kit.session.load()
        kit.session.switchTo(kid)
        assertTrue(kit.session.isKids.value)
        lock.removeAll()
        kit.restart()
        assertEquals(kid, kit.session.activeId.value)
        assertFalse(kit.session.isKids.value)
        assertFalse(lock.kids)
    }

    @Test fun aKidsProfileOnATvWithNoPinBehavesNormally() = runBlocking {
        kit.withLockedPin()
        val kid = kit.make("Kid", kids = true)
        kit.session.load()
        kit.session.switchTo(kid)
        lock.removeAll()
        kit.restart()
        assertFalse(lock.kids)
        assertEquals(LockState.NoPin, lock.state.value)
        // A PIN set again opens and locks as on any profile, until the session works Kids out again.
        lock.setPin(KidsKit.PIN)
        assertTrue(lock.isUnlocked)
        assertEquals(PinCheck.Ok, lock.verify(KidsKit.PIN))
    }

    @Test fun kidsTurningOnLocksAnOpenLock() = runBlocking {
        kit.withLockedPin()
        val kid = kit.make("Kid", kids = true)
        kit.session.load()
        kit.binding.start()
        lock.check(KidsKit.PIN)
        assertTrue(lock.isUnlocked)
        kit.session.switchTo(kid)
        kotlinx.coroutines.withTimeout(10_000) { while (lock.isUnlocked) kotlinx.coroutines.delay(10) }
        assertEquals(LockState.Locked, lock.state.value)
    }
}
