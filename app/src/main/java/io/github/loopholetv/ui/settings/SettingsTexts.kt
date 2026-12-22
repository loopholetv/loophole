package io.github.loopholetv.ui.settings

import androidx.annotation.StringRes
import io.github.loopholetv.R
import io.github.loopholetv.i18n.Texts
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.i18n.resolve
import io.github.loopholetv.data.db.LockCounts
import io.github.loopholetv.data.net.UserAgents
import io.github.loopholetv.data.settings.SettingsLock
import io.github.loopholetv.data.tmdb.KeyStatus
import io.github.loopholetv.data.repo.COPY_NOTICE_PREFIX
import io.github.loopholetv.data.repo.PORTAL_ERROR_COPY
import io.github.loopholetv.data.xtream.XTREAM_FORMAT_HLS
import io.github.loopholetv.data.settings.AUDIO_DELAY_RANGE_MS
import io.github.loopholetv.data.settings.AUTO_PAST_DAYS
import io.github.loopholetv.data.settings.AUDIO_DELAY_STEP_MS
import io.github.loopholetv.data.settings.AppSettings
import io.github.loopholetv.data.settings.GuideAction
import io.github.loopholetv.data.settings.PlayerAction
import io.github.loopholetv.data.settings.keyName
import io.github.loopholetv.data.settings.PLAYBACK_LANGUAGES
import io.github.loopholetv.record.storage.StorageKind
import io.github.loopholetv.cast.CastAnnounce
import io.github.loopholetv.sync.LinkedTvState
import io.github.loopholetv.sync.LinkedTvStatus
import io.github.loopholetv.ui.recordings.formatSize
import java.util.Locale

fun intervalText(t: Texts, hours: Int): String =
    if (hours == 0) t.get(R.string.common_off_value) else t.plural(R.plurals.settings_interval_hours, hours)

/** [automaticDays] is what "Automatic" currently resolves to; without it the label is just "Automatic". */
fun pastDaysText(t: Texts, days: Int, automaticDays: Int? = null): String = when (days) {
    AUTO_PAST_DAYS ->
        if (automaticDays == null) t.get(R.string.settings_past_days_automatic_value)
        else t.get(R.string.settings_past_days_automatic_with_value, t.plural(R.plurals.settings_days, automaticDays))
    0 -> t.get(R.string.common_none_value)
    else -> t.plural(R.plurals.settings_days, days)
}

/** "Red button · Add/remove favourite". */
fun bindingRowText(t: Texts, keyCode: Int, action: PlayerAction): String =
    t.get(R.string.common_dot_join, keyName(t, keyCode), t.get(action.labelRes))

fun bindingRowText(t: Texts, keyCode: Int, action: GuideAction): String =
    t.get(R.string.common_dot_join, keyName(t, keyCode), t.get(action.labelRes))

fun onOff(t: Texts, b: Boolean): String = t.get(if (b) R.string.common_on_value else R.string.common_off_value)

/** "1,360 channels", the number grouped the way the language shown groups digits. */
internal fun channelsText(n: Int): UiText = UiText.Plural(R.plurals.settings_channels_count, n, listOf(UiText.Number(n)))

internal fun channelsGrouped(t: Texts, n: Int): String = channelsText(n).resolve(t)

/**
 * "120 channels · 850 films · 40 shows": zero parts are left out, so a playlist of films only never
 * reads "0 channels". An empty playlist still reads "0 channels".
 */
internal fun contentCountsText(channels: Int, films: Int, shows: Int): UiText {
    if (channels == 0 && films == 0 && shows == 0) return channelsText(0)
    return listOfNotNull(
        channelsText(channels).takeIf { channels > 0 },
        UiText.Plural(R.plurals.settings_films_count, films, listOf(UiText.Number(films))).takeIf { films > 0 },
        UiText.Plural(R.plurals.settings_shows_count, shows, listOf(UiText.Number(shows))).takeIf { shows > 0 },
    ).reduce { joined, part -> UiText.Res(R.string.common_dot_join, listOf(joined, part)) }
}

internal fun contentCounts(t: Texts, channels: Int, films: Int, shows: Int): String = contentCountsText(channels, films, shows).resolve(t)

/** Per-playlist "Update interval" choices; `null` = "Same as default". */
fun playlistIntervalChoices(t: Texts, general: AppSettings): List<Pair<Int?, String>> =
    listOf<Pair<Int?, String>>(null to t.get(R.string.settings_same_as_default_value, intervalText(t, general.playlistUpdateHours))) +
        AppSettings.INTERVAL_HOURS.map { it to intervalText(t, it) }

