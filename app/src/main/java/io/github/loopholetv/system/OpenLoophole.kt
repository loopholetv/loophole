package io.github.loopholetv.system

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import io.github.loopholetv.LoopholeApp
import io.github.loopholetv.MainActivity

/** From Android 10 an app in the background may open a screen only with "Display over other apps". */
internal fun needsOverlayToOpen(sdk: Int, canOverlay: Boolean): Boolean = sdk >= 29 && !canOverlay

/** Whether the broadcast [action] should open Loophole because the TV has started. */
internal fun shouldOpenOnBoot(action: String?, enabled: Boolean, sdk: Int, canOverlay: Boolean): Boolean =
    action == Intent.ACTION_BOOT_COMPLETED && enabled && !needsOverlayToOpen(sdk, canOverlay)

/**
 * Whether the broadcast [action] should open Loophole because the TV has woken; never while it is already open.
 * The screensaver also ends as the TV goes to standby, so the TV must be [interactive] (awake).
 */
internal fun shouldOpenOnWake(
    action: String?,
    enabled: Boolean,
    activityStarted: Boolean,
    sdk: Int,
    canOverlay: Boolean,
    interactive: Boolean = true,
): Boolean = (action == Intent.ACTION_SCREEN_ON || action == Intent.ACTION_DREAMING_STOPPED) &&
    enabled && interactive && !activityStarted && !needsOverlayToOpen(sdk, canOverlay)

internal fun canDrawOverlays(context: Context): Boolean = Settings.canDrawOverlays(context)

/** Brings Loophole to the front. A refusal from the system is ignored, and nothing is logged. */
internal fun openLoophole(context: Context) {
    val intent = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(intent)
    } catch (_: Exception) {
    }
}

/** Whether the TV is awake (true when that can't be told). */
internal fun isInteractive(context: Context): Boolean =
    (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive ?: true

/** Opens Loophole when the screen turns on or the screensaver ends, if the setting is on and the TV is awake. */
internal class WakeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val container = (context.applicationContext as? LoopholeApp)?.container ?: return
        val open = shouldOpenOnWake(
            action = intent.action,
            enabled = container.settingsSnapshot.current.openOnWake,
            activityStarted = container.activityStarted,
            sdk = Build.VERSION.SDK_INT,
            canOverlay = canDrawOverlays(context),
            interactive = isInteractive(context),
        )
        if (open) openLoophole(context)
    }
}

/** These broadcasts reach only a receiver registered at run time, so this is called from the application's start. */
internal fun registerWakeReceiver(app: Context) {
    val filter = IntentFilter().apply {
        addAction(Intent.ACTION_SCREEN_ON)
        addAction(Intent.ACTION_DREAMING_STOPPED)
    }
    // A refusal only loses the feature; it must never stop the application starting.
    try {
        ContextCompat.registerReceiver(app, WakeReceiver(), filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    } catch (_: Exception) {
    }
}
