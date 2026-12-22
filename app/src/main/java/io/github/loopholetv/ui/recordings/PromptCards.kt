package io.github.loopholetv.ui.recordings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import io.github.loopholetv.R
import io.github.loopholetv.i18n.Texts
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.i18n.rememberTexts
import io.github.loopholetv.i18n.resolve
import io.github.loopholetv.record.PromptChoice
import io.github.loopholetv.record.RecordPrompt
import io.github.loopholetv.record.ReminderPrompt
import io.github.loopholetv.record.Use
import io.github.loopholetv.record.reminderText
import io.github.loopholetv.ui.common.DialogCard
import io.github.loopholetv.ui.common.RequestFocusOnOpen
import io.github.loopholetv.ui.theme.Tokens
import java.time.Instant
import java.time.ZoneId

private val CARD_WIDTH = 520.dp

internal fun warningHeadline(t: Texts, secondsLeft: Int): String = t.plural(R.plurals.record_countdown, secondsLeft)

/** "<channel> · <title>"; a locked channel's warning carries no channel and the stand-in title. */
internal fun warningDetail(t: Texts, w: RecordPrompt.Warning): String {
    val title = if (w.locked) t.get(R.string.record_locked_title) else w.title
    return if (w.channel.isEmpty()) title else t.get(R.string.common_dot_join, w.channel, title)
}

/** What Switch now would stop; null for a use a warning is never shown for. */
internal fun warningStops(t: Texts, stops: Use): String? = when (stops) {
    Use.PLAYER -> t.get(R.string.record_stops_player)
    Use.CAST -> t.get(R.string.record_stops_cast)
    Use.MULTIVIEW -> t.get(R.string.record_stops_multiview)
    else -> null
}

internal fun holdsStreamText(t: Texts, title: String, until: Instant, zone: ZoneId, hidden: Boolean = false): String {
    val time = UiText.Moment(until, zone, R.string.format_time).resolve(t)
    return if (hidden) t.get(R.string.record_holds_hidden, time) else t.get(R.string.record_holds, title, time)
}

/** A reminder over whatever is on screen; Back (and Dismiss) dismisses. The first button takes focus. */
@Composable
fun ReminderCard(p: ReminderPrompt, onWatch: () -> Unit, onDismiss: () -> Unit) {
    val t = rememberTexts()
    val (headline, detail) = remember(p, t) { reminderText(t, p, ZoneId.systemDefault()) }
    PromptCard(
        listOf(headline, detail),
        stringResource(R.string.common_watch_action) to onWatch,
        stringResource(R.string.reminder_dismiss_action) to onDismiss,
        onBack = onDismiss,
    )
}

/** The 30 s warning before a recording takes the stream; Back keeps watching. */
@Composable
fun RecordWarningCard(w: RecordPrompt.Warning, onKeep: () -> Unit, onSwitch: () -> Unit, canSkip: Boolean = true) {
    val t = rememberTexts()
    val lines = listOfNotNull(warningHeadline(t, w.secondsLeft), warningDetail(t, w), warningStops(t, w.stops))
    // Without [canSkip] the booking goes ahead as booked: the only button switches, and so does Back.
    if (canSkip) {
        PromptCard(
            lines,
            stringResource(R.string.record_keep_watching_action) to onKeep,
            stringResource(R.string.record_switch_now_action) to onSwitch,
            onBack = onKeep,
        )
    } else {
        PromptCard(lines, stringResource(R.string.record_switch_now_action) to onSwitch, null, onBack = onSwitch)
    }
}

/**
 * What a Kids profile's answer to a recording question becomes: it never stops a running recording or skips a booked
 * one, so Stop recording is a cancel of the play and Keep watching lets the booking go ahead.
 */
fun PromptChoice.forKids(): PromptChoice = when (this) {
    PromptChoice.STOP_RECORDING -> PromptChoice.CANCEL
    PromptChoice.KEEP_WATCHING -> PromptChoice.SWITCH_NOW
    else -> this
}

/** A recording holds the stream the viewer asked for; Back cancels the play. */
@Composable
fun HoldsStreamDialog(p: RecordPrompt.HoldsStream, onStop: () -> Unit, onCancel: () -> Unit, canStop: Boolean = true) {
    val t = rememberTexts()
    val text = remember(p, t) { holdsStreamText(t, p.title, p.until, ZoneId.systemDefault(), p.hidden) }
    if (canStop) {
        PromptCard(
            listOf(text),
            stringResource(R.string.common_stop_recording_action) to onStop,
            stringResource(R.string.common_cancel_action) to onCancel,
            onBack = onCancel,
            focusSecond = true,
        )
    } else {
        PromptCard(listOf(text), stringResource(R.string.common_cancel_action) to onCancel, null, onBack = onCancel)
    }
}

/** Its own window, so the screen below keeps its focus and gets it back, and keys can't reach it meanwhile. */
@Composable
private fun PromptCard(
    lines: List<String>,
    primary: Pair<String, () -> Unit>,
    secondary: Pair<String, () -> Unit>?,
    onBack: () -> Unit,
    /** Focus starts on the secondary button, when the primary is the destructive one. */
    focusSecond: Boolean = false,
) {
    val focus = remember { FocusRequester() }
    DialogCard(onDismiss = onBack, width = CARD_WIDTH) {
        lines.forEachIndexed { i, line ->
            Text(
                line,
                style = if (i == 0) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium,
                color = if (i == 0) Tokens.OnBackground else Tokens.Muted,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 8.dp)) {
            Button(onClick = primary.second, modifier = if (focusSecond) Modifier else Modifier.focusRequester(focus)) { Text(primary.first) }
            if (secondary != null) {
                Button(onClick = secondary.second, modifier = if (focusSecond) Modifier.focusRequester(focus) else Modifier) { Text(secondary.first) }
            }
        }
    }
    RequestFocusOnOpen(focus)
}
