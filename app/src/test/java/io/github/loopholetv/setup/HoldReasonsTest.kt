package io.github.loopholetv.setup

import io.github.loopholetv.setup.HoldReasons.Reason
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HoldReasonsTest {
    @Test fun eachReasonIsClearedOnlyByItsOwner() {
        val h = HoldReasons()
        assertFalse(h.held)
        h.set(Reason.PICKER, true)
        h.set(Reason.PIP, true)
        h.set(Reason.PIP, false)
        assertTrue("clearing one reason keeps another", h.held)
        h.set(Reason.PICKER, false)
        assertFalse(h.held)
    }

    @Test fun aHomeAndReturnCannotClearThePickerHold() {
        val h = HoldReasons()
        h.set(Reason.PICKER, true)
        // What the activity does on resume: only its own reason.
        h.set(Reason.PIP, false)
        assertTrue(h.has(Reason.PICKER))
    }

    @Test fun toStringShowsACountOnly() {
        val h = HoldReasons().apply { set(Reason.KIDS, true) }
        assertTrue("count=1" in h.toString())
    }
}
