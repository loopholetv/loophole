package io.github.loopholetv.ui.parental

import io.github.loopholetv.i18n.LeftToRight
import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import io.github.loopholetv.R
import io.github.loopholetv.data.parental.LockState
import io.github.loopholetv.data.parental.ParentalLock
import io.github.loopholetv.data.parental.PinCheck
import io.github.loopholetv.i18n.waitPinText
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.i18n.resolve
import io.github.loopholetv.ui.cast.BACK_KEYS
import io.github.loopholetv.ui.cast.VOLUME_KEYS
import io.github.loopholetv.ui.settings.focusSoon
import io.github.loopholetv.ui.setup.CODE_LENGTH
import io.github.loopholetv.ui.setup.CodePad
import io.github.loopholetv.ui.setup.FocusBackOnClose
import io.github.loopholetv.ui.setup.OK_KEYS
import io.github.loopholetv.ui.setup.PAD_CANCEL
import io.github.loopholetv.ui.setup.padGridHeight
import io.github.loopholetv.ui.setup.PadButton
import io.github.loopholetv.ui.setup.PadKeys
import io.github.loopholetv.ui.setup.Title
import io.github.loopholetv.ui.setup.digitFor
import io.github.loopholetv.ui.setup.PAD_GRID_WIDTH
import io.github.loopholetv.ui.theme.LoopholeDialog
import io.github.loopholetv.ui.theme.OverlayTheme
import io.github.loopholetv.ui.theme.Tokens
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What a PIN screen is for. */
enum class PinPurpose {
    /** Type the PIN to unlock. */
    UNLOCK,

    /** Choose a new PIN, typed twice. */
    SET,

    /** Type the current PIN, then choose a new one. */
    CHANGE,

    /** Type the PIN to leave a Kids profile; opens nothing, and never offers Forgot PIN. */
    LEAVE_KIDS,
}

internal const val PIN_OVERLAY_TAG = "pin-overlay"
internal fun pinBoxTag(index: Int) = "pin-box-$index"
internal const val FORGOT_TAG = "pin-forgot"
internal const val DOT = "•"

/**
 * Asks for a PIN on a screen of its own, shown by [PinPromptHost]. Only one screen is open at a
 * time: a second [ask] while one is showing waits until the first has finished, then shows its own.
 * Without a [PinPromptHost] in the composition an [ask] waits until its caller is cancelled.
 */
class PinPrompter(internal val lock: ParentalLock) {
    internal class Request(val purpose: PinPurpose) {
        val result = CompletableDeferred<Boolean>()
    }

    private val _current = MutableStateFlow<Request?>(null)
    internal val current: StateFlow<Request?> = _current
    private val one = Mutex()

    /**
     * Suspends until the user is done. True when the PIN was right (unlock), a new PIN was saved
     * (set, change) or the PIN was removed from "Forgot PIN?"; false when cancelled. An unlock with
     * nothing locked (no PIN, or already unlocked) is true at once.
     *
     * While a Kids profile is in use every purpose but [PinPurpose.LEAVE_KIDS] answers false at once with no pad, and
     * a pad already showing when Kids turns on ends false whatever is typed, so no caller can take a right PIN there
     * as proof. [PinPurpose.LEAVE_KIDS] is true when the PIN was typed right, or at once when there is no PIN: a
     * Kids profile protects nothing then.
     */
    suspend fun ask(purpose: PinPurpose = PinPurpose.UNLOCK): Boolean {
        if (purpose != PinPurpose.LEAVE_KIDS && lock.kids) return false
        if (purpose == PinPurpose.UNLOCK && nothingToUnlock()) return true
        return one.withLock {
            if (purpose != PinPurpose.LEAVE_KIDS && lock.kids) return@withLock false
            // The screen ahead of this one may have unlocked or removed the PIN.
            if (purpose == PinPurpose.UNLOCK && nothingToUnlock()) return@withLock true
            if (purpose == PinPurpose.LEAVE_KIDS && !lock.hasPin()) return@withLock true
            val request = Request(purpose)
            _current.value = request
            try {
                request.result.await() && (purpose == PinPurpose.LEAVE_KIDS || !lock.kids)
            } finally {
                _current.value = null
            }
        }
    }

