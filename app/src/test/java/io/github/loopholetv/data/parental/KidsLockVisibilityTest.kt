package io.github.loopholetv.data.parental

import androidx.test.ext.junit.runners.AndroidJUnit4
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

@RunWith(AndroidJUnit4::class)
class KidsLockVisibilityTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var kit: KidsKit

    @Before fun setUp() {
        kit = KidsKit(tmp.root)
        kit.withLockedPin()
    }

    @After fun tearDown() = kit.close()

    @Test fun kidsTurningOnClosesTheLockAtOnceWithoutWaitingForTheRelock() {
        runBlocking { kit.lock.unlock() }
        assertTrue(kit.lock.isUnlocked)
        kit.lock.kids = true
        assertFalse("not readable as unlocked for any moment", kit.lock.isUnlocked)
        assertEquals(LockState.Locked, kit.lock.state.value)
    }

    @Test fun kidsOffLeavesALockedStateLocked() {
        kit.lock.kids = true
        kit.lock.kids = false
        assertEquals(LockState.Locked, kit.lock.state.value)
    }
}
