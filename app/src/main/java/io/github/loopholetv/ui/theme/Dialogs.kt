package io.github.loopholetv.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.navigation.NamedNavArgument
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.dialog
import io.github.loopholetv.i18n.ProvideAppLocale

/**
 * A dialog window with the app's language and text scale. A dialog's window starts from the
 * system's configuration and density, so every dialog opens through this (or [appDialog]) rather
 * than [Dialog] directly.
 */
@Composable
fun LoopholeDialog(
    onDismissRequest: () -> Unit,
    properties: DialogProperties = DialogProperties(),
    content: @Composable () -> Unit,
) {
    Dialog(onDismissRequest = onDismissRequest, properties = properties) { DialogLocals(content) }
}

/** A navigation dialog destination with the app's language and text scale (see [LoopholeDialog]). */
fun NavGraphBuilder.appDialog(
    route: String,
    arguments: List<NamedNavArgument> = emptyList(),
    dialogProperties: DialogProperties = DialogProperties(),
    content: @Composable (NavBackStackEntry) -> Unit,
) {
    dialog(route = route, arguments = arguments, dialogProperties = dialogProperties) { DialogLocals { content(it) } }
}

/** Re-applies, in a dialog's own window, what the window does not inherit from the screen. */
@Composable
private fun DialogLocals(content: @Composable () -> Unit) {
    ProvideAppLocale(LocalAppearance.current.language) { ProvideTextScale(content) }
}
