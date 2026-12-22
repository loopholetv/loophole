package io.github.loopholetv

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.loopholetv.setup.HoldReasons
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The setup and link servers take no request before the profile in use is known: the Kids hold is on from the start
 * and only the Kids binding, which runs once the profile is loaded, lifts it for a profile that is not Kids.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AppContainerKidsHoldAtStartTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test fun setupAndLinkRequestsAreRefusedUntilTheProfileIsKnown() {
        val c = AppContainer(context)
        assertTrue("held from construction", c.holds.has(HoldReasons.Reason.KIDS))
        assertTrue(c.holds.held)
        // Once the profile is known, a plain start lifts it; the picker and picture-in-picture reasons are not touched.
        runBlocking { c.parentalReady.await() }
        assertFalse(c.holds.has(HoldReasons.Reason.KIDS))
        assertFalse(c.holds.held)
    }

    @Test fun theSameHoldsAreTheOnesTheSetupAndLinkControllersAsk() {
        val root = listOf("src/main/java", "app/src/main/java").map(::File).first { it.isDirectory }
        val container = root.resolve("io/github/loopholetv/AppContainer.kt").readText()
        val setup = container.substringAfter("val setupController").substringBefore("val setup:")
        val link = container.substringAfter("val linkController").substringBefore("val link:")
        assertTrue("holds = holds" in setup)
        assertTrue("holds = holds" in link)
        assertEquals(1, Regex("""HoldReasons\(\s*setOf\(\s*io\.github\.loopholetv\.setup\.HoldReasons\.Reason\.KIDS""").findAll(container).count())
    }
}
