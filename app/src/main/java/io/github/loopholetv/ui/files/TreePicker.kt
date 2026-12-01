package io.github.loopholetv.ui.files

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext

/**
 * Launches the system folder picker. With [persist] the read and write grant is kept across
 * restarts; without it the grant lasts only while the app does. [onNoPicker] is called when this TV
 * has none (many ship without one): nothing is changed then. A cancelled pick is ignored.
 */
@Composable
internal fun rememberTreePicker(onPicked: (Uri) -> Unit, onNoPicker: () -> Unit, persist: Boolean): () -> Unit {
    val context = LocalContext.current
    val picked by rememberUpdatedState(onPicked)
    val noPicker by rememberUpdatedState(onNoPicker)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            if (persist) {
                runCatching {
                    context.contentResolver.takePersistableUriPermission(
                        uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                    )
                }
            }
            picked(uri)
        }
    }
    return remember(launcher) {
        {
            launchOrFallback(
                available = isTreePickerAvailable(context.packageManager),
                launch = { launcher.launch(null) },
                onUnavailable = { noPicker() },
            )
        }
    }
}