    /** Sets a PIN when there is none, otherwise asks for it. False at once in a Kids profile. */
    suspend fun ensurePinThen(): Boolean {
        if (lock.kids) return false
        return ask(if (lock.hasPin()) PinPurpose.UNLOCK else PinPurpose.SET)
    }

    private fun nothingToUnlock() = lock.state.value.let { it is LockState.Unlocked || it is LockState.NoPin }
}

val LocalPinPrompter = staticCompositionLocalOf<PinPrompter> { error("No PinPrompter provided") }

private enum class Step { CURRENT, ENTER, CHOOSE, AGAIN }

/**
 * One PIN screen's state and keys. The digits are only ever drawn as dots and are not logged or kept
 * beyond the entry in progress (the first of two entries is held until the second is typed).
 */
internal class PinPromptModel(
    private val purpose: PinPurpose,
    private val lock: ParentalLock,
    private val scope: CoroutineScope,
    private val finish: (Boolean) -> Unit,
) {
    private var step by mutableStateOf(
        when (purpose) {
            PinPurpose.UNLOCK, PinPurpose.LEAVE_KIDS -> Step.ENTER
            PinPurpose.SET -> Step.CHOOSE
            PinPurpose.CHANGE -> Step.CURRENT
        },
    )
    private var first: String? = null
    private var errorText by mutableStateOf<UiText?>(null)
    private var busy = false

    /** Seconds left of a "too many tries" wait; 0 when none. */
    var waitLeft by mutableIntStateOf(0)
        private set
    var confirming by mutableStateOf(false)
        private set

    /** The confirm's highlighted button: 0 Remove, 1 Cancel (the safe one, first). */
    var confirmFocus by mutableIntStateOf(1)
        private set
    var forgotFocused by mutableStateOf(false)
        private set

    val pad = CodePad(onCode = ::onCode, onCancel = { finish(false) })

    val title: UiText
        get() = UiText.Res(
            when (step) {
                Step.CURRENT -> R.string.parental_current_pin_title
                Step.ENTER ->
                    if (purpose == PinPurpose.LEAVE_KIDS) R.string.profile_leave_kids_prompt else R.string.parental_enter_pin_title
                Step.CHOOSE -> R.string.parental_choose_pin_title
                Step.AGAIN -> R.string.common_type_again
            },
        )

    val error: UiText? get() = if (waitLeft > 0) waitPinText(waitLeft) else errorText

    /**
     * "Forgot PIN?" is for the steps that ask for the existing PIN, never while choosing one, and never on any pad
     * while a Kids profile is in use or the last one was Kids: it would remove the PIN and every lock. The one gate.
     */
    val forgotAvailable: Boolean
        get() = (step == Step.ENTER || step == Step.CURRENT) &&
            purpose != PinPurpose.LEAVE_KIDS && !lock.kids && !lock.kidsAtExit

    fun startWait(seconds: Int) {
        waitLeft = seconds
        pad.clear()
    }

    fun tick() {
        if (waitLeft > 0) waitLeft--
    }

    /** Kids began while this screen was open: nothing but leaving Kids may still change or prove anything. */
    private val kidsOnNow get() = lock.kids && purpose != PinPurpose.LEAVE_KIDS

    /** Ends a screen that Kids has overtaken, with no result. */
    fun closeIfKids() {
        if (kidsOnNow) finish(false)
    }

    private fun onCode(code: String) {
        if (kidsOnNow) return closeIfKids()
        if (busy || waitLeft > 0) return
        errorText = null
        when (step) {
            Step.ENTER, Step.CURRENT -> verify(code)
            Step.CHOOSE -> {
                first = code
                step = Step.AGAIN
                pad.clear()
            }
            Step.AGAIN -> if (code == first) save(code) else {
                first = null
                step = Step.CHOOSE
                errorText = UiText.Res(R.string.parental_pins_mismatch)
                pad.clear()
            }
        }
    }

    private fun verify(code: String) {
        busy = true
        scope.launch {
            try {
                val checked = if (purpose == PinPurpose.LEAVE_KIDS) lock.verify(code) else lock.check(code)
                when (val r = checked) {
                    PinCheck.Ok -> if (purpose == PinPurpose.UNLOCK || purpose == PinPurpose.LEAVE_KIDS) finish(true) else {
                        step = Step.CHOOSE
                        pad.clear()
                    }
                    PinCheck.Wrong -> {
                        errorText = UiText.Res(R.string.setup_wrong_pin)
                        pad.clear()
                    }
                    is PinCheck.Wait -> startWait(r.seconds)
                }
            } finally {
                busy = false
            }
        }
    }

    private fun save(code: String) {
        if (kidsOnNow) return closeIfKids()
        busy = true
        scope.launch {
            try {
                // Kids may have begun since the key was pressed: the lock refuses too, and the pad ends false.
                finish(!kidsOnNow && lock.setPin(code))
            } finally {
                busy = false
            }
        }
    }

    private fun remove() {
        if (kidsOnNow || !forgotAvailable) {
            confirming = false
            return closeIfKids()
        }
        busy = true
        scope.launch {
            try {
                if (kidsOnNow || !forgotAvailable) {
                    finish(false)
                } else {
                    lock.removeAll()
                    finish(true)
                }
            } finally {
                busy = false
            }
        }
    }

    private fun blocked() = busy || waitLeft > 0

    private fun press() {
        if (forgotFocused && !forgotAvailable) {
            forgotFocused = false
            closeIfKids()
        } else if (forgotFocused) {
            confirming = true
            confirmFocus = 1
        } else if (!blocked() || pad.focused == PAD_CANCEL) {
            pad.press()
        }
    }

    private fun back() {
        if (confirming) confirming = false else pad.back()
    }

    private fun move(dx: Int, dy: Int) {
        when {
            confirming -> confirmFocus = if (dx != 0 || dy != 0) 1 - confirmFocus else confirmFocus
            forgotFocused -> if (dy < 0) forgotFocused = false
            dy > 0 && pad.focused == PAD_CANCEL && forgotAvailable -> forgotFocused = true
            else -> pad.move(dx, dy)
        }
    }

    private fun confirmPressed() {
        if (confirmFocus == 0) remove() else confirming = false
    }

    private val pressed = mutableSetOf<Int>()

    /**
     * A key while the screen shows; true when taken. Volume stays with the system. Digits and D-pad
     * moves act when pressed; OK and Back when released, and only after a press seen here, so a key
     * held from the screen underneath does nothing.
     */
    fun onKey(keyCode: Int, down: Boolean, repeatCount: Int): Boolean {
        if (keyCode in VOLUME_KEYS) return false
        if (!down) {
            val seen = pressed.remove(keyCode)
            if (seen && keyCode in OK_KEYS) if (confirming) confirmPressed() else press()
            if (seen && keyCode in BACK_KEYS) back()
            return true
        }
        if (repeatCount == 0) pressed += keyCode else if (keyCode !in pressed) return true
        val digit = digitFor(keyCode)
        when {
            digit != null -> if (repeatCount == 0 && !confirming && !blocked()) pad.type(digit)
            keyCode == KeyEvent.KEYCODE_DPAD_UP -> move(0, -1)
            keyCode == KeyEvent.KEYCODE_DPAD_DOWN -> move(0, 1)
            keyCode == KeyEvent.KEYCODE_DPAD_LEFT -> move(-1, 0)
            keyCode == KeyEvent.KEYCODE_DPAD_RIGHT -> move(1, 0)
        }
        return true
    }
}

