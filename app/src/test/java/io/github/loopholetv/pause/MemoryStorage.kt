package io.github.loopholetv.pause

import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.record.storage.RecordingStorage
import io.github.loopholetv.record.storage.StorageResult
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap

/** Files in memory, for the hub and server tests: a settable amount of free space and a switch that makes writes fail. */
internal class MemoryStorage(@Volatile var free: Long? = 100L shl 30) : RecordingStorage {
    private class Blob { var data = ByteArray(0) }

    private val files = ConcurrentHashMap<String, Blob>()
    @Volatile var failWrites = false

    override val id = "memory"
    override val label = UiText.Raw("Memory")
    override suspend fun test() = StorageResult.Ok
    override suspend fun freeBytes(): Long? = free

    val names: List<String> get() = files.keys.sorted()
    val totalBytes: Long get() = files.values.sumOf { synchronized(it) { it.data.size.toLong() } }

    override suspend fun openAppend(name: String): OutputStream {
        if (failWrites) throw IOException("gone")
        val blob = files.getOrPut(name) { Blob() }
        return object : OutputStream() {
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
            override fun write(b: ByteArray, off: Int, len: Int) {
                if (failWrites) throw IOException("gone")
                synchronized(blob) { blob.data += b.copyOfRange(off, off + len) }
            }
        }
    }

    override suspend fun size(name: String): Long? = files[name]?.let { synchronized(it) { it.data.size.toLong() } }

    override suspend fun openRead(name: String, offset: Long): InputStream {
        val blob = files[name] ?: throw IOException("missing")
        return synchronized(blob) { ByteArrayInputStream(blob.data.copyOf(), offset.toInt(), blob.data.size) }
    }

    override suspend fun delete(name: String): Boolean = files.remove(name) != null

    override suspend fun listNames(folder: String): List<String> =
        files.keys.filter { it.startsWith("$folder/") }.map { it.removePrefix("$folder/") }

    override suspend fun deleteFolder(folder: String): Boolean {
        val gone = files.keys.filter { it.startsWith("$folder/") }
        gone.forEach { files.remove(it) }
        return gone.isNotEmpty()
    }
}