/** Per-playlist "Update on app start" choices; `null` = "Same as default". */
fun playlistOnStartChoices(t: Texts, general: AppSettings): List<Pair<Boolean?, String>> = listOf(
    null to t.get(R.string.settings_same_as_default_value, onOff(t, general.playlistUpdateOnStart)),
    true to onOff(t, true),
    false to onOff(t, false),
)

/** A playlist's user agent row value. */
fun userAgentText(t: Texts, ua: String?): String = ua?.trim()?.takeIf { it.isNotEmpty() } ?: t.get(R.string.common_default_value)

/** The general user agent row value. */
fun generalUserAgentText(t: Texts, ua: String?, versionName: String): String =
    ua?.trim()?.takeIf { it.isNotEmpty() } ?: t.get(R.string.settings_default_with_value, UserAgents.default(versionName))

internal const val LAST_UPDATE_FAILED = "Last update failed" // not UI text

/** A playlist's stored status line: [isError] false for the last-good-copy notice, which reports a success. */
internal data class StoredError(val text: String, val isError: Boolean)

/**
 * What a playlist's stored error may show, wherever it is shown (Settings, the phone page); null when
 * there is none. Stored errors are raw (redacted) import messages, so only fixed copy goes out: the
 * last-good-copy notice, the portal's fixed messages, else [LAST_UPDATE_FAILED].
 */
internal fun storedErrorCopy(lastError: String?): StoredError? {
    val stored = lastError?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return when {
        stored.startsWith(COPY_NOTICE_PREFIX) -> StoredError(stored, isError = false)
        stored in PORTAL_ERROR_COPY -> StoredError(stored, isError = true)
        else -> StoredError(LAST_UPDATE_FAILED, isError = true)
    }
}

/** The text of [value] in [choices], or [fallback] for a value the list doesn't have (never throws). */
fun <T> choiceText(choices: List<Pair<T, String>>, value: T, fallback: (T) -> String): String =
    choices.firstOrNull { it.first == value }?.second ?: fallback(value)

/** The status line under the key; none when no key is set. */
internal fun keyStatusText(t: Texts, status: KeyStatus): String? = when (status) {
    KeyStatus.NONE -> null
    KeyStatus.CHECKING -> t.get(R.string.details_checking)
    KeyStatus.WORKING -> t.get(R.string.details_working)
    KeyStatus.BAD_KEY -> t.get(R.string.details_key_rejected)
    KeyStatus.UNREACHABLE -> t.get(R.string.details_unreachable)
}

/** `••••` and the last four characters; a key too short to hide part of shows only the dots. */
internal fun maskedTmdbKey(t: Texts, key: String): String {
    val k = key.trim()
    return when {
        k.isEmpty() -> t.get(R.string.common_not_set_value)
        k.length <= 8 -> "••••"
        else -> "••••" + k.takeLast(4)
    }
}

/**
 * The Playback page's rows, top to bottom, as the ids of their labels. The picture-in-picture row exists only where the device
 * supports it; "How far back" shows while Pause live TV is on, and "Keep the buffer on" only when the USB drive is a choice.
 */
internal fun playbackRows(pipSupported: Boolean, pauseOn: Boolean = false, usbOffered: Boolean = false): List<Int> = listOfNotNull(
    R.string.settings_playback_buffer,
    R.string.pause_live,
    R.string.pause_how_far.takeIf { pauseOn },
    R.string.pause_where.takeIf { pauseOn && usbOffered },
    R.string.settings_playback_video_decoder,
    R.string.settings_playback_colour,
    R.string.settings_playback_audio_decoder,
    R.string.settings_playback_auto_frame_rate,
    R.string.settings_playback_surround,
    R.string.settings_playback_passthrough,
    R.string.settings_playback_dts,
    R.string.settings_playback_audio_delay,
    R.string.settings_playback_audio_language,
    R.string.settings_playback_subtitle_language,
    R.string.settings_playback_subtitle_size,
    R.string.settings_playback_subtitle_colour,
    R.string.settings_playback_subtitle_background,
    R.string.settings_playback_subtitle_edge,
    R.string.settings_playback_auto_play_next,
    R.string.settings_playback_pip_on_home.takeIf { pipSupported },
    R.string.settings_playback_tunneling,
)

/** Every audio delay step from the most negative to the most positive value. */
fun audioDelayChoices(): List<Int> =
    (AUDIO_DELAY_RANGE_MS.first..AUDIO_DELAY_RANGE_MS.last step AUDIO_DELAY_STEP_MS).toList()

