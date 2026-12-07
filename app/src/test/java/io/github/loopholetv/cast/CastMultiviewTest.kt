package io.github.loopholetv.cast

import io.github.loopholetv.i18n.EnglishTexts
import io.github.loopholetv.i18n.resolve
import io.github.loopholetv.record.StartDecision
import io.github.loopholetv.record.StreamUse
import io.github.loopholetv.record.Use
import io.github.loopholetv.record.decideStart
import io.github.loopholetv.ui.player.QuickItem
import io.github.loopholetv.ui.player.QuickValues
import io.github.loopholetv.ui.player.quickEntries
import io.github.loopholetv.ui.player.quickItems
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CastMultiviewTest {
    private val host = "p1.example.test"

    @Test fun noMultiviewWhileCasting() {
        val items = quickItems(false, multiview = true)
        val casting = quickEntries(items, QuickValues(casting = true)).first { it.item == QuickItem.MULTIVIEW }
        // The tile stays, with its reason, so choosing it can only show that text.
        assertEquals("Stop casting first", casting.value?.resolve(EnglishTexts))
        val idle = quickEntries(items, QuickValues()).first { it.item == QuickItem.MULTIVIEW }
        assertNull(idle.value)
    }

    @Test fun castStartedAfterLeavingTheGridWorksAsBefore() {
        // With the grid gone the provider's use is the cast's again, and a recording asks about that.
        assertEquals(StartDecision.Warn(Use.CAST), decideStart(host, 1, listOf(StreamUse(host, Use.CAST, 1)), 2))
        // While a picture is up it is the picture that holds the provider.
        assertEquals(StartDecision.Warn(Use.MULTIVIEW), decideStart(host, 1, listOf(StreamUse(host, Use.MULTIVIEW, 1)), 2))
    }
}
