package io.github.loopholetv.ui.backup

import io.github.loopholetv.R
import io.github.loopholetv.backup.BackupSaved
import io.github.loopholetv.backup.BackupTarget
import io.github.loopholetv.backup.backupSavedText
import io.github.loopholetv.backup.passwordProblem
import io.github.loopholetv.backup.saveFailedText
import io.github.loopholetv.i18n.UiText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Where the save-a-backup flow is. */
sealed interface SaveStep {
    /** Waiting for the PIN, when this TV has one. */
    data object AskPin : SaveStep

    data object AskProtect : SaveStep

    /** [error] is why the last password was refused, or null for a first try. */
    data class EnterPassword(val error: UiText?) : SaveStep

    /** [first] is the password just typed; it is kept out of [toString]. */
    data class ConfirmPassword(val first: String) : SaveStep {
        override fun toString() = "ConfirmPassword(first=***)"
    }

    data class ChooseTarget(val targets: List<BackupTarget>, val usbPickable: Boolean) : SaveStep

    data object Saving : SaveStep

    data class Done(val message: UiText, val failed: Boolean) : SaveStep
}

/**
 * The steps of saving a backup from the TV: PIN, an optional password, then where to save it. The
 * password lives only in this object, and is dropped once the save is over or the flow is closed.
 * Each call only counts in the step it belongs to, so a stray repeat does nothing.
 */
class SaveBackupFlow(
    private val write: suspend (BackupTarget, String?) -> BackupSaved,
    private val targets: () -> List<BackupTarget>,
    private val usbPickable: () -> Boolean,
    private val scope: CoroutineScope,
) {
    private val _step = MutableStateFlow<SaveStep>(SaveStep.AskPin)
    val step: StateFlow<SaveStep> = _step.asStateFlow()

    private val _closed = MutableStateFlow(false)
    val closed: StateFlow<Boolean> = _closed.asStateFlow()

    private var password: String? = null
    private var job: Job? = null

    fun pinResult(ok: Boolean) {
        if (_closed.value || _step.value != SaveStep.AskPin) return
        if (ok) _step.value = SaveStep.AskProtect else close()
    }

    fun noPassword() {
        if (_closed.value || _step.value != SaveStep.AskProtect) return
        password = null
        toTargets()
    }

    fun addPassword() {
        if (_closed.value || _step.value != SaveStep.AskProtect) return
        _step.value = SaveStep.EnterPassword(null)
    }

    fun enterPassword(pw: String) {
        if (_closed.value || _step.value !is SaveStep.EnterPassword) return
        val problem = passwordProblem(pw)
        _step.value = if (problem != null) SaveStep.EnterPassword(problem) else SaveStep.ConfirmPassword(pw)
    }

    fun confirmPassword(pw: String) {
        if (_closed.value) return
        val first = (_step.value as? SaveStep.ConfirmPassword)?.first ?: return
        if (pw != first) {
            _step.value = SaveStep.EnterPassword(UiText.Res(R.string.backup_passwords_mismatch))
            return
        }
        password = pw
        toTargets()
    }

    private fun toTargets() {
        _step.value = SaveStep.ChooseTarget(targets(), usbPickable())
    }

    fun choose(target: BackupTarget) {
        if (_closed.value || _step.value !is SaveStep.ChooseTarget) return
        _step.value = SaveStep.Saving
        val pw = password
        job = scope.launch {
            val done = try {
                when (val r = write(target, pw)) {
                    is BackupSaved.Saved -> SaveStep.Done(backupSavedText(r.folder, r.skippedFiles), failed = false)
                    is BackupSaved.Failed -> SaveStep.Done(saveFailedText(r.reason), failed = true)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Whatever went wrong, the cause stays out of the message.
                SaveStep.Done(saveFailedText(null), failed = true)
            }
            if (!_closed.value) _step.value = done
            password = null
        }
    }

    /** Download wasn't allowed on this Android version: the save ends with that reason. */
    fun downloadNotAllowed() {
        if (_closed.value || _step.value !is SaveStep.ChooseTarget) return
        password = null
        _step.value = SaveStep.Done(saveFailedText(UiText.Res(R.string.backup_download_denied)), failed = true)
    }

    /** Closes the flow; a save still running is stopped and its partial file removed. */
    fun close() {
        password = null
        job?.cancel()
        // Back to a neutral step so a typed password isn't kept in the last one.
        _step.value = SaveStep.AskPin
        _closed.value = true
    }
}
