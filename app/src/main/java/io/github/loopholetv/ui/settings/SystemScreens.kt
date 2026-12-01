package io.github.loopholetv.ui.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

/** Opens a system screen for this app; the message says so when this TV has no such screen. */
internal fun openScreen(context: Context, action: String): String? {
    val intent = Intent(action, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return try {
        context.startActivity(intent)
        null
    } catch (_: ActivityNotFoundException) {
        RC_NO_SCREEN
    } catch (_: SecurityException) {
        RC_NO_SCREEN
    }
}

/** The two permissions are changed in system screens: read them again when this one is back. */
@Composable
internal fun ReadPermissionsOnResume(vm: SettingsViewModel) {
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) vm.refreshPermissions() }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
}
