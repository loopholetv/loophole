package io.github.loopholetv.i18n

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection

/**
 * Lays [content] out left to right whatever the language: for a time axis, a digit pad or an
 * address, which read the same way in every language.
 */
@Composable
fun LeftToRight(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr, content = content)
}

/**
 * The key a list walk should act on: left and right swap in a right-to-left layout, so the key
 * that points toward the next item still does. Other keys are returned as they are.
 */
fun Key.forLayout(direction: LayoutDirection): Key = when {
    direction != LayoutDirection.Rtl -> this
    this == Key.DirectionLeft -> Key.DirectionRight
    this == Key.DirectionRight -> Key.DirectionLeft
    else -> this
}

/** [keyCode] after [forLayout], for handlers that read the platform key code. */
fun Int.keyCodeForLayout(direction: LayoutDirection): Int = when {
    direction != LayoutDirection.Rtl -> this
    this == android.view.KeyEvent.KEYCODE_DPAD_LEFT -> android.view.KeyEvent.KEYCODE_DPAD_RIGHT
    this == android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> android.view.KeyEvent.KEYCODE_DPAD_LEFT
    else -> this
}

/**
 * This style with the paragraph direction of the layout (the language), for a sentence that may
 * begin with a name from the provider: the first letter alone would make an Arabic sentence that
 * starts with a Latin name read left to right.
 */
@Composable
fun TextStyle.byLayout(): TextStyle =
    copy(textDirection = if (LocalLayoutDirection.current == LayoutDirection.Rtl) TextDirection.Rtl else TextDirection.Ltr)

/** This style with the paragraph direction taken from the text itself, so Arabic shapes and aligns right to left inside a left-to-right layout. */
fun TextStyle.byContent(): TextStyle = copy(textDirection = TextDirection.Content)