/** [code] written in [t]'s language ("Deutsch" in German, "German" in English); the code itself for an unknown language. */
fun languageName(t: Texts, code: String): String {
    val name = Locale.forLanguageTag(code).getDisplayLanguage(t.locale)
    return if (name.isEmpty() || name.equals(code, ignoreCase = true)) code else name.replaceFirstChar { it.titlecase(t.locale) }
}

/** "Stream default" (null), then each offered language. */
fun audioLanguageChoices(t: Texts): List<Pair<String?, String>> =
    listOf<Pair<String?, String>>(null to t.get(R.string.settings_stream_default_value)) + PLAYBACK_LANGUAGES.map { it.code to languageName(t, it.code) }

/** "Off" (null), then each offered language. */
fun subtitleLanguageChoices(t: Texts): List<Pair<String?, String>> =
    listOf<Pair<String?, String>>(null to t.get(R.string.common_off_value)) + PLAYBACK_LANGUAGES.map { it.code to languageName(t, it.code) }

/** The name of [code] in [choices]; an unknown code shows as itself. */
fun languageText(choices: List<Pair<String?, String>>, code: String?): String = choiceText(choices, code) { it.orEmpty() }

/** The line under an "open when" row: the missing permission while the row is on, else the [base] hint. */
internal fun openOnSupporting(t: Texts, enabled: Boolean, needsOverlay: Boolean, base: String?): String? =
    if (enabled && needsOverlay) t.get(R.string.settings_general_needs_overlay) else base

internal val RC_SMB_FIELDS = listOf(
    R.string.record_field_host, R.string.record_field_share, R.string.record_field_folder,
    R.string.record_field_user, R.string.record_field_password, R.string.record_field_domain,
)
internal val RC_NFS_FIELDS = listOf(R.string.record_field_host, R.string.record_field_export, R.string.record_field_folder)

/** The kinds on offer, internal storage last. */
internal val RC_WHERE_CHOICES = listOf(StorageKind.SMB, StorageKind.NFS, StorageKind.USB, StorageKind.INTERNAL)

/** "Auto" first (null), then one to five streams. */
internal val RC_CONNECTION_CHOICES: List<Int?> = listOf(null, 1, 2, 3, 4, 5)

/** MPEG-TS (null) first, then HLS. */
internal val RC_STREAM_FORMAT_CHOICES: List<String?> = listOf(null, XTREAM_FORMAT_HLS)

internal fun streamFormatText(format: String?): String = if (format == XTREAM_FORMAT_HLS) "HLS" else "MPEG-TS"

/** Row value of "Where to record"; internal storage adds its [internalFree] space when known. */
internal fun storageKindText(t: Texts, kind: StorageKind, internalFree: Long?): String = when (kind) {
    StorageKind.NONE -> t.get(R.string.common_not_set_value)
    StorageKind.SMB -> t.get(R.string.record_smb_value)
    StorageKind.NFS -> t.get(R.string.record_nfs_value)
    StorageKind.USB -> t.get(R.string.record_usb_value)
    StorageKind.INTERNAL ->
        if (internalFree == null) t.get(R.string.record_internal_value)
        else t.get(R.string.record_with_free_value, t.get(R.string.record_internal_value), formatSize(t, internalFree))
}

/** The rows of the page, top to bottom, as the ids of their labels; the chosen network folder's form follows "Where to record". */
internal fun recordingsRows(kind: StorageKind): List<Int> = buildList {
    add(R.string.record_where)
    when (kind) {
        StorageKind.SMB -> addAll(RC_SMB_FIELDS)
        StorageKind.NFS -> addAll(RC_NFS_FIELDS)
        else -> Unit
    }
    addAll(
        listOf(
            R.string.record_test, R.string.record_free, R.string.record_remind, R.string.record_auto_switch,
            R.string.record_pad_before, R.string.record_pad_after, R.string.record_popups, R.string.record_standby,
        ),
    )
}

/** "At the start", "1 min before", ... for one of the reminder lead choices. */
internal fun reminderLeadText(t: Texts, min: Int): String =
    if (min == 0) t.get(R.string.record_lead_start_value) else t.plural(R.plurals.record_minutes_value, min)

/** "None", "1 min", ... for a recording's start-early or end-late choice. */
internal fun padText(t: Texts, min: Int): String =
    if (min == 0) t.get(R.string.common_none_value) else t.plural(R.plurals.record_minutes_value, min)

internal fun freeSpaceText(t: Texts, bytes: Long?): String = bytes?.let { formatSize(t, it) } ?: t.get(R.string.record_free_unknown_value)

