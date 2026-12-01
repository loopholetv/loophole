package io.github.loopholetv.record

import android.content.Intent
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RearmReceiverTest {
    private val log = ArrayList<String>()

    private fun run(action: String, enabled: Boolean, rearm: suspend () -> Unit) = runBlocking {
        openThenRearm(action, { enabled }, sdk = 28, canOverlay = true, open = { log += "open" }, rearm = { log += "rearm"; rearm() })
    }

    @Test fun bootOpensThenRearms() {
        run(Intent.ACTION_BOOT_COMPLETED, enabled = true) {}
        assertEquals(listOf("open", "rearm"), log)
    }

    @Test fun aFailingRearmStillOpens() {
        val failure = runCatching { run(Intent.ACTION_BOOT_COMPLETED, enabled = true) { throw IllegalStateException("rearm") } }
        assertTrue(failure.isFailure)
        assertEquals(listOf("open", "rearm"), log)
    }

    @Test fun otherBroadcastsOnlyRearm() {
        run(Intent.ACTION_TIME_CHANGED, enabled = true) {}
        run(Intent.ACTION_BOOT_COMPLETED, enabled = false) {}
        assertEquals(listOf("rearm", "rearm"), log)
    }
}
