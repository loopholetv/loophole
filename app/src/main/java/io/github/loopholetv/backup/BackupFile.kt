package io.github.loopholetv.backup

import com.squareup.moshi.JsonDataException
import com.squareup.moshi.JsonEncodingException
import com.squareup.moshi.JsonReader
import com.squareup.moshi.JsonWriter
import io.github.loopholetv.setup.SetupBundle
import io.github.loopholetv.setup.SetupJson
import io.github.loopholetv.setup.discardFiles
import okio.Buffer
import okio.BufferedSource
import okio.buffer
import okio.sink
import okio.source
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import java.time.Instant
import java.time.temporal.ChronoUnit

/** What a backup says about itself, read before it is restored. */
data class BackupInfo(val createdAt: Instant, val tvName: String, val encrypted: Boolean)

/** The outcome of [BackupFile.inspect] or [BackupFile.read]. */
sealed interface BackupRead {
    data class Info(val info: BackupInfo) : BackupRead

    /** [SetupBundle.toString] keeps the bundle's logins out of this one's. */
    data class Contents(val info: BackupInfo, val bundle: SetupBundle) : BackupRead

    /** Encrypted, and no password was given. */
    data object NeedsPassword : BackupRead

    data object WrongPassword : BackupRead

    /** Not a backup, damaged, cut short, or from a bundle version no backup was written with. */
    data object NotBackup : BackupRead

    /** Written by a newer Loophole. */
    data object Newer : BackupRead

    /** Reading failed: the drive or source gave an I/O error, or the playlist files couldn't be staged. */
    data object Failed : BackupRead
}

/**
 * A backup file: `{"format":"loophole-backup","version":1,"createdAt":…,"tvName":…,"bundle":…}`
 * with the setup bundle's own JSON inside, written in that key order. With a password the whole
 * JSON is inside a [BackupCipher] container, so nothing about it shows. Both forms stream: neither
 * the JSON nor the ciphertext is held whole.
 */
object BackupFile {
    const val FORMAT = "loophole-backup"
    const val VERSION = 1
    const val EXTENSION = "loophole"
    const val MIME = "application/octet-stream"

    /** Leading whitespace tolerated before a plain backup's `{`. */
    private const val MAX_LEADING_WHITESPACE = 1024L

    /** Longest `createdAt` or `tvName` read. */
    private const val MAX_INFO_CHARS = 256

    /** The most raw JSON such a string can take: every character a `\uXXXX` escape, plus the quotes. */
    private const val MAX_INFO_RAW_BYTES = MAX_INFO_CHARS * 6L + 2

    /**
     * Streams a backup of [bundle] onto [out] (encrypted when [password] is given) and closes it.
     * On failure [out] is closed without a final chunk, so a partial file never reads as a backup.
     */
    fun write(
        out: OutputStream,
        bundle: SetupBundle,
        createdAt: Instant,
        tvName: String,
        password: String?,
        random: SecureRandom = SecureRandom(),
        iterations: Int = BackupCipher.ITERATIONS,
    ) {
        try {
            val target = if (password == null) out else BackupCipher.encrypting(out, password, random, iterations)
            val w = JsonWriter.of(target.sink().buffer())
            w.serializeNulls = true
            w.beginObject()
            w.name("format").value(FORMAT)
            w.name("version").value(VERSION.toLong())
            w.name("createdAt").value(createdAt.truncatedTo(ChronoUnit.SECONDS).toString())
            w.name("tvName").value(tvName)
            w.name("bundle")
            SetupJson.writeBundle(w, bundle)
            w.endObject()
            // Seals the final chunk, then closes out.
            w.close()
        } catch (e: Throwable) {
            runCatching { out.close() }
            throw e
        }
    }

    /**
     * Reads a backup's [BackupInfo] from [input] (closed when done), up to its bundle's version:
     * nothing is staged.
     */
    fun inspect(input: InputStream, password: String?): BackupRead = closing(input) {
        open(input, password) { r, encrypted -> readEnvelope(r, encrypted, stage = null) }
    }

