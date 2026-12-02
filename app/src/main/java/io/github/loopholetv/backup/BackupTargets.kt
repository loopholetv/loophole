package io.github.loopholetv.backup

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import io.github.loopholetv.R
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.ui.files.isTreePickerAvailable
import io.github.loopholetv.ui.files.removableVolumes
import java.io.File
import java.io.FileDescriptor
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.time.LocalDate

private const val NAME_PREFIX = "loophole-backup-"
private const val PART_SUFFIX = ".part"

/**
 * The name for a backup made on [date] (the TV's own day): `loophole-backup-2026-11-27.loophole`,
 * then `-2`, `-3` and so on once that name is in [taken]. Nothing about the TV or its playlists is in it.
 */
fun backupFileName(date: LocalDate, taken: Set<String>): String {
    val base = "$NAME_PREFIX$date"
    var name = "$base.${BackupFile.EXTENSION}"
    var n = 2
    while (name in taken) name = "$base-${n++}.${BackupFile.EXTENSION}"
    return name
}

/** A place a backup can be saved. */
sealed interface BackupTarget {
    /** What the person is told the backup was saved to. */
    val label: UiText

    /** The root of a folder on a USB drive that was picked earlier; [name] is the drive's own name. */
    data class UsbTree(val uri: Uri, val name: UiText) : BackupTarget {
        override val label get() = name
    }

    /** The shared Download folder. */
    data object Downloads : BackupTarget {
        override val label get() = UiText.Res(R.string.backup_download_target)
    }

    /** Loophole's own folder on shared storage, which needs no permission. */
    data class Folder(val dir: File) : BackupTarget {
        override val label get() = UiText.Res(R.string.files_loophole_folder)
    }
}

/**
 * Where one backup is written. [commit] makes it a finished file (after [stream] is closed) and
 * [discard] removes whatever was started; neither may be called after the other.
 */
class BackupDestination(
    val name: String,
    val stream: OutputStream,
    val commit: () -> Unit,
    val discard: () -> Unit,
)

/**
 * The places backups go and how each is written. [downloadNames] stands in for the query of this
 * app's own files in Download on Android 10 and later.
 */