/**
 * The PIN screen over everything, whatever is on: a window of its own with the remote to itself
 * while it shows. Put one above every route; [prompter] is the one whose [PinPrompter.ask] it shows.
 */
@Composable
fun PinPromptHost(
    prompter: PinPrompter = LocalPinPrompter.current,
    screenHasFocus: () -> Boolean = { true },
) {
    val request = prompter.current.collectAsState().value
    FocusBackOnClose(request != null, screenHasFocus)
    if (request == null) return
    val scope = rememberCoroutineScope()
    val model = remember(request) {
        PinPromptModel(request.purpose, prompter.lock, scope) { request.result.complete(it) }
    }
    LaunchedEffect(model) { prompter.lock.kidsState.collect { model.closeIfKids() } }
    LaunchedEffect(model.waitLeft > 0) {
        while (model.waitLeft > 0) {
            delay(WAIT_TICK_MS)
            model.tick()
        }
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
                .testTag(PIN_OVERLAY_TAG)
                .focusRequester(focus)
                .focusable()
                .onPreviewKeyEvent { e ->
                    val down = e.type == KeyEventType.KeyDown
                    if (!down && e.type != KeyEventType.KeyUp) return@onPreviewKeyEvent false
                    model.onKey(e.nativeKeyEvent.keyCode, down, e.nativeKeyEvent.repeatCount)
                }
                // Nearly opaque: what is underneath must not show through.
                .background(Color.Black.copy(alpha = 0.98f))
                .padding(horizontal = 48.dp, vertical = 32.dp),
            contentAlignment = Alignment.Center,
        ) {
            OverlayTheme { if (model.confirming) Confirm(model.confirmFocus) else Entry(model) }
        }
    }
}