    /**
     * Reads a whole backup from [input] (closed when done), staging playlist file contents through
     * [stage] as Copy setup does. On any result but [BackupRead.Contents] every staged temp is gone.
     */
    fun read(input: InputStream, password: String?, stage: () -> Pair<File, OutputStream>?): BackupRead = closing(input) {
        open(input, password) { r, encrypted -> readEnvelope(r, encrypted, stage) }
    }

    /** Closing can't fail the read once its result (and any staged files) is in hand. */
    private inline fun closing(input: InputStream, block: () -> BackupRead): BackupRead =
        try {
            block()
        } finally {
            runCatching { input.close() }
        }

    /** Tells the two forms apart, opens the container if needed, and hands [body] the JSON. */
    private fun open(input: InputStream, password: String?, body: (JsonReader, Boolean) -> BackupRead): BackupRead {
        val source = input.source().buffer()
        return try {
            val encrypted = when {
                startsWithMagic(source) -> true
                startsWithBrace(source) -> false
                else -> return BackupRead.NotBackup
            }
            val json = if (encrypted) {
                BackupCipher.decrypting(source.inputStream(), password ?: return BackupRead.NeedsPassword).source().buffer()
            } else {
                source
            }
            body(JsonReader.of(json), encrypted)
        } catch (e: Exception) {
            outcomeOf(e)
        }
    }

    /**
     * What a failure means. Damage, malformed JSON and input that ends early mean no usable backup;
     * any other I/O error came from the drive, the source or the disk staging the files.
     */
    private fun outcomeOf(e: Exception): BackupRead = when (e) {
        is BackupCipher.WrongPasswordException -> BackupRead.WrongPassword
        is BackupCipher.NewerBackupException -> BackupRead.Newer
        is BackupCipher.DamagedBackupException, is JsonEncodingException, is EOFException -> BackupRead.NotBackup
        is IOException -> BackupRead.Failed
        else -> BackupRead.NotBackup
    }

    private fun startsWithMagic(source: BufferedSource): Boolean {
        val magic = BackupCipher.MAGIC.toByteArray(Charsets.US_ASCII)
        return source.request(magic.size.toLong()) && BackupCipher.isEncrypted(source.peek().readByteArray(magic.size.toLong()))
    }

    private fun startsWithBrace(source: BufferedSource): Boolean {
        val peek = source.peek()
        var seen = 0L
        while (seen <= MAX_LEADING_WHITESPACE && peek.request(1)) {
            when (peek.readByte().toInt().toChar()) {
                '{' -> return true
                ' ', '\t', '\n', '\r' -> seen++
                else -> return false
            }
        }
        return false
    }

    // Backups are kept for years. This reader must keep accepting every backup format version up to VERSION
    // and every setup bundle version a backup was ever written with (2 and later). Unlike a copy between TVs,
    // an older bundle version is never turned away: when the bundle version changes, add a reader for the old one here.

