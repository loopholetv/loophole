package io.github.loopholetv.ui.nav

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import io.github.loopholetv.R
import io.github.loopholetv.i18n.rememberTexts

enum class ExitDecision { SHOW_HINT, EXIT }

/** "Press Back again to exit": a second Back within [windowMs] of the first exits. */
class ExitConfirm(private val windowMs: Long = 2_000, private val clock: () -> Long) {
    private var lastHintAt: Long? = null

    fun onBack(): ExitDecision {
        val now = clock()
        val last = lastHintAt
        return if (last != null && now - last <= windowMs) {
            lastHintAt = null
            ExitDecision.EXIT
        } else {
            lastHintAt = now
            ExitDecision.SHOW_HINT
        }
    }
}

/**
 * The first screen's Back with the confirm-exit option on: the first press says "press Back again", a second one
 * within the window leaves the app. With the option off ([enabled] false) Back is left to the system.
 */
@Composable
fun ConfirmExitBackHandler(enabled: Boolean) {
    val context = LocalContext.current
    val texts = rememberTexts()
    val exit = remember { ExitConfirm(clock = SystemClock::uptimeMillis) }
    BackHandler(enabled = enabled) {
        when (exit.onBack()) {
            ExitDecision.SHOW_HINT ->
                Toast.makeText(context, texts.get(R.string.common_press_back_again), Toast.LENGTH_SHORT).show()
            ExitDecision.EXIT -> context.findActivity()?.finish()
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
