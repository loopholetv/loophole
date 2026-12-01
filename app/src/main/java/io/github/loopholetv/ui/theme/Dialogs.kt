package io.github.loopholetv.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.navigation.NamedNavArgument
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.dialog

/**
 * A dialog window with the app's text scale. A dialog's window starts from the system density,
 * so every dialog opens through this (or [appDialog]) rather than [Dialog] directly.
 */
@Composable
fun LoopholeDialog(
    onDismissRequest: () -> Unit,
    properties: DialogProperties = DialogProperties(),
    content: @Composable () -> Unit,
) {
    Dialog(onDismissRequest = onDismissRequest, properties = properties) { ProvideTextScale(content) }
}

/** A navigation dialog destination with the app's text scale (see [LoopholeDialog]). */
fun NavGraphBuilder.appDialog(
    route: String,
    arguments: List<NamedNavArgument> = emptyList(),
    dialogProperties: DialogProperties = DialogProperties(),
    content: @Composable (NavBackStackEntry) -> Unit,
) {
    dialog(route = route, arguments = arguments, dialogProperties = dialogProperties) { ProvideTextScale { content(it) } }
}
