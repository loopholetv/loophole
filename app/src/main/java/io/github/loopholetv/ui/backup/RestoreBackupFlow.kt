package io.github.loopholetv.ui.backup

import io.github.loopholetv.R
import io.github.loopholetv.backup.BackupRead
import io.github.loopholetv.backup.BackupRestored
import io.github.loopholetv.backup.BackupSource
import io.github.loopholetv.backup.backupProblemText
import io.github.loopholetv.backup.backupRestoredText
import io.github.loopholetv.backup.restoreConfirmBody
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.setup.discardFiles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.time.ZoneId

private val RESTORE_FAILED = UiText.Res(R.string.backup_restore_failed)
private val WRONG_PASSWORD = UiText.Res(R.string.backup_wrong_password)

/** Where the restore-a-backup flow is. */
sealed interface RestoreStep {
    /** Waiting for a file to be chosen. */
    data object Pick : RestoreStep

    /** Reading the backup's details. */
    data object Checking : RestoreStep

    /** [error] is why the last password was refused, or null for a first try. */
    data class Password(val error: UiText?) : RestoreStep

    data class Confirm(val body: UiText) : RestoreStep

    data object Restoring : RestoreStep

    data class Done(val message: UiText, val restored: Boolean) : RestoreStep
}

/**
 * The steps of restoring a backup on the TV: choose a file, its password if it has one, the PIN,
 * then a confirmation. Nothing is read in full or replaced before the confirmation. The password
 * lives only in this object and is dropped once the restore is over or the flow is closed. Each
 * call only counts in the step it belongs to, so a stray repeat does nothing.
 */
class RestoreBackupFlow(
    private val inspect: suspend (BackupSource, String?) -> BackupRead,
    private val read: suspend (BackupSource, String?) -> BackupRead,
    private val restore: suspend (BackupRead.Contents) -> BackupRestored,
    private val askPin: suspend () -> Boolean,
    private val zone: () -> ZoneId,
    private val scope: CoroutineScope,
) {
    private val _step = MutableStateFlow<RestoreStep>(RestoreStep.Pick)
    val step: StateFlow<RestoreStep> = _step.asStateFlow()

    private val _closed = MutableStateFlow(false)
    val closed: StateFlow<Boolean> = _closed.asStateFlow()

    private var source: BackupSource? = null
    private var password: String? = null
    private var job: Job? = null

    fun picked(source: BackupSource) {
        if (_closed.value || _step.value != RestoreStep.Pick) return
        this.source = source
        check(null)
    }

    fun password(pw: String) {
        if (_closed.value || _step.value !is RestoreStep.Password) return
        check(pw)
    }

    private fun check(pw: String?) {
        val src = source ?: return
        _step.value = RestoreStep.Checking
        job = scope.launch {
            val next = guarded {
                when (val r = inspect(src, pw)) {
                    is BackupRead.Info -> {
                        password = pw
                        if (!askPin()) {
                            close()
                            return@guarded null
                        }
                        RestoreStep.Confirm(restoreConfirmBody(r.info, zone()))
                    }
                    BackupRead.NeedsPassword -> RestoreStep.Password(null)
                    BackupRead.WrongPassword -> RestoreStep.Password(WRONG_PASSWORD)
                    is BackupRead.Contents -> {
                        r.bundle.discardFiles()
                        RestoreStep.Done(RESTORE_FAILED, false)
                    }
                    else -> RestoreStep.Done(backupProblemText(r) ?: RESTORE_FAILED, false)
                }
            }
            if (next != null && !_closed.value) _step.value = next
            if (next is RestoreStep.Done) forget()
        }
    }

    fun confirm() {
        if (_closed.value || _step.value !is RestoreStep.Confirm) return
        val src = source ?: return
        val pw = password
        _step.value = RestoreStep.Restoring
        job = scope.launch {
            val done = guarded {
                when (val r = read(src, pw)) {
                    is BackupRead.Contents -> try {
                        // A flow closed since the read stops here, before anything is replaced.
                        currentCoroutineContext().ensureActive()
                        when (val result = restore(r)) {
                            is BackupRestored.Restored -> RestoreStep.Done(backupRestoredText(result.skippedFiles), true)
                            BackupRestored.Failed -> RestoreStep.Done(RESTORE_FAILED, false)
                        }
                    } finally {
                        // The files staged by the read go whether or not the restore was reached.
                        r.bundle.discardFiles()
                    }
                    else -> RestoreStep.Done(backupProblemText(r) ?: RESTORE_FAILED, false)
                }
            }
            if (done != null && !_closed.value) _step.value = done
            forget()
        }
    }

    /** Runs [block]; whatever goes wrong becomes the failure message, with the cause kept out of it. */
    private suspend fun guarded(block: suspend () -> RestoreStep?): RestoreStep? =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            RestoreStep.Done(RESTORE_FAILED, false)
        }

    private fun forget() {
        password = null
        source = null
    }

    /** Closes the flow; a read still running is stopped. */
    fun cancel() = close()

    private fun close() {
        forget()
        job?.cancel()
        // Back to a neutral step so a typed password isn't kept in the last one.
        _step.value = RestoreStep.Pick
        _closed.value = true
    }
}
