package io.github.loopholetv.i18n

import io.github.loopholetv.R
import io.github.loopholetv.data.repo.AUTH_FAILED_COPY
import io.github.loopholetv.data.repo.COPY_NOTICE_DATE
import io.github.loopholetv.data.repo.COPY_NOTICE_PREFIX
import io.github.loopholetv.data.repo.COULD_NOT_REACH_PREFIX
import io.github.loopholetv.data.repo.EMPTY_PLAYLIST_COPY
import io.github.loopholetv.data.repo.EPG_DAMAGED
import io.github.loopholetv.data.repo.EPG_NO_SOURCE
import io.github.loopholetv.data.repo.EPG_REMOVED
import io.github.loopholetv.data.repo.EPG_STOPPED
import io.github.loopholetv.data.repo.EPG_TOO_LARGE
import io.github.loopholetv.data.repo.EPG_UNEXPECTED
import io.github.loopholetv.data.repo.EPG_UNREACHABLE
import io.github.loopholetv.data.repo.NOT_A_PLAYLIST_COPY
import io.github.loopholetv.data.repo.NO_CHANNELS
import io.github.loopholetv.data.repo.PORTAL_AUTH_FAILED
import io.github.loopholetv.data.repo.PORTAL_NOT_A_PORTAL
import io.github.loopholetv.data.repo.PORTAL_UNEXPECTED
import io.github.loopholetv.data.repo.PORTAL_UNREACHABLE
import io.github.loopholetv.data.repo.UNEXPECTED_COPY
import io.github.loopholetv.data.repo.UNREACHABLE_COPY
import io.github.loopholetv.data.repo.UNSUPPORTED
import io.github.loopholetv.data.repo.VOD_NOT_UPDATED
import io.github.loopholetv.record.storage.CANNOT_CREATE_PREFIX
import io.github.loopholetv.record.storage.DRIVE_CREATE_FILE_MESSAGE
import io.github.loopholetv.record.storage.DRIVE_MISSING_MESSAGE
import io.github.loopholetv.record.storage.DRIVE_USE_MESSAGE
import io.github.loopholetv.record.storage.DRIVE_WRITE_MESSAGE
import io.github.loopholetv.record.storage.EXPORT_NOT_FOUND_MESSAGE
import io.github.loopholetv.record.storage.NAS_UNREACHABLE_PREFIX
import io.github.loopholetv.record.storage.NETWORK_WRITE_MESSAGE
import io.github.loopholetv.record.storage.NFS_REFUSED_MESSAGE
import io.github.loopholetv.record.storage.READ_BACK_MESSAGE
import io.github.loopholetv.record.storage.RECORDINGS_FOLDER
import io.github.loopholetv.record.storage.SHARE_NOT_FOUND_MESSAGE
import io.github.loopholetv.record.storage.SMB_AUTH_MESSAGE
import io.github.loopholetv.record.storage.STORAGE_NOT_SET_UP_MESSAGE
import io.github.loopholetv.record.storage.STORAGE_UNAVAILABLE_MESSAGE
import io.github.loopholetv.record.storage.STORAGE_WRITE_MESSAGE
import io.github.loopholetv.ui.onboarding.FILE_UNREADABLE
import io.github.loopholetv.ui.onboarding.INVALID_MAC
import io.github.loopholetv.ui.onboarding.NON_INFOMIR_MAC
import io.github.loopholetv.ui.settings.LAST_UPDATE_FAILED
import java.time.MonthDay

/**
 * The English texts Loophole stores (a playlist's or guide's last error) or hands to a phone, which
 * older rows, backups and other TVs carry in English whatever the language is now.
 */
