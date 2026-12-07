package io.github.loopholetv.multiview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DecoderBudgetTest {

    private fun env(
        hint: Int? = null,
        lowRam: Boolean = false,
        heap: Int = 256,
        api: Int = 34,
        fullHd: Boolean? = null,
    ) = DecoderEnv(hint, lowRam, heap, api, fullHd)

    @Test fun instanceHintSetsTheEstimate() {
        assertEquals(4, DecoderBudget(env(hint = 6)).estimate)
        assertEquals(3, DecoderBudget(env(hint = 3)).estimate)
        assertEquals(1, DecoderBudget(env(hint = 1)).estimate)
    }

    @Test fun unknownHintFallsBackToFour() {
        assertEquals(4, DecoderBudget(env(hint = null)).estimate)
    }

    @Test fun lowRamAllowsAtMostTwo() {
        assertEquals(2, DecoderBudget(env(hint = 6, lowRam = true)).estimate)
        assertEquals(1, DecoderBudget(env(hint = 1, lowRam = true)).estimate)
    }

    @Test fun smallHeapClassAllowsAtMostTwo() {
        assertEquals(2, DecoderBudget(env(hint = 6, heap = 191)).estimate)
        assertEquals(4, DecoderBudget(env(hint = 6, heap = 192)).estimate)
    }

    @Test fun performancePointsNotCoveringFullHdAllowTwo() {
        assertEquals(2, DecoderBudget(env(hint = 6, fullHd = false)).estimate)
        assertEquals(4, DecoderBudget(env(hint = 6, fullHd = true)).estimate)
    }

    @Test fun noPerformancePointsBeforeApi29IsNoInformation() {
        assertEquals(4, DecoderBudget(env(hint = 6, api = 28, fullHd = false)).estimate)
        assertEquals(4, DecoderBudget(env(hint = 6, api = 34, fullHd = null)).estimate)
    }

    @Test fun performancePointsAloneNeverSizeAGrid() {
        assertEquals(1, DecoderBudget(env(hint = 1, fullHd = true)).estimate)
    }

    @Test fun estimateIsClampedOneToFour() {
        assertEquals(1, DecoderBudget(env(hint = 0)).estimate)
        assertEquals(1, DecoderBudget(env(hint = -3)).estimate)
        assertEquals(4, DecoderBudget(env(hint = 64)).estimate)
    }

    @Test fun capStartsAtTheEstimate() {
        assertEquals(3, DecoderBudget(env(hint = 3)).cap)
    }

    @Test fun failureSetsTheCapToKMinusOne() {
        val budget = DecoderBudget(env(hint = 4))
        budget.learnFailure(decoderHoldingTiles = 3)
        assertEquals(2, budget.cap)
        val single = DecoderBudget(env(hint = 4))
        single.learnFailure(decoderHoldingTiles = 1)
        assertEquals(1, single.cap)
        single.learnFailure(decoderHoldingTiles = 0)
        assertEquals(1, single.cap)
    }

    @Test fun failureCountsTheFailedTileToo() {
        // Three tiles held a decoder when the third one failed: two pictures were working.
        val budget = DecoderBudget(env(hint = 4))
        budget.learnFailure(decoderHoldingTiles = 3)
        assertTrue(budget.mayAdd(1))
        assertFalse(budget.mayAdd(2))
    }

    @Test fun aLaterFailureNeverRaisesTheCap() {
        val budget = DecoderBudget(env(hint = 4))
        budget.learnFailure(decoderHoldingTiles = 2)
        budget.learnFailure(decoderHoldingTiles = 4)
        assertEquals(1, budget.cap)
    }

    @Test fun mayAddFollowsTheCap() {
        val budget = DecoderBudget(env(hint = 2))
        assertTrue(budget.mayAdd(0))
        assertTrue(budget.mayAdd(1))
        assertFalse(budget.mayAdd(2))
        assertFalse(budget.mayAdd(3))
    }

    @Test fun perTileMaxVideoIsHdForTwoAndSdForFour() {
        val budget = DecoderBudget(env())
        assertEquals(1280 to 720, budget.perTileMaxVideo(2))
        assertEquals(960 to 540, budget.perTileMaxVideo(3))
        assertEquals(960 to 540, budget.perTileMaxVideo(4))
    }
}
