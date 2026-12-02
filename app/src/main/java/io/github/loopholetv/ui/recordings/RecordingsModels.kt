package io.github.loopholetv.ui.recordings

import androidx.annotation.StringRes
import io.github.loopholetv.R
import io.github.loopholetv.cast.CastPeer
import io.github.loopholetv.data.db.PlaylistEntity
import io.github.loopholetv.data.db.RecordingEntity
import io.github.loopholetv.data.db.RecordingReason
import io.github.loopholetv.data.db.RecordingState
import io.github.loopholetv.data.db.ReminderEntity
import io.github.loopholetv.data.db.SeriesRuleEntity
import io.github.loopholetv.i18n.Texts
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.i18n.formatByteSize
import io.github.loopholetv.record.effectiveConnections
import io.github.loopholetv.record.overlaps
import io.github.loopholetv.record.peakConcurrency
import io.github.loopholetv.record.playable
import io.github.loopholetv.record.providerHost
import io.github.loopholetv.record.window
import java.time.Instant
import java.time.ZoneId

enum class SectionKind(@StringRes val titleRes: Int) {
    CLASHES(R.string.record_section_clashes),
    RECORDING_NOW(R.string.record_section_now),
    REMINDERS(R.string.common_reminders),
    SCHEDULED(R.string.record_section_scheduled),
    DONE(R.string.record_section_done),
    NOT_COMPLETED(R.string.record_section_not_completed),
}

/**
 * One line of the screen: a recording (collapsed to its next showing when it belongs to a series) or a
 * reminder. [recording] or [reminder] is set, and [series] when the recording belongs to a rule that exists.
 */
data class RecordingRow(
    val key: String,
    val title: String,
    val channel: String,
    val whenText: UiText,
    /** Null for a reminder, which has no state. */
    val stateText: UiText?,
    val notes: List<UiText> = emptyList(),
    val sizeText: UiText? = null,
    val recording: RecordingEntity? = null,
    val reminder: ReminderEntity? = null,
    val series: SeriesRuleEntity? = null,
    /** Failed or missed: shown in the error colour. */
    val problem: Boolean = false,
)

data class RecordingsSection(val kind: SectionKind, val rows: List<RecordingRow>) {
    val title: UiText get() = UiText.Res(kind.titleRes)
}

/** What the hold-OK menu of a row can offer. */
enum class RowAction(@StringRes val labelRes: Int) {
    PLAY(R.string.record_play_action),
    DELETE(R.string.common_delete_action),
    RETRY(R.string.record_retry_action),
    RECORD_FROM_CATCH_UP(R.string.record_catch_up_action),
    EDIT_PADDING(R.string.record_edit_padding_action),
    CANCEL_RECORDING(R.string.record_cancel_recording_action),
    CANCEL_SERIES(R.string.record_cancel_series_action),
    KEEP_LAST(R.string.record_keep_last_action),
    CHANGE_SOURCE(R.string.record_change_source_action),
    CANCEL_REMINDER(R.string.common_cancel_reminder_action),
    CANCEL_SERIES_REMINDER(R.string.record_cancel_series_reminder_action),
}

/** "Clashes with <title>". */
fun noteClashesWith(title: String): UiText = UiText.Res(R.string.record_note_clashes_with, listOf(title))

/** "from <playlist>". */
fun noteFrom(playlist: String): UiText = UiText.Res(R.string.record_note_from, listOf(playlist))

fun stateText(r: RecordingEntity): UiText = UiText.Res(stateRes(r))

@StringRes
private fun stateRes(r: RecordingEntity): Int = when (r.state) {
    RecordingState.RECORDING -> R.string.record_state_recording
    RecordingState.SCHEDULED -> R.string.record_state_scheduled
    RecordingState.DONE -> when (r.reason) {
        RecordingReason.GAPS -> R.string.record_state_done_gaps
        RecordingReason.STARTED_LATE -> R.string.record_state_started_late
        else -> R.string.record_state_done
    }
    RecordingState.STOPPED -> if (r.reason == RecordingReason.STORAGE_FULL) R.string.record_state_stopped_full else R.string.record_state_stopped
    RecordingState.FAILED -> when (r.reason) {
        RecordingReason.PROVIDER_BUSY -> R.string.record_state_failed_busy
        RecordingReason.STORAGE_UNREACHABLE -> R.string.record_state_failed_storage
        else -> R.string.record_state_failed
    }
    RecordingState.SKIPPED -> R.string.record_state_skipped
    RecordingState.MISSED -> if (r.reason == RecordingReason.CLASH) R.string.record_state_missed_clash else R.string.record_state_missed_off
    RecordingState.CANCELLED -> R.string.record_state_skipped
}