    /**
     * Reads the envelope. With [stage] null (inspect) it stops at the bundle's version once the info
     * is known; otherwise it reads the bundle and checks the document ends after the envelope, which
     * forces an encrypted backup's final chunk to be read and authenticated.
     */
    private fun readEnvelope(r: JsonReader, encrypted: Boolean, stage: (() -> Pair<File, OutputStream>?)?): BackupRead {
        var bundle: SetupBundle? = null
        try {
            readHead(r)?.let { return it }
            var createdAt: Instant? = null
            var tvName: String? = null
            var sawBundle = false
            while (r.hasNext()) {
                when (r.nextName()) {
                    "createdAt" -> {
                        if (createdAt != null) throw JsonDataException("repeated createdAt") // not UI text
                        createdAt = Instant.parse(r.infoString())
                    }
                    "tvName" -> {
                        if (tvName != null) throw JsonDataException("repeated tvName") // not UI text
                        tvName = r.infoString()
                    }
                    "bundle" -> {
                        if (sawBundle) throw JsonDataException("repeated bundle") // not UI text
                        sawBundle = true
                        if (stage == null) {
                            inspectBundle(r)?.let { return it }
                            if (createdAt != null && tvName != null) return BackupRead.Info(BackupInfo(createdAt, tvName, encrypted))
                            skipRest(r)
                        } else {
                            when (val b = SetupJson.readBundleValue(r, stage)) {
                                is SetupJson.BundleRead.Ok -> bundle = b.bundle
                                is SetupJson.BundleRead.OtherVersion -> return bundleVersionOutcome(b.version) ?: BackupRead.NotBackup
                                is SetupJson.BundleRead.Failed -> return outcomeOf(b.error)
                                SetupJson.BundleRead.Malformed -> return BackupRead.NotBackup
                            }
                        }
                    }
                    "format", "version" -> throw JsonDataException("repeated key") // not UI text
                    else -> r.skipValue()
                }
            }
            r.endObject()
            val info = BackupInfo(createdAt ?: return fail(bundle), tvName ?: return fail(bundle), encrypted)
            if (stage == null) return if (sawBundle) BackupRead.Info(info) else BackupRead.NotBackup
            if (r.peek() != JsonReader.Token.END_DOCUMENT) throw JsonDataException("trailing data") // not UI text
            return BackupRead.Contents(info, bundle ?: return BackupRead.NotBackup)
        } catch (e: Exception) {
            // The bundle read so far is dropped, whatever went wrong after it.
            bundle?.discardFiles()
            return outcomeOf(e)
        }
    }

    /** Opens the bundle and reads only its version, which comes first; null when this Loophole can read it. */
    private fun inspectBundle(r: JsonReader): BackupRead? {
        r.beginObject()
        if (!r.hasNext() || r.nextName() != "version") return BackupRead.NotBackup
        if (r.peek() != JsonReader.Token.NUMBER) return BackupRead.NotBackup
        return bundleVersionOutcome(r.nextLong())
    }

    /** Null for a bundle version this reader takes (the current one and the one before it, which has no profiles); a newer one is [BackupRead.Newer], and no backup was written with an older one. */
    private fun bundleVersionOutcome(version: Long): BackupRead? = when {
        version > SetupBundle.VERSION -> BackupRead.Newer
        version < SetupBundle.MIN_VERSION -> BackupRead.NotBackup
        else -> null
    }

    /** Passes over the rest of the open object (an inspected bundle) without keeping any of it. */
    private fun skipRest(r: JsonReader) {
        while (r.hasNext()) {
            r.skipName()
            r.skipValue()
        }
        r.endObject()
    }

    /**
     * A short string ([MAX_INFO_CHARS] at most), read without ever holding more than its bounded raw
     * text, so a crafted file can't make the TV load a huge value.
     */
    private fun JsonReader.infoString(): String {
        if (peek() != JsonReader.Token.STRING) throw JsonDataException("expected a string") // not UI text
        val raw = nextSource().use { source ->
            if (source.request(MAX_INFO_RAW_BYTES + 1)) throw JsonDataException("value too long") // not UI text
            source.readByteString()
        }
        val text = JsonReader.of(Buffer().write(raw)).nextString()
        if (text.length > MAX_INFO_CHARS) throw JsonDataException("value too long") // not UI text
        return text
    }

    /** Opens the envelope and checks its format then its version, which come first; null when both are fine. */
    private fun readHead(r: JsonReader): BackupRead? {
        r.beginObject()
        if (!r.hasNext() || r.nextName() != "format") return BackupRead.NotBackup
        if (r.peek() != JsonReader.Token.STRING || r.nextString() != FORMAT) return BackupRead.NotBackup
        if (!r.hasNext() || r.nextName() != "version") return BackupRead.NotBackup
        if (r.peek() != JsonReader.Token.NUMBER) return BackupRead.NotBackup
        val version = r.nextLong()
        return when {
            version > VERSION -> BackupRead.Newer
            version < 1 -> BackupRead.NotBackup
            else -> null
        }
    }

    private fun fail(bundle: SetupBundle?): BackupRead {
        bundle?.discardFiles()
        return BackupRead.NotBackup
    }
}
