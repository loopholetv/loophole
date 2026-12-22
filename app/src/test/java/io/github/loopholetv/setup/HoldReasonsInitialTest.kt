package io.github.loopholetv.setup

import io.github.loopholetv.data.parental.KidsKit
import io.github.loopholetv.data.profile.KidsBinding
import io.github.loopholetv.setup.HoldReasons.Reason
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

/** A reason that is on from the start stays on until its owner has seen the profile in use. */
@RunWith(RobolectricTestRunner::class)
class HoldReasonsInitialTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var kit: KidsKit

    @Before fun setUp() {
        kit = KidsKit(tmp.root)
    }

    @After fun tearDown() = kit.close()

    @Test fun reasonsGivenAtConstructionAreOn() {
        val h = HoldReasons(setOf(Reason.KIDS))
        assertTrue(h.held && h.has(Reason.KIDS))
        assertFalse(HoldReasons().held)
    }

    @Test fun otherOwnersCannotLiftIt() {
        val h = HoldReasons(setOf(Reason.KIDS))
        h.set(Reason.PICKER, true)
        h.set(Reason.PICKER, false)
        h.set(Reason.PIP, false)
        assertTrue(h.has(Reason.KIDS))
    }

    @Test fun theBindingLiftsItForAProfileThatIsNotKidsOnceItKnowsThem() {
        val holds = HoldReasons(setOf(Reason.KIDS))
        val binding = KidsBinding(kit.session, kit.lock, holds, kit.scope)
        assertTrue("held before the profile is known", holds.held)
        runBlocking {
            kit.session.load()
            binding.start()
        }
        assertFalse(holds.held)
    }

    @Test fun theBindingKeepsItForAKidsProfile() {
        kit.withLockedPin()
        val child = kit.make("Child", kids = true)
        runBlocking { kit.session.switchTo(child) }
        val holds = HoldReasons(setOf(Reason.KIDS))
        runBlocking { KidsBinding(kit.session, kit.lock, holds, kit.scope).start() }
        assertTrue(holds.has(Reason.KIDS))
    }
}