/**
 * The screen's sections, each in the order the viewer wants them: what needs attention first, then what is
 * happening, then what is coming, then what is over. A series appears once in Scheduled, with its next
 * showing. [clashWith] names the booking a scheduled one cannot run beside; [mayNotFit] and [sourceName]
 * add notes. Empty sections are left out.
 */
fun recordingsSections(
    rows: List<RecordingEntity>,
    reminders: List<ReminderEntity>,
    series: List<SeriesRuleEntity>,
    inGuide: (RecordingEntity) -> Boolean,
    now: Instant,
    zone: ZoneId,
    clashWith: (RecordingEntity) -> RecordingEntity? = { null },
    mayNotFit: (RecordingEntity) -> Boolean = { false },
    sourceName: (RecordingEntity) -> String? = { null },
): List<RecordingsSection> {
    val rules = series.associateBy { it.id }
    val shown = rows.filter { it.state != RecordingState.CANCELLED }

    fun row(r: RecordingEntity, extra: List<UiText> = emptyList()): RecordingRow {
        val notes = buildList {
            if (r.state == RecordingState.SCHEDULED && !inGuide(r)) add(UiText.Res(R.string.record_note_not_in_guide))
            addAll(extra)
            if (r.state == RecordingState.SCHEDULED && mayNotFit(r)) add(UiText.Res(R.string.record_note_may_not_fit))
            sourceName(r)?.let { add(noteFrom(it)) }
        }
        return RecordingRow(
            key = "rec:${r.id}", title = r.title, channel = r.channelName, whenText = whenText(r.start, now, zone),
            stateText = stateText(r), notes = notes,
            sizeText = if (r.state == RecordingState.DONE && r.bytes > 0) UiText.Size(r.bytes) else null,
            recording = r, series = r.seriesId?.let(rules::get),
            problem = r.state == RecordingState.FAILED || r.state == RecordingState.MISSED,
        )
    }

    val scheduled = shown.filter { it.state == RecordingState.SCHEDULED }.sortedBy { it.start }
    val clashing = scheduled.mapNotNull { r -> clashWith(r)?.let { r to it } }
    val clashIds = clashing.mapTo(HashSet()) { it.first.id }

    val seriesCollapsed = scheduled.filter { it.id !in clashIds }
        .groupBy { it.seriesId }
        .flatMap { (seriesId, group) -> if (seriesId == null) group else listOf(group.first()) }
        .sortedBy { it.start }

    val reminderRows = reminders.filter { it.stop > now }.sortedBy { it.start }.map { r ->
        RecordingRow(
            key = "rem:${r.id}", title = r.title, channel = r.channelName, whenText = whenText(r.start, now, zone),
            stateText = null, reminder = r, series = r.seriesId?.let(rules::get),
        )
    }

    return listOf(
        RecordingsSection(SectionKind.CLASHES, clashing.map { (r, other) -> row(r, listOf(noteClashesWith(other.title))) }),
        RecordingsSection(SectionKind.RECORDING_NOW, shown.filter { it.state == RecordingState.RECORDING }.sortedBy { it.start }.map { row(it) }),
        RecordingsSection(SectionKind.REMINDERS, reminderRows),
        RecordingsSection(SectionKind.SCHEDULED, seriesCollapsed.map { row(it) }),
        RecordingsSection(SectionKind.DONE, shown.filter { it.state == RecordingState.DONE }.sortedByDescending { it.start }.map { row(it) }),
        RecordingsSection(
            SectionKind.NOT_COMPLETED,
            shown.filter { it.state in NOT_COMPLETED }.sortedByDescending { it.start }.map { row(it) },
        ),
    ).filter { it.rows.isNotEmpty() }
}

