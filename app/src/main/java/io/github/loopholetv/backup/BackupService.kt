package io.github.loopholetv.backup

import io.github.loopholetv.data.parental.PinCleared
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.setup.SetupBundle
import io.github.loopholetv.setup.SetupExportResult
import io.github.loopholetv.setup.SetupImportResult
import io.github.loopholetv.setup.discardFiles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import java.time.Instant
import java.time.ZoneId

/** Where a backup is read from; each call opens the file afresh. */
fun interface BackupSource {
    @Throws(IOException::class)
    fun open(): InputStream
}

sealed interface BackupSaved {
    /** [skippedFiles] local playlist files were left out of the backup. */
    data class Saved(val folder: UiText, val skippedFiles: Int) : BackupSaved

    /** [reason] is a short sentence for the person, or null when none is known. */
    data class Failed(val reason: UiText?) : BackupSaved
}

sealed interface BackupRestored {
    data class Restored(val skippedFiles: Int) : BackupRestored

    data object Failed : BackupRestored
}

/**
 * Writes this TV's setup to a backup file and puts one back. The export, import and refresh are
 * the setup copy's own, so a restored backup lands as a copied setup does.
 *
 * Backups hold playlist logins and the PIN hash: nothing here logs them or puts them in a message,
 * and [write], [writeTo] and [restore] each need a [PinCleared], so a locked TV can't be read or
 * replaced through them.
 */
class BackupService(
    private val export: suspend (String) -> SetupExportResult,
    private val import: suspend (SetupBundle) -> SetupImportResult,
    private val afterImport: suspend (SetupImportResult.Ok) -> Unit,
    private val create: (BackupTarget, java.time.LocalDate) -> BackupDestination,
    private val tvName: suspend () -> String,
    private val stage: () -> Pair<File, OutputStream>?,
    private val scope: CoroutineScope,
    private val clock: () -> Instant = Instant::now,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val random: SecureRandom = SecureRandom(),
) {
    private val _messages = MutableSharedFlow<UiText>(extraBufferCapacity = 4)

    /** Announcements for the TV's screen, such as a restore finished from the phone. */
    val messages: SharedFlow<UiText> = _messages.asSharedFlow()

    private fun today() = clock().atZone(zone()).toLocalDate()

    /** The name a backup made now gets when nothing else is in the folder. */
    fun todayFileName(): String = backupFileName(today(), emptySet())

    /**
     * Exports this TV's setup and saves it to [target], encrypted when [password] is given. Any failure
     * removes the partial file and gives [BackupSaved.Failed]. [cleared] is required because the
     * backup carries the playlist logins and the PIN hash.
     */
    @Suppress("UNUSED_PARAMETER")
    suspend fun write(target: BackupTarget, password: String?, cleared: PinCleared): BackupSaved = withContext(Dispatchers.IO) {
        var dest: BackupDestination? = null
        var bundle: SetupBundle? = null
        try {
            val name = tvName()
            val exported = export(name)
            bundle = exported.bundle
            val now = clock()
            dest = create(target, now.atZone(zone()).toLocalDate())
            BackupFile.write(dest.stream, bundle, now, name, password, random)
            dest.commit()
            BackupSaved.Saved(target.label, exported.skippedLargeFiles)
        } catch (e: Throwable) {
            dest?.let { runCatching { it.discard() } }
            if (e is CancellationException || e !is Exception) throw e
            BackupSaved.Failed(saveFailureReason(e, target))
        } finally {
            bundle?.discardFiles()
        }
    }

    /**
     * Writes a backup of this TV onto [out] (closed when done) and returns how many playlist files
     * were left out. [cleared] is required because the backup carries the playlist logins and the PIN hash.
     *
     * @throws IOException when writing fails.
     */
    @Suppress("UNUSED_PARAMETER")
    suspend fun writeTo(out: OutputStream, password: String?, cleared: PinCleared): Int = withContext(Dispatchers.IO) {
        var bundle: SetupBundle? = null
        try {
            val name = tvName()
            val exported = export(name)
            bundle = exported.bundle
            BackupFile.write(out, bundle, clock(), name, password, random)
            exported.skippedLargeFiles
        } catch (e: IOException) {
            runCatching { out.close() }
            throw e
        } catch (e: Exception) {
            runCatching { out.close() }
            if (e is CancellationException) throw e
            // The caller handles one kind of failure; the cause stays out of the message.
            throw IOException("Couldn't write the backup", e) // not UI text
        } finally {
            bundle?.discardFiles()
        }
    }

    /** Reads a backup's details without staging anything. */
    suspend fun inspect(source: BackupSource, password: String?): BackupRead = withContext(Dispatchers.IO) {
        val input = openOrNull(source) ?: return@withContext BackupRead.Failed
        BackupFile.inspect(input, password)
    }

    /** Reads a whole backup; the playlist files in it are staged until [restore] or the contents are dropped. */
    suspend fun read(source: BackupSource, password: String?): BackupRead = withContext(Dispatchers.IO) {
        val input = openOrNull(source) ?: return@withContext BackupRead.Failed
        BackupFile.read(input, password, stage)
    }

    private fun openOrNull(source: BackupSource): InputStream? =
        try {
            source.open()
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }

    /**
     * Replaces this TV's setup with [contents]. [cleared] is required because the backup brings
     * logins and a PIN of its own. The refresh that follows runs on its own, so this returns as soon
     * as the setup is replaced. From the phone, the TV is told on [messages].
     */
    @Suppress("UNUSED_PARAMETER")
    suspend fun restore(contents: BackupRead.Contents, cleared: PinCleared, fromPhone: Boolean = false): BackupRestored =
        // Not cancellable: once the setup is being replaced, the follow-up refresh must be scheduled
        // even if the caller goes away, or the screens would keep showing the old setup.
        withContext(Dispatchers.IO + NonCancellable) {
            val result = try {
                import(contents.bundle)
            } catch (_: Exception) {
                SetupImportResult.Failed
            } catch (_: OutOfMemoryError) {
                SetupImportResult.Failed
            } finally {
                contents.bundle.discardFiles()
            }
            when (result) {
                is SetupImportResult.Ok -> {
                    scope.launch { afterImport(result) }
                    if (fromPhone) _messages.tryEmit(backupRestoredText(result.skippedFiles, fromPhone = true))
                    BackupRestored.Restored(result.skippedFiles)
                }
                SetupImportResult.Failed -> BackupRestored.Failed
            }
        }
}
