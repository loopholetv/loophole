package io.github.loopholetv.data.profile

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.loopholetv.data.parental.KidsKit
import io.github.loopholetv.data.parental.LockState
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

/** The Kids state follows the PIN through the real lock, session and binding, with no manual refresh. */
@RunWith(AndroidJUnit4::class)
class KidsBindingPinTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var kit: KidsKit

    @Before fun setUp() {
        kit = KidsKit(tmp.root)
        kit.withLockedPin()
    }

    @After fun tearDown() = kit.close()

    private fun <T> await(block: suspend () -> T): T = runBlocking { withTimeout(10_000) { block() } }

    @Test fun settingAPinUnderAKidsFlaggedProfileTurnsKidsOnAtOnce() {
        val kid = kit.make("Kid", kids = true)
        await {
            kit.lock.removeAll()
            kit.lock.startLocked()
            kit.session.load()
            kit.binding.start()
            kit.session.switchTo(kid)
        }
        assertEquals(LockState.NoPin, kit.lock.state.value)
        assertFalse(kit.session.isKids.value)
        assertFalse(kit.session.kidsAtExit.value)

        assertTrue(await { kit.lock.setPin(KidsKit.PIN) })

        await { kit.session.isKids.first { it } }
        await { kit.session.kidsAtExit.first { it } }
        assertTrue(kit.lock.kids)
        assertTrue(await { kit.store.current().kidsAtExit })
    }

    @Test fun aPinThatIsRemovedAndSetAgainTurnsKidsOffAndOn() {
        val kid = kit.make("Kid", kids = true)
        await {
            kit.lock.startLocked()
            kit.session.load()
            kit.binding.start()
            kit.session.switchTo(kid)
        }
        assertTrue(kit.session.isKids.value)
        await { kit.lock.removeAll() }
        assertFalse("the forgotten PIN lets the profile be an ordinary one", kit.session.isKids.value)
        assertTrue(await { kit.lock.setPin("4321") })
        await { kit.session.isKids.first { it } }
        assertTrue(kit.lock.kids)
    }

    @Test fun startingInAKidsProfileSetsKidsAtExit() {
        val kid = kit.make("Kid", kids = true)
        await {
            kit.store.update { it.copy(activeProfile = kid.value, kidsAtExit = false) }
        }
        kit.restart()
        assertEquals(kid, kit.session.activeId.value)
        assertTrue(kit.session.isKids.value)
        assertTrue("a start into Kids is left only with the PIN", kit.session.kidsAtExit.value)
        assertTrue(await { kit.store.current().kidsAtExit })
        assertTrue(kit.lock.kidsAtExit)
    }
}
