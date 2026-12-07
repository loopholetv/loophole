package io.github.loopholetv

import androidx.test.core.app.ApplicationProvider
import io.github.loopholetv.multiview.MultiviewController
import io.github.loopholetv.multiview.releaseGridOnStop
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

/** Leaving the app reads the optional grid and builds nothing when Multiview was never chosen. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class MainActivityMultiviewTest {
    @After fun settleUi() = settleMainLooper()

    @Test fun onStopWithNoGridBuiltReadsTheAccessorAndDoesNothingElse() = runTest {
        var reads = 0
        releaseGridOnStop({ reads++; null }, backgroundScope)
        assertEquals(1, reads)
    }

    @Test fun onStopWithNoGridBuiltIsTheOldOnStop() {
        val app = ApplicationProvider.getApplicationContext<LoopholeApp>()
        assertNull(app.container.multiviewIfBuilt())

        val activity = Robolectric.buildActivity(MainActivity::class.java).setup()
        activity.pause().stop()
        // Nothing of Multiview was built to be released.
        assertNull(app.container.multiviewIfBuilt())
        activity.destroy()
    }

    @Test fun onStopWithAGridBuiltLeavesItBuiltAndEmpty() {
        val app = ApplicationProvider.getApplicationContext<LoopholeApp>()
        val grid: MultiviewController = app.container.multiview
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup()
        activity.pause().stop()
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertNotNull(app.container.multiviewIfBuilt())
        assertEquals(0, grid.ui.value.tiles.size)
        activity.destroy()
    }
}