/** "Auto (3)" for no setting, else the number. [auto] is the account's limit, or one. */
internal fun connectionsText(t: Texts, allowed: Int?, auto: Int): String =
    allowed?.toString() ?: t.get(R.string.record_connections_auto_value, auto)

internal fun allowedText(t: Texts, granted: Boolean): String =
    t.get(if (granted) R.string.record_allowed_value else R.string.record_not_allowed_value)

/** What is locked, e.g. "2 groups, 5 channels, 1 film, 1 show"; kinds with none are left out. */
fun lockSummary(t: Texts, c: LockCounts): String =
    listOfNotNull(
        c.groups.takeIf { it > 0 }?.let { t.plural(R.plurals.parental_groups_count, it) },
        c.channels.takeIf { it > 0 }?.let { t.plural(R.plurals.parental_channels_count, it) },
        c.films.takeIf { it > 0 }?.let { t.plural(R.plurals.parental_films_count, it) },
        c.shows.takeIf { it > 0 }?.let { t.plural(R.plurals.parental_shows_count, it) },
    ).reduceOrNull { joined, part -> t.get(R.string.parental_locked_join, joined, part) } ?: t.get(R.string.parental_nothing_locked)

/** One of `UNLOCK_CHOICES`: minutes, with 0 for "until you leave Loophole". */
fun unlockText(t: Texts, minutes: Int): String = when (minutes) {
    0 -> t.get(R.string.parental_unlock_until_leave_value)
    60 -> t.get(R.string.parental_unlock_hour_value)
    else -> t.plural(R.plurals.parental_unlock_minutes_value, minutes)
}

fun settingsLockText(t: Texts, l: SettingsLock): String = when (l) {
    SettingsLock.OFF -> t.get(R.string.common_off_value)
    SettingsLock.ALL -> t.get(R.string.parental_lock_all_value)
    SettingsLock.PLAYLISTS_EPG -> t.get(R.string.parental_lock_playlists_epg_value)
}

/** The Appearance page's rows, top to bottom. */
enum class AppearanceRow(@StringRes val labelRes: Int) {
    LANGUAGE(R.string.settings_appearance_language),
    THEME(R.string.settings_appearance_theme),
    TEXT_SIZE(R.string.settings_appearance_text_size),
    ROW_HEIGHT(R.string.settings_appearance_row_height),
    LOGOS(R.string.settings_appearance_logos),
    NUMBERS(R.string.settings_appearance_numbers),
    PANEL(R.string.settings_appearance_panel),
    HIDE(R.string.settings_appearance_hide),
}

internal fun hideAfterText(t: Texts, seconds: Int): String = t.plural(R.plurals.settings_hide_after_seconds, seconds)

/** The words for how a linked TV is doing. */
internal val LinkedTvState.labelRes: Int
    @StringRes get() = when (this) {
        LinkedTvState.IN_STEP -> R.string.sync_state_in_step
        LinkedTvState.OFFLINE -> R.string.sync_state_offline
        LinkedTvState.OFF -> R.string.sync_state_off
        LinkedTvState.CHECKING -> R.string.sync_state_checking
        LinkedTvState.NEEDS_UPDATE -> R.string.sync_state_needs_update
    }

/** "Just now" inside a minute (and for a clock that went backwards), then minutes, hours and days ago. */
internal fun syncedAgoText(nowMs: Long, thenMs: Long): UiText {
    val minutes = ((nowMs - thenMs) / 60_000L).coerceAtLeast(0L)
    return when {
        minutes < 1 -> UiText.Res(R.string.sync_just_now)
        minutes < 60 -> UiText.Plural(R.plurals.sync_minutes_ago, minutes.toInt())
        minutes < 24 * 60 -> UiText.Plural(R.plurals.sync_hours_ago, (minutes / 60).toInt())
        else -> UiText.Plural(R.plurals.sync_days_ago, (minutes / (24 * 60)).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
    }
}

/** The second line of a linked TV's row: how it is doing, then when it was last in step if that is known. */
internal fun linkedTvLine(t: Texts, tv: LinkedTvStatus, nowMs: Long, liveProfiles: Int = 1): String {
    val state = t.get(tv.state.labelRes)
    val at = tv.lastSyncedMs?.let { syncedAgoText(nowMs, it).resolve(t) }
    val first = if (at == null) state else t.get(R.string.common_dot_join, state, at)
    // A TV from before profiles shares only the original profile: say so once there is more than one to share.
    val older = tv.peerSync != null && tv.peerSync < CastAnnounce.PROFILES_SYNC && liveProfiles >= 2
    return if (older) first + "\n" + t.get(R.string.profile_peer_update_line, tv.name) else first
}
