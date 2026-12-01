package io.github.loopholetv.backup

import java.text.Normalizer
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Shortest backup password, in characters (code points). */
const val MIN_BACKUP_PASSWORD = 6

/** Longest backup password a field accepts. */
const val MAX_BACKUP_PASSWORD = 128

fun backupSavedText(folder: String, skipped: Int): String =
    "Backup saved to $folder" + if (skipped > 0) ". ${filesTooLarge(skipped)}" else ""

private fun filesTooLarge(n: Int) =
    if (n == 1) "1 playlist file was too large to include." else "$n playlist files were too large to include."

/** [reason] is one of the short sentences [saveFailureReason] gives, or null when none is known. */
fun saveFailedText(reason: String?): String =
    "Couldn't save the backup" + if (reason != null) ". $reason" else ""

fun backupRestoredText(skipped: Int, fromPhone: Boolean = false): String {
    val head = if (fromPhone) "Backup restored from your phone" else "Backup restored"
    val missing = when {
        skipped <= 0 -> ""
        skipped == 1 -> ". 1 playlist file wasn't in the backup."
        else -> ". $skipped playlist files weren't in the backup."
    }
    return head + missing
}

/** The restore confirmation's body; the date is the backup's, in the TV's own [zone]. */
fun restoreConfirmBody(info: BackupInfo, zone: ZoneId, locale: Locale = Locale.getDefault()): String {
    val date = DateTimeFormatter.ofPattern("d MMM yyyy", locale).withZone(zone).format(info.createdAt)
    return "It replaces this TV's playlists, channel edits, favourites and settings. Backup from $date on ${info.tvName}."
}

/** What to tell the person about a read that gave no backup to restore; null when it didn't fail. */
fun backupProblemText(r: BackupRead): String? = when (r) {
    BackupRead.NotBackup -> "This isn't a Loophole backup"
    BackupRead.Newer -> "This backup is from a newer version of Loophole. Update this TV first."
    BackupRead.WrongPassword -> "Wrong password"
    BackupRead.Failed -> "Couldn't restore the backup"
    is BackupRead.Info, is BackupRead.Contents, BackupRead.NeedsPassword -> null
}

/** Why a new backup password is refused, or null when it will do. */
fun passwordProblem(pw: String): String? {
    val length = Normalizer.normalize(pw, Normalizer.Form.NFC).let { it.codePointCount(0, it.length) }
    return when {
        length < MIN_BACKUP_PASSWORD -> "Use at least $MIN_BACKUP_PASSWORD characters"
        length > MAX_BACKUP_PASSWORD -> "Use at most $MAX_BACKUP_PASSWORD characters"
        else -> null
    }
}