private val NOT_COMPLETED = setOf(RecordingState.STOPPED, RecordingState.FAILED, RecordingState.SKIPPED, RecordingState.MISSED)

/**
 * A scheduled booking that cannot run beside the ones booked before it (or recording now) on its
 * provider's connections; the earliest of those it overlaps. Null when it fits.
 */
fun clashOf(r: RecordingEntity, all: List<RecordingEntity>, playlists: List<PlaylistEntity>): RecordingEntity? {
    val own = playlists.firstOrNull { it.id == (r.sourcePlaylistId ?: r.playlistId) } ?: return null
    val host = providerHost(own)
    val before = all.filter { other ->
        other.id != r.id &&
            (other.state == RecordingState.RECORDING || (other.state == RecordingState.SCHEDULED && other.id < r.id)) &&
            playlists.firstOrNull { it.id == (other.sourcePlaylistId ?: other.playlistId) }?.let(::providerHost) == host &&
            overlaps(other.window(), r.window())
    }
    if (before.isEmpty()) return null
    return before.minBy { it.start }.takeIf { peakConcurrency(r.window(), before.map { it.window() }) > own.effectiveConnections() }
}

/** What the hold-OK menu offers on [row]; [canCatchUp] is whether the channel's archive can supply the programme now. */
fun rowActions(row: RecordingRow, now: Instant, canCatchUp: Boolean): List<RowAction> {
    val reminder = row.reminder
    if (reminder != null) {
        return listOf(if (reminder.seriesId != null) RowAction.CANCEL_SERIES_REMINDER else RowAction.CANCEL_REMINDER)
    }
    val r = row.recording ?: return emptyList()
    val over = r.state !in setOf(RecordingState.SCHEDULED, RecordingState.RECORDING)
    return buildList {
        if (playable(r)) add(RowAction.PLAY)
        if (over && r.state != RecordingState.DONE && r.start <= now && r.stop > now) add(RowAction.RETRY)
        if (over && r.state != RecordingState.DONE && canCatchUp) add(RowAction.RECORD_FROM_CATCH_UP)
        if (r.state == RecordingState.SCHEDULED || r.state == RecordingState.RECORDING) add(RowAction.EDIT_PADDING)
        if (r.state == RecordingState.SCHEDULED) add(RowAction.CANCEL_RECORDING)
        if (r.state == RecordingState.SCHEDULED && r.seriesId != null) add(RowAction.CANCEL_SERIES)
        if (r.seriesId != null) add(RowAction.KEEP_LAST)
        if (r.state == RecordingState.SCHEDULED) add(RowAction.CHANGE_SOURCE)
        if (r.state != RecordingState.SCHEDULED) add(RowAction.DELETE)
    }
}

/** The recording OK opens: one with a file to play. */
fun playable(r: RecordingEntity): Boolean = r.fileName != null && r.state != RecordingState.SCHEDULED

/** Another TV and how many recordings it lists (null while unknown or when it could not be asked). */
data class OtherTv(val peer: CastPeer, val count: Int?)

/** "Today, 20:00", "Tomorrow, 20:00", else "Sun 22 Nov, 20:00" (the day pattern is the language's own). */
fun whenText(at: Instant, now: Instant, zone: ZoneId): UiText {
    val date = at.atZone(zone).toLocalDate()
    val today = now.atZone(zone).toLocalDate()
    val day: UiText = when (date) {
        today -> UiText.Res(R.string.common_today_value)
        today.plusDays(1) -> UiText.Res(R.string.common_tomorrow_value)
        else -> UiText.Moment(at, zone, R.string.format_day_date)
    }
    return UiText.Res(R.string.format_day_time, listOf(day, UiText.Moment(at, zone, R.string.format_time)))
}

/** "212 GB", "4.5 GB", "630 MB": whole numbers from 10 GB up, one decimal below. */
fun formatSize(t: Texts, bytes: Long): String = formatByteSize(t, bytes)

/** "Free: 212 GB (NAS)"; the size reads "unknown" when it could not be read. */
fun freeText(freeBytes: Long?, where: UiText): UiText = UiText.Res(
    R.string.record_free_line,
    listOf(freeBytes?.let { UiText.Size(it) } ?: UiText.Res(R.string.record_free_size_unknown), where),
)