class BackupTargets(
    private val context: Context,
    private val sdk: Int = Build.VERSION.SDK_INT,
    private val downloadNames: (() -> Set<String>)? = null,
    /** Flushes a written file to the drive before it is renamed into place (a seam for tests). */
    private val sync: (FileDescriptor) -> Unit = ::fsync,
) {
    /**
     * The USB folder picked earlier (when it is still writable and its grant is kept), then Download,
     * then the Loophole folder.
     */
    fun saveTargets(usbTreeUri: String): List<BackupTarget> = buildList {
        usbTree(usbTreeUri)?.let { add(it) }
        add(BackupTarget.Downloads)
        context.getExternalFilesDir(null)?.let { add(BackupTarget.Folder(it)) }
    }

    private fun usbTree(stored: String): BackupTarget.UsbTree? {
        if (stored.isBlank()) return null
        val uri = runCatching { stored.toUri() }.getOrNull() ?: return null
        val granted = context.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isWritePermission }
        if (!granted) return null
        val tree = runCatching { DocumentFile.fromTreeUri(context, uri) }.getOrNull() ?: return null
        if (!runCatching { tree.exists() && tree.canWrite() }.getOrDefault(false)) return null
        return BackupTarget.UsbTree(uri, tree.name?.takeIf { it.isNotBlank() }?.let { UiText.Raw(it) } ?: UiText.Res(R.string.files_usb_drive))
    }

    /** True when a USB drive can be picked here: one is mounted and a real folder picker exists. */
    fun usbPickable(): Boolean =
        removableVolumes(context).isNotEmpty() && isTreePickerAvailable(context.packageManager)

    /** Starts a new backup file in [target], named for [date]. Runs on IO. */
    @SuppressLint("NewApi") // The MediaStore path is taken only when the injected [sdk] is 29 or later.
    fun create(target: BackupTarget, date: LocalDate): BackupDestination = when (target) {
        is BackupTarget.UsbTree -> createInTree(target.uri, date)
        BackupTarget.Downloads ->
            if (sdk >= 29) createInMediaStore(date) else createInDirectory(publicDownloads(), date)
        is BackupTarget.Folder -> createInDirectory(target.dir, date)
    }

    private fun createInTree(uri: Uri, date: LocalDate): BackupDestination {
        val tree = DocumentFile.fromTreeUri(context, uri)?.takeIf { it.exists() } ?: throw FileNotFoundException("The folder is gone") // not UI text
        val name = backupFileName(date, tree.listFiles().mapNotNull { it.name }.toSet())
        val doc = tree.createFile(BackupFile.MIME, name) ?: throw FileNotFoundException("Couldn't create the file") // not UI text
        val stream = try {
            context.contentResolver.openOutputStream(doc.uri, "w") ?: throw IOException("Couldn't open the file") // not UI text
        } catch (e: Exception) {
            runCatching { doc.delete() }
            throw e
        }
        return BackupDestination(doc.name ?: name, stream, commit = {}, discard = { runCatching { doc.delete() } })
    }

    @RequiresApi(29)
    private fun createInMediaStore(date: LocalDate): BackupDestination {
        val resolver = context.contentResolver
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val name = backupFileName(date, (downloadNames ?: ::ownDownloadNames)())
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, BackupFile.MIME)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val row = resolver.insert(collection, values) ?: throw IOException("Couldn't create the file") // not UI text
        val stream = try {
            resolver.openOutputStream(row, "w") ?: throw IOException("Couldn't open the file") // not UI text
        } catch (e: Exception) {
            runCatching { resolver.delete(row, null, null) }
            throw e
        }
        return BackupDestination(
            name, stream,
            commit = {
                val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                if (resolver.update(row, done, null, null) < 1) throw IOException("Couldn't finish the file") // not UI text
            },
            discard = { runCatching { resolver.delete(row, null, null) } },
        )
    }

    /** The backups this app already put in Download: scoped storage shows an app only its own files there. */
    @RequiresApi(29)
    private fun ownDownloadNames(): Set<String> {
        val names = HashSet<String>()
        context.contentResolver.query(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
            "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?",
            arrayOf("$NAME_PREFIX%"),
            null,
        )?.use { c -> while (c.moveToNext()) c.getString(0)?.let(names::add) }
        return names
    }

    @Suppress("DEPRECATION") // getExternalStoragePublicDirectory: still the Download path before API 29.
    private fun publicDownloads(): File = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)

    /** Written beside its final name and renamed into place by [BackupDestination.commit]. */
    private fun createInDirectory(dir: File, date: LocalDate): BackupDestination {
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Couldn't open the folder") // not UI text
        val name = backupFileName(date, dir.list().orEmpty().toSet())
        val final = File(dir, name)
        val part = File(dir, name + PART_SUFFIX)
        val stream = SyncedOutput(part, sync)
        return BackupDestination(
            name, stream,
            commit = { if (!part.renameTo(final)) throw IOException("Couldn't finish the file") }, // not UI text
            discard = { part.delete() },
        )
    }

    /**
     * Flushes the file to the drive when closed, so a rename never publishes bytes still in memory.
     * A failed flush fails the close, and with it the save.
     */
    private class SyncedOutput(file: File, private val sync: (FileDescriptor) -> Unit) : FileOutputStream(file) {
        override fun close() {
            try {
                flush()
                sync(fd)
            } finally {
                super.close()
            }
        }
    }
}

/** Only a file system with no sync at all (EINVAL) is let off; any other failure means the bytes may not be on the drive. */
private fun fsync(fd: FileDescriptor) {
    try {
        android.system.Os.fsync(fd)
    } catch (e: android.system.ErrnoException) {
        if (e.errno != android.system.OsConstants.EINVAL) throw IOException(e)
    }
}

/**
 * A short reason a save failed, from the exception's type and errno only (its message may hold
 * paths); null when none fits.
 */
internal fun saveFailureReason(e: Throwable, target: BackupTarget): UiText? {
    val chain = generateSequence(e) { it.cause }.take(8).toList()
    val errnos = chain.filterIsInstance<android.system.ErrnoException>().map { it.errno }
    fun has(code: Int) = code in errnos
    return when {
        has(android.system.OsConstants.ENOSPC) -> UiText.Res(R.string.backup_no_space)
        target is BackupTarget.UsbTree && (
            chain.any { it is java.io.FileNotFoundException } ||
                has(android.system.OsConstants.ENODEV) || has(android.system.OsConstants.ENOENT) || has(android.system.OsConstants.EIO)
            ) -> UiText.Res(R.string.backup_usb_removed)
        chain.any { it is SecurityException } || has(android.system.OsConstants.EACCES) || has(android.system.OsConstants.EROFS) ->
            UiText.Res(R.string.backup_cannot_write)
        else -> null
    }
}
