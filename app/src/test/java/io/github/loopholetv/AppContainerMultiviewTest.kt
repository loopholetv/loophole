package io.github.loopholetv

import androidx.test.core.app.ApplicationProvider
import io.github.loopholetv.data.db.channel
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AppContainerMultiviewTest {
    private val container get() = ApplicationProvider.getApplicationContext<LoopholeApp>().container

    @Test fun multiviewIfBuiltIsNullBeforeTheItemIsChosen() {
        assertNull(container.multiviewIfBuilt())
    }

    @Test fun playingAChannelNeverBuildsMultiview() {
        val c = container
        c.playback.play(channel(1, "k", 1, name = "A").copy(id = 1))
        // The count of streams reads the grid through the optional accessor only.
        kotlinx.coroutines.runBlocking { c.streamUses.current() }
        assertNull(c.multiviewIfBuilt())
    }

    @Test fun onceChosenTheGridIsBuiltOnceAndCountsNothingYet() {
        val c = container
        val built = c.multiview
        assertSame(built, c.multiviewIfBuilt())
        assertSame(built, c.multiview)
        assertTrue(built.uses().isEmpty())
        assertNotNull(built.ui.value)
    }

    @Test fun openingTheQuickMenuNeverBuildsMultiview() {
        val c = container
        // The tiles the menu lists, their entries and their lists read nothing of the grid.
        val items = io.github.loopholetv.ui.player.quickItems(pipSupported = false, multiview = true)
        io.github.loopholetv.ui.player.quickEntries(items, io.github.loopholetv.ui.player.QuickValues(casting = true))
        assertTrue(io.github.loopholetv.ui.player.QuickItem.MULTIVIEW in items)
        assertNull(c.multiviewIfBuilt())
        // Only the grid's own screen builds it, once it is chosen.
        c.multiview
        assertNotNull(c.multiviewIfBuilt())
    }
}
