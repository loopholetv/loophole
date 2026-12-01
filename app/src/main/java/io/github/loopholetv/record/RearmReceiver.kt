package io.github.loopholetv.record

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import io.github.loopholetv.system.canDrawOverlays
import io.github.loopholetv.system.openLoophole
import io.github.loopholetv.system.shouldOpenOnBoot

/** After a boot, an app update or a clock or time zone change: recover what was running, then set the alarms again. */
class RearmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in HANDLED) return
        val action = intent.action
        runAsync(context, "REARM") { app ->
            openThenRearm(
                action = action,
                enabled = { app.container.settingsStore.current().openOnBoot },
                sdk = Build.VERSION.SDK_INT,
                canOverlay = canDrawOverlays(context),
                open = { openLoophole(context) },
                rearm = app.container::recoverAndRearm,
            )
        }
    }

    private companion object {
        val HANDLED = setOf(
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED,
        )
    }
}

/**
 * Opens Loophole after a boot when the setting asks for it, then sets the alarms again. The open comes
 * first so that a failure while recovering the recordings never keeps the TV from opening.
 */
internal suspend fun openThenRearm(
    action: String?,
    enabled: suspend () -> Boolean,
    sdk: Int,
    canOverlay: Boolean,
    open: () -> Unit,
    rearm: suspend () -> Unit,
) {
    if (shouldOpenOnBoot(action, action == Intent.ACTION_BOOT_COMPLETED && enabled(), sdk, canOverlay)) open()
    rearm()
}
