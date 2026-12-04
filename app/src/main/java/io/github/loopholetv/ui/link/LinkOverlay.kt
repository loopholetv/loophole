package io.github.loopholetv.ui.link

import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import io.github.loopholetv.i18n.resolve
import io.github.loopholetv.link.LinkState
import io.github.loopholetv.link.LinkView
import io.github.loopholetv.link.message
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import io.github.loopholetv.ui.common.DialogCard
import io.github.loopholetv.ui.common.RequestFocusOnOpen
import io.github.loopholetv.ui.theme.Tokens
import io.github.loopholetv.ui.cast.BACK_KEYS
import io.github.loopholetv.ui.cast.VOLUME_KEYS
import io.github.loopholetv.ui.setup.CodePad
import io.github.loopholetv.ui.setup.DONE_SHOWS_MS
import io.github.loopholetv.ui.setup.Done
import io.github.loopholetv.ui.setup.FocusBackOnClose
import io.github.loopholetv.ui.setup.OK_KEYS
import io.github.loopholetv.ui.setup.Working
import io.github.loopholetv.ui.setup.digitFor
import io.github.loopholetv.ui.settings.focusSoon
import io.github.loopholetv.ui.theme.LoopholeDialog
import io.github.loopholetv.ui.theme.OverlayTheme
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import io.github.loopholetv.R

/** The link screens' window, for tests. */
internal const val LINK_OVERLAY_TAG = "link-overlay"

/**
 * Between [link] and the link screens, which show over everything: what to show ([shown], null
 * for nothing), the code pad, and the remote while a screen shows ([onKey]).
 *
 * A result goes after [doneShowsMs], or on OK or Back. A wrong code empties the pad. Call [run]
 * for as long as the screens can show.
 */
class LinkScreenModel(
    private val link: LinkView,
    private val doneShowsMs: Long = DONE_SHOWS_MS,
) {
    val pad = CodePad(onCode = { link.submitCode(it) }, onCancel = { link.cancel() })

    private val _shown = MutableStateFlow(visible(link.state.value))
    val shown: StateFlow<LinkState?> = _shown.asStateFlow()

    /** The code entry the pad last belonged to. */
    private var lastEntry: LinkState.EnteringCode? = null

    /** Keys pressed while a screen showed: only their release acts. */
    private val pressed = mutableSetOf<Int>()

    private fun visible(state: LinkState): LinkState? = state.takeUnless { it is LinkState.Idle }

    suspend fun run(): Unit = coroutineScope {
        launch { link.state.collect { _shown.value = visible(it) } }
        link.state.collectLatest { state ->
            arrived(state)
            if (state is LinkState.Done || state is LinkState.Failed) {
                delay(doneShowsMs)
                dismiss(state)
            }
        }
    }

    private fun arrived(state: LinkState) {
        // A key held across a change of screen must not act on the new one.
        pressed.clear()
        if (state is LinkState.EnteringCode) {
            val last = lastEntry
            lastEntry = state
            if (last == null || last.peerName != state.peerName) pad.reset() else if (state.wrongCodes != last.wrongCodes) pad.clear()
        } else if (state !is LinkState.Working && state !is LinkState.Waiting) {
            lastEntry = null
        }
    }

    private fun dismiss(result: LinkState) {
        if (link.state.value !== result) return
        pressed.clear()
        link.cancel()
    }

    /**
     * A key while a screen shows; true when taken. Volume stays with the system. Digits and D-pad
     * moves act when pressed; OK and Back when released, and only after a press seen here, so a key
     * held from the screen underneath does nothing.
     */
    fun onKey(keyCode: Int, down: Boolean, repeatCount: Int): Boolean {
        if (keyCode in VOLUME_KEYS) return false
        val state = visible(link.state.value)
        if (!down) {
            val seen = pressed.remove(keyCode)
            if (seen && state != null && (keyCode in OK_KEYS || keyCode in BACK_KEYS)) released(state, keyCode)
            return seen || state != null
        }
        if (state == null) return false
        if (repeatCount == 0) pressed += keyCode else if (keyCode !in pressed) return true
        if (state !is LinkState.EnteringCode) return true
        val digit = digitFor(keyCode)
        when {
            digit != null -> if (repeatCount == 0) pad.type(digit)
            keyCode == KeyEvent.KEYCODE_DPAD_UP -> pad.move(0, -1)
            keyCode == KeyEvent.KEYCODE_DPAD_DOWN -> pad.move(0, 1)
            keyCode == KeyEvent.KEYCODE_DPAD_LEFT -> pad.move(-1, 0)
            keyCode == KeyEvent.KEYCODE_DPAD_RIGHT -> pad.move(1, 0)
        }
        return true
    }

    private fun released(state: LinkState, keyCode: Int) {
        val back = keyCode in BACK_KEYS
        when (state) {
            is LinkState.Requested -> Unit
            is LinkState.ShowingCode -> link.cancel()
            is LinkState.EnteringCode -> if (back) pad.back() else pad.press()
            LinkState.Working, LinkState.Waiting -> if (back) link.cancel()
            is LinkState.Done, is LinkState.Failed -> dismiss(state)
            LinkState.Idle -> Unit
        }
    }
}

