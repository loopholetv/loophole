package io.github.loopholetv.multiview

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class ReadDecoderEnvTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test @Config(sdk = [25])
    fun belowApi29CoverageIsNoInformationEvenWhenTheLookupHasSome() {
        val env = readDecoderEnv(context, lookup = { DecoderFacts(3, coversFullHd30 = false) })
        assertEquals(25, env.api)
        assertNull(env.coversFullHd30)
        assertEquals(3, env.maxInstancesForMime)
    }

    @Test @Config(sdk = [29])
    fun onApi29CoverageIsPassedThrough() {
        val env = readDecoderEnv(context, lookup = { DecoderFacts(2, coversFullHd30 = false) })
        assertEquals(29, env.api)
        assertEquals(false, env.coversFullHd30)
        assertEquals(2, env.maxInstancesForMime)
    }

    @Test @Config(sdk = [25])
    fun noHardwareDecoderListedFallsBackToSaneValues() {
        val env = readDecoderEnv(context, lookup = { null })
        assertNull(env.maxInstancesForMime)
        assertNull(env.coversFullHd30)
        assertTrue(env.heapClassMb > 0)
        assertTrue(DecoderBudget(env).estimate in 1..4)
    }

    @Test @Config(sdk = [25])
    fun theDeviceQueryBelowApi29NeverTouchesPerformancePoints() {
        // PerformancePoint does not exist in this SDK's framework: touching it would throw.
        val env = readDecoderEnv(context)
        assertNull(env.coversFullHd30)
        assertTrue(DecoderBudget(env).estimate in 1..4)
    }

    @Test @Config(sdk = [29])
    fun theDeviceQueryOnApi29NeverThrows() {
        val env = readDecoderEnv(context)
        assertTrue(DecoderBudget(env).estimate in 1..4)
    }
}