private const val WAIT_TICK_MS = 1_000L

@Composable
private fun Entry(model: PinPromptModel) {
    // Laid out like the setup code screen: the title and boxes level with the digit keys.
    Row(horizontalArrangement = Arrangement.spacedBy(64.dp), verticalAlignment = Alignment.Top) {
        Column(
            Modifier.weight(1f, fill = false).widthIn(max = 520.dp).height(padGridHeight()),
            verticalArrangement = Arrangement.Center,
        ) {
            Title(model.title.resolve(), TextAlign.Start)
            Spacer(Modifier.height(24.dp))
            LeftToRight { Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                for (i in 0 until CODE_LENGTH) {
                    val filled = i < model.pad.digits.length
                    Box(
                        Modifier
                            .testTag(pinBoxTag(i))
                            .size(width = 72.dp, height = 88.dp)
                            .background(Tokens.Surface, RoundedCornerShape(12.dp))
                            .border(
                                2.dp,
                                if (i == model.pad.digits.length) Tokens.Accent else Tokens.Outline,
                                RoundedCornerShape(12.dp),
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        // Only a dot: the digit itself is never drawn.
                        if (filled) Text(DOT, style = MaterialTheme.typography.displaySmall, color = Tokens.OnBackground)
                    }
                }
            } }
            Spacer(Modifier.height(12.dp))
            Text(
                model.error?.resolve().orEmpty(),
                style = MaterialTheme.typography.titleMedium,
                color = Tokens.Error,
                modifier = Modifier.heightIn(min = 28.dp),
            )
        }
        PadKeys(model.pad, cancelHighlighted = !model.forgotFocused) {
            if (model.forgotAvailable) {
                PadButton(
                    stringResource(R.string.parental_forgot_pin_action),
                    highlighted = model.forgotFocused,
                    width = PAD_GRID_WIDTH,
                    tag = FORGOT_TAG,
                )
            }
        }
    }
}

@Composable
private fun Confirm(focus: Int) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(24.dp),
        modifier = Modifier.widthIn(max = 760.dp),
    ) {
        Title(stringResource(R.string.parental_remove_all_title))
        Text(
            stringResource(R.string.parental_remove_all_body),
            style = MaterialTheme.typography.titleMedium,
            color = Tokens.OnBackground,
            textAlign = TextAlign.Center,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            PadButton(stringResource(R.string.common_remove_action), highlighted = focus == 0)
            PadButton(stringResource(R.string.common_cancel_action), highlighted = focus == 1)
        }
    }
}
