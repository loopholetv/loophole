package io.github.loopholetv.backup

import io.github.loopholetv.R
import io.github.loopholetv.i18n.UiText
import java.text.Normalizer
import java.time.ZoneId

/** Shortest backup password, in characters (code points). */
const val MIN_BACKUP_PASSWORD = 6

/** Longest backup password a field accepts. */
const val MAX_BACKUP_PASSWORD = 128

/** [folder] is where the backup went, as [BackupTarget.label] names it. */
fun backupSavedText(folder: UiText, skipped: Int): UiText {
    val saved = UiText.Res(R.string.backup_saved, listOf(folder))
    return if (skipped > 0) sentence(saved, UiText.Plural(R.plurals.backup_files_too_large, skipped)) else saved
}

/** [reason] is one of the short sentences [saveFailureReason] gives, or null when none is known. */
fun saveFailedText(reason: UiText?): UiText {
    val failed = UiText.Res(R.string.backup_save_failed)
    return if (reason != null) sentence(failed, reason) else failed
}

fun backupRestoredText(skipped: Int, fromPhone: Boolean = false): UiText {
    val head = UiText.Res(if (fromPhone) R.string.backup_restored_from_phone else R.string.backup_restored)
    return if (skipped > 0) sentence(head, UiText.Plural(R.plurals.backup_files_missing, skipped)) else head
}

/** The restore confirmation's body; the date is the backup's, in the TV's own [zone]. */
fun restoreConfirmBody(info: BackupInfo, zone: ZoneId): UiText =
    UiText.Res(R.string.backup_restore_body, listOf(UiText.Moment(info.createdAt, zone, R.string.format_backup_date), info.tvName))

/** What to tell the person about a read that gave no backup to restore; null when it didn't fail. */
fun backupProblemText(r: BackupRead): UiText? = when (r) {
    BackupRead.NotBackup -> UiText.Res(R.string.backup_not_a_backup)
    BackupRead.Newer -> UiText.Res(R.string.backup_newer_version)
    BackupRead.WrongPassword -> UiText.Res(R.string.backup_wrong_password)
    BackupRead.Failed -> UiText.Res(R.string.backup_restore_failed)
    is BackupRead.Info, is BackupRead.Contents, BackupRead.NeedsPassword -> null
}

/** Why a new backup password is refused, or null when it will do. */
fun passwordProblem(pw: String): UiText? {
    val length = Normalizer.normalize(pw, Normalizer.Form.NFC).let { it.codePointCount(0, it.length) }
    return when {
        length < MIN_BACKUP_PASSWORD -> UiText.Plural(R.plurals.backup_password_min, MIN_BACKUP_PASSWORD)
        length > MAX_BACKUP_PASSWORD -> UiText.Plural(R.plurals.backup_password_max, MAX_BACKUP_PASSWORD)
        else -> null
    }
}

/** [first] with [then] after it, as the language writes two sentences in a row. */
private fun sentence(first: UiText, then: UiText): UiText = UiText.Res(R.string.backup_note_join, listOf(first, then))