internal val KNOWN_MESSAGES: Map<String, Int> = mapOf(
    UNREACHABLE_COPY to R.string.error_server_unreachable,
    AUTH_FAILED_COPY to R.string.error_auth_failed,
    EMPTY_PLAYLIST_COPY to R.string.error_empty_playlist,
    NOT_A_PLAYLIST_COPY to R.string.error_not_a_playlist,
    UNEXPECTED_COPY to R.string.error_unexpected,
    VOD_NOT_UPDATED to R.string.error_vod_not_updated,
    NO_CHANNELS to R.string.error_no_channels,
    UNSUPPORTED to R.string.error_unsupported_playlist,
    LAST_UPDATE_FAILED to R.string.error_last_update_failed,
    PORTAL_AUTH_FAILED to R.string.error_portal_auth_failed,
    PORTAL_UNREACHABLE to R.string.error_portal_unreachable,
    PORTAL_NOT_A_PORTAL to R.string.error_portal_not_a_portal,
    PORTAL_UNEXPECTED to R.string.error_portal_unexpected,
    FILE_UNREADABLE to R.string.error_file_unreadable,
    INVALID_MAC to R.string.error_invalid_mac,
    NON_INFOMIR_MAC to R.string.error_non_infomir_mac,
    EPG_TOO_LARGE to R.string.error_epg_too_large,
    EPG_UNREACHABLE to R.string.error_epg_unreachable,
    EPG_UNEXPECTED to R.string.error_epg_unexpected,
    EPG_REMOVED to R.string.error_epg_removed,
    EPG_STOPPED to R.string.error_epg_stopped,
    EPG_DAMAGED to R.string.error_epg_damaged,
    EPG_NO_SOURCE to R.string.error_epg_no_source,
    NFS_REFUSED_MESSAGE to R.string.error_storage_nfs_refused,
    SMB_AUTH_MESSAGE to R.string.error_storage_smb_auth,
    SHARE_NOT_FOUND_MESSAGE to R.string.error_storage_share_missing,
    EXPORT_NOT_FOUND_MESSAGE to R.string.error_storage_export_missing,
    NETWORK_WRITE_MESSAGE to R.string.error_storage_network_write,
    READ_BACK_MESSAGE to R.string.error_storage_read_back,
    STORAGE_WRITE_MESSAGE to R.string.error_storage_write,
    DRIVE_CREATE_FILE_MESSAGE to R.string.error_storage_drive_create_file,
    DRIVE_WRITE_MESSAGE to R.string.error_storage_drive_write,
    DRIVE_USE_MESSAGE to R.string.error_storage_drive_use,
    DRIVE_MISSING_MESSAGE to R.string.error_storage_drive_missing,
    STORAGE_NOT_SET_UP_MESSAGE to R.string.error_storage_not_set_up,
    STORAGE_UNAVAILABLE_MESSAGE to R.string.error_storage_unavailable,
    WRONG_PIN_ENGLISH to R.string.setup_wrong_pin,
    CANCELLED_ENGLISH to R.string.setup_cancelled,
    TIMED_OUT_ENGLISH to R.string.setup_timed_out,
    FAILED_ENGLISH to R.string.setup_failed,
)

// What a copy says in English where only text travels (the phone page, an older TV).
private const val WRONG_PIN_ENGLISH = "Wrong PIN" // not UI text
private const val CANCELLED_ENGLISH = "Copy cancelled." // not UI text
private const val TIMED_OUT_ENGLISH = "The request timed out." // not UI text
private const val FAILED_ENGLISH = "Couldn't copy the setup." // not UI text

/** "Too many tries. Try again in N s": the wait after a wrong PIN. */
fun waitPinText(seconds: Int): UiText = UiText.Res(R.string.setup_wait_pin, listOf(seconds))

private val SERVER_HTTP = Regex("""The server returned an error \((\d{1,9})\)\.""")
private val GUIDE_HTTP = Regex("""The TV guide server returned an error \((\d{1,9})\)\.""")
private val WAIT_PIN = Regex("""Too many tries\. Try again in (\d{1,9}) s""")
private val SOURCES_FAILED = Regex("""\((\d{1,9}) of (\d{1,9}) guide sources failed\)""")

/**
 * What a stored or received English message says, in the chosen language when it is one Loophole
 * knows (exactly, or by its pattern with the number or date it carries), else the text itself.
 */
fun knownMessage(stored: String): UiText {
    KNOWN_MESSAGES[stored]?.let { return UiText.Res(it) }
    SERVER_HTTP.matchEntire(stored)?.let { return UiText.Res(R.string.error_server_http, listOf(it.groupValues[1].toInt())) }
    GUIDE_HTTP.matchEntire(stored)?.let { return UiText.Res(R.string.error_epg_http, listOf(it.groupValues[1].toInt())) }
    WAIT_PIN.matchEntire(stored)?.let { return waitPinText(it.groupValues[1].toInt()) }
    SOURCES_FAILED.matchEntire(stored)?.let {
        val failed = it.groupValues[1].toInt()
        return UiText.Plural(R.plurals.error_epg_sources_failed, failed, listOf(failed, it.groupValues[2].toInt()))
    }
    if (stored.startsWith(COPY_NOTICE_PREFIX) && stored.endsWith(".")) {
        val date = stored.substring(COPY_NOTICE_PREFIX.length, stored.length - 1)
        // Stored as English "d MMM"; a date that does not read that way is shown as it was stored.
        val day = runCatching { MonthDay.parse(date, COPY_NOTICE_DATE) }.getOrNull()
        return UiText.Res(R.string.error_file_copy_notice, listOf(day?.let { UiText.Day(it, R.string.format_day_month) } ?: date))
    }
    if (stored == CANNOT_CREATE_PREFIX + RECORDINGS_FOLDER) {
        return UiText.Res(R.string.error_storage_cannot_create, listOf(RECORDINGS_FOLDER))
    }
    if (stored.startsWith(NAS_UNREACHABLE_PREFIX) && stored.endsWith(".") && stored.length > NAS_UNREACHABLE_PREFIX.length + 1) {
        return UiText.Res(R.string.error_storage_nas_unreachable, listOf(stored.substring(NAS_UNREACHABLE_PREFIX.length, stored.length - 1)))
    }
    if (stored.startsWith(COULD_NOT_REACH_PREFIX)) {
        return UiText.Res(R.string.error_could_not_reach_server, listOf(UiText.Raw(stored.removePrefix(COULD_NOT_REACH_PREFIX))))
    }
    return UiText.Raw(stored)
}
