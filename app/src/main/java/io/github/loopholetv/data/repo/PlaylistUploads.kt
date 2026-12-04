package io.github.loopholetv.data.repo

import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.flow.first

private const val TEMP_PREFIX = ".up-"
private val STORED_NAME = Regex("[0-9]{1,18}\\.m3u")

/**
 * The private folder that holds playlist files sent from a phone. A stored file is named by its
 * playlist's id and nothing a user typed ever becomes part of a path. A file being received (or put
 * aside while it is replaced) is a temp whose name starts with `.up-`; temps are never counted and
 * are removed by [sweep].
 *
 * Only a file directly inside [dir], reached without a link, [isUploaded]. File IO: call off the
 * main thread.
 */
class PlaylistUploads(private val dir: File) {
    /** A new empty temp in the folder. Throws [IOException] when it can't be created. */
    fun stage(): File {
        dir.mkdirs()
        val file = File(dir, TEMP_PREFIX + UUID.randomUUID())
        if (!file.createNewFile()) throw IOException()
        return file
    }

    /** The bytes of the files kept for playlists (temps and anything else in the folder don't count). */
    fun usedBytes(): Long = dir.listFiles().orEmpty().filter { isStored(it) }.sumOf { it.length() }

    /** The size of the file kept for [playlistId], 0 when there is none. */
    fun sizeOf(playlistId: Long): Long = File(dir, storedName(playlistId)).takeIf { isStored(it) }?.length() ?: 0L

    /**
     * Whether [path] is the stored file of playlist [playlistId]: directly inside this folder, named
     * for that id, and not reached through `..` or a link. Anything else (a content address, a path
     * elsewhere, another playlist's file) is false.
     */
    fun isUploaded(path: String?, playlistId: Long): Boolean {
        if (path.isNullOrBlank()) return false
        val file = File(path)
        if (!file.isAbsolute || file.name != storedName(playlistId)) return false
        return try {
            val real = file.canonicalFile
            real.name == file.name && real.parentFile == dir.canonicalFile
        } catch (_: IOException) {
            false
        }
    }

    /**
     * Moves [temp] (made by [stage]) to be the file of [playlistId], replacing any; a rename inside
     * the folder. Throws [IllegalArgumentException] for a file that isn't a temp of this folder and
     * [IOException] when the rename fails.
     */
    fun commit(temp: File, playlistId: Long): File {
        require(isTemp(temp))
        val target = File(dir, storedName(playlistId))
        if (!temp.renameTo(target)) throw IOException()
        return target
    }

    /** Puts the file of [playlistId] aside as a temp, returned; null when there is none. */
    fun stash(playlistId: Long): File? {
        val current = File(dir, storedName(playlistId))
        if (!current.isFile) return null
        val aside = File(dir, TEMP_PREFIX + UUID.randomUUID())
        if (!current.renameTo(aside)) throw IOException()
        return aside
    }

    /** Puts a [stash]ed file back as the file of [playlistId], replacing what is there. */
    fun restore(stashed: File, playlistId: Long) {
        require(isTemp(stashed))
        if (!stashed.renameTo(File(dir, storedName(playlistId)))) throw IOException()
    }

    /** Removes the file of [playlistId]. */
    fun delete(playlistId: Long) {
        File(dir, storedName(playlistId)).delete()
    }

    /**
     * Removes temps (unless [keepTemps]) and every file that isn't a stored file of a playlist in
     * [knownIds].
     */
    fun sweep(knownIds: Set<Long>, keepTemps: Boolean = false) {
        for (file in dir.listFiles().orEmpty()) {
            val keep = when {
                file.name.startsWith(TEMP_PREFIX) -> keepTemps
                isStored(file) -> file.name.removeSuffix(".m3u").toLongOrNull() in knownIds
                else -> false
            }
            if (!keep) file.delete()
        }
    }

    private fun storedName(playlistId: Long) = "$playlistId.m3u"

    /** A regular file of a stored name, not a link. */
    private fun isStored(file: File): Boolean = STORED_NAME.matches(file.name) && file.isFile && try {
        file.canonicalFile == File(dir.canonicalFile, file.name)
    } catch (_: IOException) {
        false
    }

    private fun isTemp(file: File): Boolean = file.name.startsWith(TEMP_PREFIX) && try {
        file.canonicalFile.parentFile == dir.canonicalFile
    } catch (_: IOException) {
        false
    }
}

/** Removes the files of playlists that no longer exist in [db], and temps unless [keepTemps]. */
internal suspend fun PlaylistUploads.sweepToPlaylists(db: io.github.loopholetv.data.db.AppDatabase, keepTemps: Boolean = false) =
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        sweep(db.playlistDao().all().first().mapTo(HashSet()) { it.id }, keepTemps)
    }