/**
 * The link screens over the whole app, whatever is on: the code to show, the code to type, the
 * link under way and its result. A window of its own above every screen and panel, with the
 * remote to themselves while they show. Hidden while [hidden] (picture-in-picture). [selfName] is
 * this TV's name as the other TVs see it.
 *
 * However a link ends, the remote goes back to the screen underneath once the screens close;
 * [screenHasFocus] says whether something on that screen has focus.
 */
@Composable
fun LinkOverlay(
    link: LinkView,
    selfName: () -> String,
    hidden: Boolean,
    screenHasFocus: () -> Boolean = { true },
) {
    val model = remember(link) { LinkScreenModel(link) }
    LaunchedEffect(model) { model.run() }
    val shown = model.shown.collectAsState().value
    val showing = shown != null && !hidden
    FocusBackOnClose(showing, screenHasFocus)
    if (!showing) return
    // Another TV's request is only a small card: the full screen and the code wait for the person's yes.
    if (shown is LinkState.Requested) {
        LinkRequestCard(shown, onShow = link::showCode, onNotNow = link::decline)
        return
    }
    LoopholeDialog(
        onDismissRequest = {},
        properties = DialogProperties(
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        val focus = remember { FocusRequester() }
        LaunchedEffect(Unit) { focusSoon(focus) }
        Box(
            Modifier
                .fillMaxSize()
                .testTag(LINK_OVERLAY_TAG)
                .focusRequester(focus)
                .focusable()
                .onPreviewKeyEvent { e ->
                    val down = e.type == KeyEventType.KeyDown
                    if (!down && e.type != KeyEventType.KeyUp) return@onPreviewKeyEvent false
                    model.onKey(e.nativeKeyEvent.keyCode, down, e.nativeKeyEvent.repeatCount)
                },
        ) {
            LinkContent(shown, model.pad, selfName())
        }
    }
}

/** One link screen for [state], full screen. */
@Composable
fun LinkContent(state: LinkState, pad: CodePad, selfName: String) {
    OverlayTheme {
        Box(
            // Nearly opaque: text underneath must not show through the screen's own.
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.98f)).padding(horizontal = 48.dp, vertical = 32.dp),
            contentAlignment = Alignment.Center,
        ) {
            when (state) {
                is LinkState.ShowingCode -> LinkCodeScreen(state.peerName, selfName, state.code, state.leavesGroup)
                is LinkState.EnteringCode -> LinkEntryScreen(state.peerName, state.wrongCodes, pad, state.otherLeaves)
                is LinkState.Requested -> Unit
                LinkState.Working -> Working(stringResource(R.string.link_working))
                LinkState.Waiting -> Working(stringResource(R.string.link_waiting_other_tv))
                is LinkState.Done -> Done(stringResource(R.string.link_done, state.peerName))
                is LinkState.Failed -> Done(state.reason.message().resolve())
                LinkState.Idle -> Unit
            }
        }
    }
}

/** "<TV> wants to link with this TV": a small card in a window of its own; Back is "Not now". */
@Composable
fun LinkRequestCard(state: LinkState.Requested, onShow: () -> Unit, onNotNow: () -> Unit) {
    val focus = remember { FocusRequester() }
    DialogCard(onDismiss = onNotNow) { LinkRequestBody(state, onShow, onNotNow, focus) }
    RequestFocusOnOpen(focus)
}

/** What [LinkRequestCard] says and offers; [notNowFocus] is the remote's starting point. */
@Composable
internal fun LinkRequestBody(state: LinkState.Requested, onShow: () -> Unit, onNotNow: () -> Unit, notNowFocus: FocusRequester) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            stringResource(R.string.link_wants_to_link, state.peerName),
            style = MaterialTheme.typography.titleMedium,
            color = Tokens.OnBackground,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        if (state.leavesGroup) {
            Text(
                stringResource(R.string.link_leave_group),
                style = MaterialTheme.typography.bodyMedium,
                color = Tokens.Muted,
                maxLines = 2,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 8.dp)) {
            // Not now is where the remote starts: an OK pressed for something else must not show a code.
            Button(onClick = onShow) { Text(stringResource(R.string.link_show_code_action)) }
            Button(onClick = onNotNow, modifier = Modifier.focusRequester(notNowFocus)) { Text(stringResource(R.string.link_not_now_action)) }
        }
    }
}
