package io.github.loopholetv.record.storage

import android.content.Context
import android.os.StatFs
import io.github.loopholetv.R
import io.github.loopholetv.i18n.UiText
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Recordings in a folder on the TV's own storage or a mounted volume. */
class LocalDirStorage(
    private val dir: File,
    override val label: UiText,
    override val id: String,
    private val freeSpace: (File) -> Long?,
) : RecordingStorage {
    private val folder get() = File(dir, RECORDINGS_FOLDER)

    override suspend fun test(): StorageResult = withContext(Dispatchers.IO) {
        var probe: File? = null
        try {
            probe = ensureFolder().resolve(PROBE_NAME)
            probe.writeText("loophole")
            if (probe.readText() == "loophole") StorageResult.Ok else StorageResult.Failed(READ_BACK_MESSAGE)
        } catch (e: Exception) {
            StorageResult.Failed(e.message ?: STORAGE_WRITE_MESSAGE)
        } finally {
            probe?.delete()
        }
    }

    override suspend fun freeBytes(): Long? = withContext(Dispatchers.IO) { freeSpace(dir) }

    override suspend fun openAppend(name: String): OutputStream = withContext(Dispatchers.IO) {
        val file = ensureFolder().resolve(name)
        file.parentFile?.let { if (!it.isDirectory && !it.mkdirs() && !it.isDirectory) throw java.io.IOException(CANNOT_CREATE_PREFIX + it.name) }
        FileOutputStream(file, true)
    }

    override suspend fun size(name: String): Long? = withContext(Dispatchers.IO) {
        folder.resolve(name).takeIf { it.isFile }?.length()
    }

    override suspend fun openRead(name: String, offset: Long): InputStream = withContext(Dispatchers.IO) {
        val raf = RandomAccessFile(folder.resolve(name), "r")
        raf.seek(offset)
        java.nio.channels.Channels.newInputStream(raf.channel)
    }

    override suspend fun delete(name: String): Boolean = withContext(Dispatchers.IO) {
        val f = folder.resolve(name)
        f.isFile && f.delete()
    }

    override suspend fun listNames(folder: String): List<String> = withContext(Dispatchers.IO) {
        this@LocalDirStorage.folder.resolve(folder).listFiles()?.filter { it.isFile }?.map { it.name }.orEmpty()
    }

    override suspend fun deleteFolder(folder: String): Boolean = withContext(Dispatchers.IO) {
        val f = this@LocalDirStorage.folder.resolve(folder)
        f.isDirectory && f.deleteRecursively()
    }

    private fun ensureFolder(): File {
        val f = folder
        if (!f.isDirectory && !f.mkdirs() && !f.isDirectory) throw java.io.IOException(CANNOT_CREATE_PREFIX + RECORDINGS_FOLDER)
        return f
    }

    companion object {
        fun internal(context: Context): LocalDirStorage? {
            val dir = context.getExternalFilesDir(null) ?: return null
            return LocalDirStorage(dir, UiText.Res(R.string.record_internal_label), "internal") { dir -> runCatching { StatFs(dir.path).availableBytes }.getOrNull() }
        }
    }
}
