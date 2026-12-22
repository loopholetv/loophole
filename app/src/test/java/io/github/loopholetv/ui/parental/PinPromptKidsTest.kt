package io.github.loopholetv.ui.parental

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import io.github.loopholetv.data.parental.KidsKit
import io.github.loopholetv.data.parental.LockState
import io.github.loopholetv.ui.theme.LoopholeTheme
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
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
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-mdpi")
class PinPromptKidsTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var kit: KidsKit
    private lateinit var prompter: PinPrompter
    private val lock get() = kit.lock

    @Before fun setUp() {
        kit = KidsKit(tmp.root)
        prompter = PinPrompter(kit.lock)
        compose.setContent { LoopholeTheme { PinPromptHost(prompter) } }
    }

    @After fun tearDown() = kit.close()

    private fun padShowing() = compose.onAllNodesWithTag(PIN_OVERLAY_TAG).fetchSemanticsNodes().isNotEmpty()

    private fun shows(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun ask(purpose: PinPurpose): Deferred<Boolean> {
        val d = kit.scope.async { prompter.ask(purpose) }
        compose.waitUntil(TIMEOUT) { padShowing() }
        return d
    }

    private fun type(pin: String) {
        compose.onNodeWithTag(PIN_OVERLAY_TAG).performKeyInput { pin.forEach { pressKey(digit(it)) } }
    }

    private fun assertDone(expected: Boolean, d: Deferred<Boolean>) {
        compose.waitUntil(TIMEOUT) { d.isCompleted }
        assertEquals(expected, runBlocking { d.await() })
        compose.waitUntil(TIMEOUT) { !padShowing() }
    }

    private fun assertRefusedWithNoPad(call: suspend () -> Boolean) {
        assertFalse(runBlocking { call() })
        compose.waitForIdle()
        assertFalse("no pad is shown", padShowing())
    }

    @Test fun kidsAskReturnsFalseWithNoPadForEveryCallerFamily() {
        kit.withLockedPin()
        lock.kids = true
        assertRefusedWithNoPad { prompter.ask(PinPurpose.UNLOCK) }
        assertRefusedWithNoPad { prompter.ask() }
        assertRefusedWithNoPad { prompter.ask(PinPurpose.SET) }
        assertRefusedWithNoPad { prompter.ask(PinPurpose.CHANGE) }
        assertRefusedWithNoPad { prompter.ensurePinThen() }
        assertEquals(LockState.Locked, lock.state.value)
        // With no PIN the caller families that set one are refused as well.
        runBlocking { lock.removeAll() }
        assertRefusedWithNoPad { prompter.ensurePinThen() }
        assertRefusedWithNoPad { prompter.ask(PinPurpose.SET) }
        assertFalse(runBlocking { lock.hasPin() })
    }

    @Test fun theUnlockItemAndTheEditLockActionsCannotUnlockInKids() {
        kit.withLockedPin()
        lock.kids = true
        // The side menu's lock item asks while locked; the answer is false and nothing opens.
        runBlocking { lockRailAction(lock.state.value, ask = { prompter.ask() }, relock = { lock.relock() }) }
        assertFalse(padShowing())
        assertEquals(LockState.Locked, lock.state.value)
        // Lock and Unlock actions of channels, groups, films and shows go through ensurePinThen.
        assertRefusedWithNoPad { prompter.ensurePinThen() }
        assertFalse(lock.isUnlocked)
    }

    @Test fun leaveKidsStillShowsAPad() {
        kit.withLockedPin()
        lock.kids = true
        val d = ask(PinPurpose.LEAVE_KIDS)
        compose.waitUntil(TIMEOUT) { shows(TITLE_LEAVE_KIDS) }
        assertFalse(shows(TITLE_ENTER))
        type(KidsKit.WRONG)
        compose.waitUntil(TIMEOUT) { shows(ERROR_WRONG) }
        assertFalse(d.isCompleted)
        type(KidsKit.PIN)
        assertDone(true, d)
        assertEquals("a right PIN as proof opens nothing", LockState.Locked, lock.state.value)
        assertTrue("and leaves the Kids flag to the session", lock.kids)
    }

    @Test fun leaveKidsWithNoPinIsTrueAtOnceWithNoPad() {
        lock.kids = true
        lock.kidsAtExit = true
        assertFalse(runBlocking { lock.hasPin() })
        assertTrue(runBlocking { prompter.ask(PinPurpose.LEAVE_KIDS) })
        assertFalse(padShowing())
    }

    @Test fun aWrongPinFiveTimesOnTheLeavePadWaitsThirtySeconds() {
        kit.withLockedPin()
        lock.kids = true
        val d = ask(PinPurpose.LEAVE_KIDS)
        repeat(5) {
            type(KidsKit.WRONG)
            compose.waitUntil(TIMEOUT) { onAllNodesDots() == 0 }
        }
        compose.waitUntil(TIMEOUT) { shows(waitText(30)) }
        type(KidsKit.PIN)
        assertEquals("a right PIN is not taken while waiting", 0, onAllNodesDots())
        assertFalse(d.isCompleted)
        compose.onNodeWithTag(PIN_OVERLAY_TAG).performKeyInput { pressKey(Key.Back) }
        assertDone(false, d)
    }

    private fun onAllNodesDots() = compose.onAllNodesWithText(DOT).fetchSemanticsNodes().size

    @Test fun forgotPinIsNeverOfferedInKidsOrAfterKids() {
        kit.withLockedPin()
        val scope = kit.scope
        for ((kids, atExit) in listOf(true to false, false to true, true to true)) {
            lock.kids = kids
            lock.kidsAtExit = atExit
            for (purpose in PinPurpose.entries) {
                val model = PinPromptModel(purpose, lock, scope) {}
                assertFalse("$purpose kids=$kids atExit=$atExit", model.forgotAvailable)
            }
        }
        // The pad itself shows no Forgot PIN either, under Kids and after Kids.
        lock.kids = false
        lock.kidsAtExit = true
        val d = ask(PinPurpose.LEAVE_KIDS)
        assertFalse(shows(FORGOT_LABEL))
        compose.onNodeWithTag(PIN_OVERLAY_TAG).performKeyInput { pressKey(Key.Back) }
        assertDone(false, d)
    }

    @Test fun forgotPinIsOfferedAsBeforeOutsideKids() {
        kit.withLockedPin()
        lock.kids = false
        lock.kidsAtExit = false
        val scope = kit.scope
        assertTrue(PinPromptModel(PinPurpose.UNLOCK, lock, scope) {}.forgotAvailable)
        assertTrue(PinPromptModel(PinPurpose.CHANGE, lock, scope) {}.forgotAvailable)
        assertFalse(PinPromptModel(PinPurpose.SET, lock, scope) {}.forgotAvailable)
        assertFalse("the leave pad never offers it", PinPromptModel(PinPurpose.LEAVE_KIDS, lock, scope) {}.forgotAvailable)
        val d = ask(PinPurpose.UNLOCK)
        assertTrue(shows(FORGOT_LABEL))
        compose.onNodeWithTag(PIN_OVERLAY_TAG).performKeyInput { pressKey(Key.Back) }
        assertDone(false, d)
    }

    @Test fun anInFlightPadInKidsEndsFalse() {
        kit.withLockedPin()
        var result: Boolean? = null
        val model = PinPromptModel(PinPurpose.UNLOCK, lock, kit.scope) { result = it }
        lock.kids = true
        // A right PIN typed after Kids began still ends false and opens nothing.
        digits(model, KidsKit.PIN)
        assertEquals(false, result)
        assertEquals(LockState.Locked, lock.state.value)
        assertFalse(lock.isUnlocked)
    }

    private fun tap(model: PinPromptModel, keyCode: Int) {
        model.onKey(keyCode, true, 0)
        model.onKey(keyCode, false, 0)
    }

    private fun digits(model: PinPromptModel, pin: String) = pin.forEach { tap(model, android.view.KeyEvent.KEYCODE_0 + (it - '0')) }

    @Test fun aKidsFlipBetweenTheCheckAndTheSaveLeavesThePinUnchanged() {
        kit.withLockedPin()
        val dispatcher = kotlinx.coroutines.test.StandardTestDispatcher()
        val scope = kotlinx.coroutines.CoroutineScope(dispatcher)
        var result: Boolean? = null
        val model = PinPromptModel(PinPurpose.SET, lock, scope) { result = it }
        digits(model, "4321")
        digits(model, "4321")
        // The save is queued, not run; Kids begins now.
        assertEquals(null, result)
        lock.kids = true
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(false, result)
        assertTrue(pinStillWorks())
        assertFalse(runBlocking { lock.matches("4321") })
        // The lock refuses on its own as well.
        assertFalse(runBlocking { lock.setPin("4321") })
        assertTrue(pinStillWorks())
    }

    @Test fun aForgotConfirmRacingKidsDoesNotRemoveLocksFromThePad() {
        kit.withLockedPin()
        val dispatcher = kotlinx.coroutines.test.StandardTestDispatcher()
        val scope = kotlinx.coroutines.CoroutineScope(dispatcher)
        var result: Boolean? = null
        val model = PinPromptModel(PinPurpose.UNLOCK, lock, scope) { result = it }
        repeat(5) { tap(model, android.view.KeyEvent.KEYCODE_DPAD_DOWN) }
        tap(model, android.view.KeyEvent.KEYCODE_DPAD_CENTER)
        assertTrue(model.confirming)
        tap(model, android.view.KeyEvent.KEYCODE_DPAD_LEFT)
        tap(model, android.view.KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals("the removal is queued", null, result)
        lock.kids = true
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(false, result)
        assertTrue(pinStillWorks())
    }

    /** A Kids profile becomes active through the real session and binding, as a switch does. */
    private fun kidsStartsNow() {
        val kid = kit.make("Kid", kids = true)
        runBlocking {
            kit.session.load()
            kit.binding.start()
            kit.session.switchTo(kid)
        }
        assertTrue(lock.kids)
    }

    private fun pinStillWorks() = runBlocking { kit.lock.hasPin() && kit.lock.matches(KidsKit.PIN) }

    @Test fun aSetPadOpenWhenKidsStartsClosesFalseAndChangesNothing() {
        kit.withLockedPin()
        val d = ask(PinPurpose.SET)
        kidsStartsNow()
        assertDone(false, d)
        assertTrue(pinStillWorks())
    }

    @Test fun aChangePadOpenWhenKidsStartsClosesFalseAndChangesNothing() {
        kit.withLockedPin()
        val d = ask(PinPurpose.CHANGE)
        type(KidsKit.PIN)
        compose.waitUntil(TIMEOUT) { shows(TITLE_CHOOSE) }
        kidsStartsNow()
        assertDone(false, d)
        assertTrue(pinStillWorks())
        assertEquals(LockState.Locked, lock.state.value)
    }

    @Test fun aForgotConfirmOpenWhenKidsStartsClosesFalseAndRemovesNothing() {
        kit.withLockedPin()
        val d = ask(PinPurpose.UNLOCK)
        compose.onNodeWithTag(PIN_OVERLAY_TAG).performKeyInput {
            List(5) { Key.DirectionDown }.forEach { pressKey(it) }
            pressKey(Key.DirectionCenter)
        }
        compose.waitUntil(TIMEOUT) { shows(CONFIRM_TITLE) }
        kidsStartsNow()
        assertDone(false, d)
        assertTrue(pinStillWorks())
    }

    @Test fun anUnlockPadOpenWhenKidsStartsClosesFalse() {
        kit.withLockedPin()
        val d = ask(PinPurpose.UNLOCK)
        kidsStartsNow()
        assertDone(false, d)
        assertFalse(lock.isUnlocked)
    }

    @Test fun aLeaveKidsPadStaysOpenWhenKidsStarts() {
        kit.withLockedPin()
        val d = ask(PinPurpose.LEAVE_KIDS)
        kidsStartsNow()
        compose.waitForIdle()
        assertTrue(padShowing())
        type(KidsKit.PIN)
        assertDone(true, d)
    }

    private companion object {
        const val TIMEOUT = 10_000L
        const val TITLE_LEAVE_KIDS = "Enter the PIN to leave Kids"

        fun digit(c: Char): Key = listOf(
            Key.Zero, Key.One, Key.Two, Key.Three, Key.Four, Key.Five, Key.Six, Key.Seven, Key.Eight, Key.Nine,
        )[c - '0']
    }
}
