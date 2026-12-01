package io.github.loopholetv.system

import android.app.Application
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import io.github.loopholetv.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class OpenLoopholeTest {
    private val boot = Intent.ACTION_BOOT_COMPLETED

    @Test
    fun bootOpensOnlyOnBootCompleted() {
        assertTrue(shouldOpenOnBoot(boot, enabled = true, sdk = 28, canOverlay = false))
        assertFalse(shouldOpenOnBoot(Intent.ACTION_MY_PACKAGE_REPLACED, enabled = true, sdk = 28, canOverlay = true))
        assertFalse(shouldOpenOnBoot(Intent.ACTION_TIME_CHANGED, enabled = true, sdk = 28, canOverlay = true))
        assertFalse(shouldOpenOnBoot(null, enabled = true, sdk = 28, canOverlay = true))
    }

    @Test
    fun bootOffDoesNothing() {
        assertFalse(shouldOpenOnBoot(boot, enabled = false, sdk = 28, canOverlay = true))
    }

    @Test
    fun api29WithoutOverlayDoesNothing() {
        assertTrue(needsOverlayToOpen(sdk = 29, canOverlay = false))
        assertFalse(needsOverlayToOpen(sdk = 29, canOverlay = true))
        assertFalse(shouldOpenOnBoot(boot, enabled = true, sdk = 29, canOverlay = false))
        assertTrue(shouldOpenOnBoot(boot, enabled = true, sdk = 29, canOverlay = true))
        assertFalse(shouldOpenOnWake(Intent.ACTION_SCREEN_ON, enabled = true, activityStarted = false, sdk = 34, canOverlay = false))
    }

    @Test
    fun api28OpensWithoutOverlay() {
        assertFalse(needsOverlayToOpen(sdk = 28, canOverlay = false))
        assertTrue(shouldOpenOnBoot(boot, enabled = true, sdk = 28, canOverlay = false))
        assertTrue(shouldOpenOnWake(Intent.ACTION_SCREEN_ON, enabled = true, activityStarted = false, sdk = 28, canOverlay = false))
    }

    @Test
    fun wakeOpensForScreenOnAndDreamingStopped() {
        assertTrue(shouldOpenOnWake(Intent.ACTION_SCREEN_ON, enabled = true, activityStarted = false, sdk = 28, canOverlay = false))
        assertTrue(shouldOpenOnWake(Intent.ACTION_DREAMING_STOPPED, enabled = true, activityStarted = false, sdk = 34, canOverlay = true))
        assertFalse(shouldOpenOnWake(Intent.ACTION_SCREEN_OFF, enabled = true, activityStarted = false, sdk = 28, canOverlay = true))
        assertFalse(shouldOpenOnWake(boot, enabled = true, activityStarted = false, sdk = 28, canOverlay = true))
        assertFalse(shouldOpenOnWake(Intent.ACTION_SCREEN_ON, enabled = false, activityStarted = false, sdk = 28, canOverlay = true))
    }

    @Test
    fun wakeWhileStartedDoesNothing() {
        assertFalse(shouldOpenOnWake(Intent.ACTION_SCREEN_ON, enabled = true, activityStarted = true, sdk = 28, canOverlay = true))
    }

    @Test
    fun openLoopholeStartsMainActivityInNewTask() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        openLoophole(app)
        val started = shadowOf(app).nextStartedActivity
        assertNotNull(started)
        assertEquals(MainActivity::class.java.name, started.component?.className)
        assertTrue(started.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    @Test
    fun wakeReceiverRegisteredForBothActions() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val registered = shadowOf(app).registeredReceivers.filter { it.broadcastReceiver is WakeReceiver }
        assertEquals(1, registered.size)
        val filter = registered.single().intentFilter
        assertTrue(filter.hasAction(Intent.ACTION_SCREEN_ON))
        assertTrue(filter.hasAction(Intent.ACTION_DREAMING_STOPPED))
        assertEquals(2, filter.countActions())
    }

    @Test
    fun wakeIgnoresTheScreensaverEndingIntoStandby() {
        assertFalse(
            shouldOpenOnWake(Intent.ACTION_DREAMING_STOPPED, enabled = true, activityStarted = false, sdk = 28, canOverlay = true, interactive = false),
        )
        assertFalse(
            shouldOpenOnWake(Intent.ACTION_SCREEN_ON, enabled = true, activityStarted = false, sdk = 28, canOverlay = true, interactive = false),
        )
        assertTrue(
            shouldOpenOnWake(Intent.ACTION_DREAMING_STOPPED, enabled = true, activityStarted = false, sdk = 28, canOverlay = true, interactive = true),
        )
    }

    @Test
    fun interactiveFollowsThePowerManager() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val power = app.getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager
        shadowOf(power).turnScreenOn(false)
        assertFalse(isInteractive(app))
        shadowOf(power).turnScreenOn(true)
        assertTrue(isInteractive(app))
    }

    @Test
    fun aRefusedRegistrationDoesNotThrow() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val refusing = object : android.content.ContextWrapper(app) {
            override fun registerReceiver(r: android.content.BroadcastReceiver?, f: android.content.IntentFilter?): Intent? =
                throw SecurityException("refused")
            override fun registerReceiver(r: android.content.BroadcastReceiver?, f: android.content.IntentFilter?, flags: Int): Intent? =
                throw SecurityException("refused")
            override fun registerReceiver(
                r: android.content.BroadcastReceiver?, f: android.content.IntentFilter?, p: String?, h: android.os.Handler?,
            ): Intent? = throw SecurityException("refused")
            override fun registerReceiver(
                r: android.content.BroadcastReceiver?, f: android.content.IntentFilter?, p: String?, h: android.os.Handler?, flags: Int,
            ): Intent? = throw SecurityException("refused")
        }
        registerWakeReceiver(refusing)
    }
}
