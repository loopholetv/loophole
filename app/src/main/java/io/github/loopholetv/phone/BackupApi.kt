package io.github.loopholetv.phone

import com.squareup.moshi.JsonDataException
import com.squareup.moshi.JsonReader
import io.github.loopholetv.backup.BackupCipher
import io.github.loopholetv.backup.BackupFile
import io.github.loopholetv.backup.BackupRead
import io.github.loopholetv.backup.BackupRestored
import io.github.loopholetv.backup.BackupService
import io.github.loopholetv.backup.passwordProblem
import io.github.loopholetv.cast.net.HttpRequest
import io.github.loopholetv.cast.net.HttpResponse
import io.github.loopholetv.data.parental.PinCleared
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.security.SecureRandom
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.ByteString.Companion.toByteString

/**
 * The phone page's backup routes: download this TV's backup, and upload, inspect and restore one.
 *
 * A backup carries every playlist login and the PIN hash, so each POST needs the phone to be past
 * the PIN whenever the TV has one (whatever the Settings lock says), and the backup work itself
 * takes a [PinCleared] got at that moment. Passwords travel only in request bodies and wait in
 * memory with a one-time token: random, bound to the phone that asked, and short-lived. Only one
 * upload is staged at a time; its file goes when it is restored, replaced, expired, or the server
 * stops. Nothing here logs.
 */
class BackupApi(
    private val service: BackupService,
    private val stage: () -> Pair<File, OutputStream>?,
    private val scope: CoroutineScope,
    /** Milliseconds. */
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
) {
    /** A download asked for by [owner]; its password waits here so it never goes in a URL. */
    private class Download(val owner: String, val password: String?, val expiresAt: Long) {
        override fun toString() = "Download(expiresAt=$expiresAt)"
    }

    /** The staged upload. [inspected] and [password] are set by a successful inspect. */
    private class Upload(val token: String, val owner: String, val file: File, val encrypted: Boolean, val expiresAt: Long) {
        var inspected = false // Guarded by the api's lock.
        var password: String? = null // Guarded by the api's lock.

        override fun toString() = "Upload(encrypted=$encrypted, inspected=$inspected, expiresAt=$expiresAt)"
    }

    /** A JSON body's `token` and `password`. */
    private class Fields(val token: String?, val password: String?) {
        override fun toString() = "Fields(token=${token?.let { "***" }}, password=${password?.let { "***" }})"
    }

    private sealed interface Claim {
        data object Missing : Claim

        data object NotInspected : Claim

        class Taken(val upload: Upload) : Claim
    }

    private val lock = Any()
    private val downloads = LinkedHashMap<String, Download>() // Guarded by lock.
    private var upload: Upload? = null // Guarded by lock.

    /** The PIN proof for a request; nothing passes until the routes are registered. */
    @Volatile private var cleared: suspend (HttpRequest) -> PinCleared? = { null }

    fun register(server: PhoneServer) {
        cleared = server::pinCleared
        server.onStop(::dropAll)
        server.api("GET", DOWNLOAD, handler = ::download)
        server.api("POST", PREPARE, MAX_JSON_BODY, ::prepare)
        server.api("POST", UPLOAD, MAX_BACKUP_UPLOAD_BYTES, ::upload, UPLOAD_TIMEOUT_MS)
        server.api("POST", INSPECT, MAX_JSON_BODY, ::inspect)
        server.api("POST", RESTORE, MAX_JSON_BODY, ::restore)
    }

    /** `{"password":string|null}` → `{"token":…}` for one download within [DOWNLOAD_LIFETIME_MS]. */
    private suspend fun prepare(req: HttpRequest, res: HttpResponse) {
        if (req.path != PREPARE) return res.sendError(404, NOT_FOUND)
        sweep()
        if (cleared(req) == null) return res.sendPinRequired()
        val owner = owner(req) ?: return res.sendError(401, NOT_PAIRED)
        val fields = readFields(req) ?: return res.sendError(400, BAD_REQUEST)
        val password = fields.password?.takeIf { it.isNotEmpty() }
        if (password != null && passwordProblem(password) != null) return res.sendError(400, SHORT_PASSWORD)
        val token = newToken()
        val expiresAt = clock() + DOWNLOAD_LIFETIME_MS
        synchronized(lock) {
            while (downloads.size >= MAX_DOWNLOADS) downloads.remove(downloads.keys.first())
            downloads[token] = Download(owner, password, expiresAt)
        }
        sweepAt(expiresAt)
        res.sendJson(200) {
            beginObject()
            name("token").value(token)
            endObject()
        }
    }

    /**
     * `GET /api/backup?token=…`: streams the backup as an attachment. The token was given behind
     * the PIN; the PIN proof is taken again now, as the backup is written.
     */
    private suspend fun download(req: HttpRequest, res: HttpResponse) {
        if (req.path != DOWNLOAD) return res.sendError(404, NOT_FOUND)
        sweep()
        val owner = owner(req)
        val token = req.query["token"] ?: return res.sendError(410, EXPIRED)
        val download = synchronized(lock) {
            downloads[token]?.takeIf { it.owner == owner }?.also { downloads.remove(token) }
        } ?: return res.sendError(410, EXPIRED)
        val cleared = cleared(req) ?: return res.sendPinRequired()
        val out = StartOnWrite(res, service.todayFileName())
        try {
            service.writeTo(out, download.password, cleared)
        } catch (_: IOException) {
            // Once started, the download is just cut short, and a cut-short backup never reads as one.
            if (!out.started) res.sendError(500, BACKUP_FAILED)
        }
    }

    /** The raw file as the body → `{"token":…,"encrypted":bool}`, staged for [UPLOAD_LIFETIME_MS]. */
    private suspend fun upload(req: HttpRequest, res: HttpResponse) {
        if (req.path != UPLOAD) {
            req.discardBody()
            return res.sendError(404, NOT_FOUND)
        }
        sweep()
        if (cleared(req) == null) {
            req.discardBody()
            return res.sendPinRequired()
        }
        val owner = owner(req) ?: return res.sendError(401, NOT_PAIRED)
        // One staged upload at a time: a new one replaces it.
        dropUpload()
        val (file, out) = stage() ?: run {
            req.discardBody()
            return res.sendError(500, UPLOAD_FAILED)
        }
        var kept = false
        try {
            val encrypted = try {
                withContext(Dispatchers.IO) { receive(req, out) }
            } catch (_: IOException) {
                return res.sendError(400, UPLOAD_FAILED)
            } ?: return res.sendError(422, NOT_BACKUP)
            val token = newToken()
            val expiresAt = clock() + UPLOAD_LIFETIME_MS
            val replaced = synchronized(lock) { upload.also { upload = Upload(token, owner, file, encrypted, expiresAt) } }
            kept = true
            replaced?.file?.delete()
            sweepAt(expiresAt)
            res.sendJson(200) {
                beginObject()
                name("token").value(token)
                name("encrypted").value(encrypted)
                endObject()
            }
        } finally {
            if (!kept) file.delete()
        }
    }

    /**
     * Copies the body into [out] (closed when done): true for an encrypted backup, false for a plain
     * one, or null as soon as the first bytes show it is neither (the rest is read off unkept).
     * Counts every byte against [MAX_BACKUP_UPLOAD_BYTES], whatever the request declared.
     */
    private fun receive(req: HttpRequest, out: OutputStream): Boolean? = out.use { sink ->
        val buf = ByteArray(COPY_BUFFER)
        val head = ByteArrayOutputStream()
        var kind: Kind = Kind.UNKNOWN
        var total = 0L
        while (true) {
            val n = req.body.read(buf)
            if (n < 0) break
            total += n
            if (total > MAX_BACKUP_UPLOAD_BYTES) throw IOException("over the limit")
            if (kind == Kind.UNKNOWN) {
                head.write(buf, 0, minOf(n, HEAD_BYTES - head.size()).coerceAtLeast(0))
                kind = sniff(head.toByteArray(), complete = false)
                if (kind == Kind.NOT_BACKUP) {
                    req.discardBody()
                    return@use null
                }
            }
            sink.write(buf, 0, n)
        }
        if (kind == Kind.UNKNOWN) kind = sniff(head.toByteArray(), complete = true)
        when (kind) {
            Kind.ENCRYPTED -> true
            Kind.PLAIN -> false
            Kind.NOT_BACKUP, Kind.UNKNOWN -> null
        }
    }

    /** `{"token":…,"password":string|null}` → `{"createdAt":…,"tvName":…}`; the password is kept with the token. */
    private suspend fun inspect(req: HttpRequest, res: HttpResponse) {
        if (req.path != INSPECT) return res.sendError(404, NOT_FOUND)
        sweep()
        if (cleared(req) == null) return res.sendPinRequired()
        val fields = readFields(req) ?: return res.sendError(400, BAD_REQUEST)
        val owner = owner(req)
        val staged = synchronized(lock) { upload?.takeIf { it.token == fields.token && it.owner == owner } }
            ?: return res.sendError(410, EXPIRED)
        val password = fields.password?.takeIf { it.isNotEmpty() }
        when (val read = service.inspect({ staged.file.inputStream() }, password)) {
            is BackupRead.Info, is BackupRead.Contents -> {
                val info = if (read is BackupRead.Info) read.info else (read as BackupRead.Contents).info
                val current = synchronized(lock) {
                    (upload === staged).also {
                        if (it) {
                            staged.inspected = true
                            staged.password = password
                        }
                    }
                }
                if (!current) return res.sendError(410, EXPIRED)
                res.sendJson(200) {
                    beginObject()
                    name("createdAt").value(info.createdAt.toString())
                    name("tvName").value(info.tvName)
                    endObject()
                }
            }
            BackupRead.NeedsPassword -> res.sendError(403, NEEDS_PASSWORD)
            BackupRead.WrongPassword -> res.sendError(403, WRONG_PASSWORD)
            BackupRead.NotBackup -> {
                dropUpload(staged)
                res.sendError(422, NOT_BACKUP)
            }
            BackupRead.Newer -> {
                dropUpload(staged)
                res.sendError(422, NEWER_VERSION)
            }
            BackupRead.Failed -> res.sendError(500, RESTORE_FAILED)
        }
    }

    /** `{"token":…}` of an inspected upload → `{"ok":true,"skippedFiles":N}`; the token is used up either way. */
    private suspend fun restore(req: HttpRequest, res: HttpResponse) {
        if (req.path != RESTORE) return res.sendError(404, NOT_FOUND)
        sweep()
        val cleared = cleared(req) ?: return res.sendPinRequired()
        val fields = readFields(req) ?: return res.sendError(400, BAD_REQUEST)
        val owner = owner(req)
        val claim = synchronized(lock) {
            val staged = upload?.takeIf { it.token == fields.token && it.owner == owner }
            when {
                staged == null -> Claim.Missing
                !staged.inspected -> Claim.NotInspected
                else -> {
                    upload = null
                    Claim.Taken(staged)
                }
            }
        }
        val staged = when (claim) {
            Claim.Missing -> return res.sendError(410, EXPIRED)
            Claim.NotInspected -> return res.sendError(409, NOT_INSPECTED)
            is Claim.Taken -> claim.upload
        }
        val password = synchronized(lock) { staged.password }
        // On the long-lived scope: a phone that goes away, or the server stopping, can't cut a restore in half.
        val outcome = scope.async {
            try {
                when (val read = service.read({ staged.file.inputStream() }, password)) {
                    is BackupRead.Contents -> service.restore(read, cleared, fromPhone = true)
                    else -> BackupRestored.Failed
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                BackupRestored.Failed
            } finally {
                staged.file.delete()
            }
        }.await()
        when (outcome) {
            is BackupRestored.Restored -> res.sendJson(200) {
                beginObject()
                name("ok").value(true)
                name("skippedFiles").value(outcome.skippedFiles)
                endObject()
            }
            BackupRestored.Failed -> res.sendError(500, RESTORE_FAILED)
        }
    }

    private fun owner(req: HttpRequest): String? = cookieValue(req.headers["cookie"], PHONE_COOKIE)

    /** 32 random bytes, Base64url without padding. */
    private fun newToken(): String {
        val bytes = ByteArray(TOKEN_BYTES)
        random.nextBytes(bytes)
        return bytes.toByteString().base64Url().trimEnd('=')
    }

    /** The string `token` and `password` of a JSON body; null when it isn't a JSON object. */
    private fun readFields(req: HttpRequest): Fields? = try {
        var token: String? = null
        var password: String? = null
        req.jsonBody().use { r ->
            r.beginObject()
            while (r.hasNext()) {
                val name = r.nextName()
                if (r.peek() != JsonReader.Token.STRING) {
                    r.skipValue()
                    continue
                }
                when (name) {
                    "token" -> token = r.nextString()
                    "password" -> password = r.nextString()
                    else -> r.skipValue()
                }
            }
            r.endObject()
        }
        Fields(token, password)
    } catch (_: IOException) {
        null
    } catch (_: JsonDataException) {
        null
    }

    /** Forgets every expired token, deleting an expired upload's file. */
    private fun sweep() {
        val stale = synchronized(lock) {
            val now = clock()
            downloads.values.removeAll { now >= it.expiresAt }
            upload?.takeIf { now >= it.expiresAt }?.also { upload = null }
        }
        stale?.file?.delete()
    }

    private fun sweepAt(at: Long) {
        scope.launch {
            delay((at - clock()).coerceAtLeast(0))
            sweep()
        }
    }

    /** Deletes the staged upload, or only [which] when given and it is still the staged one. */
    private fun dropUpload(which: Upload? = null) {
        val dropped = synchronized(lock) {
            upload?.takeIf { which == null || it === which }?.also { upload = null }
        }
        dropped?.file?.delete()
    }

    private fun dropAll() {
        synchronized(lock) { downloads.clear() }
        dropUpload()
    }

    private enum class Kind { ENCRYPTED, PLAIN, NOT_BACKUP, UNKNOWN }

    /**
     * What [head] (the body's first bytes) says: the encrypted form's magic, or a `{` after a little
     * whitespace. [complete] means the body ended there.
     */
    private fun sniff(head: ByteArray, complete: Boolean): Kind {
        if (head.size >= MAGIC.size && BackupCipher.isEncrypted(head)) return Kind.ENCRYPTED
        val magicSoFar = head.size < MAGIC.size && head.indices.all { head[it] == MAGIC[it] }
        if (head.isNotEmpty() && magicSoFar) return if (complete) Kind.NOT_BACKUP else Kind.UNKNOWN
        for (b in head) {
            when (b.toInt().toChar()) {
                ' ', '\t', '\n', '\r' -> continue
                '{' -> return Kind.PLAIN
                else -> return Kind.NOT_BACKUP
            }
        }
        return if (complete || head.size >= HEAD_BYTES) Kind.NOT_BACKUP else Kind.UNKNOWN
    }

    /** Starts the attachment response at the first byte, so a failed export can still answer 500. */
    private class StartOnWrite(private val res: HttpResponse, private val fileName: String) : OutputStream() {
        var started = false
            private set

        private fun begin() {
            if (started) return
            started = true
            res.start(200, BackupFile.MIME, null, mapOf("Content-Disposition" to "attachment; filename=\"$fileName\""))
        }

        override fun write(b: Int) {
            begin()
            res.body.write(b)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            begin()
            res.body.write(b, off, len)
        }

        override fun flush() {
            if (started) res.body.flush()
        }

        override fun close() = flush()
    }

    companion object {
        const val MAX_BACKUP_UPLOAD_BYTES = 80L * 1024 * 1024
        const val UPLOAD_TIMEOUT_MS = 300_000L
        const val UPLOAD_LIFETIME_MS = 600_000L
        const val DOWNLOAD_LIFETIME_MS = 120_000L

        private const val DOWNLOAD = "/api/backup"
        private const val PREPARE = "/api/backup/prepare"
        private const val UPLOAD = "/api/backup/upload"
        private const val INSPECT = "/api/backup/inspect"
        private const val RESTORE = "/api/backup/restore"
        private const val MAX_JSON_BODY = 1024L
        private const val TOKEN_BYTES = 32

        /** Unused download tokens kept at once; the oldest goes first. */
        private const val MAX_DOWNLOADS = 8
        private const val COPY_BUFFER = 64 * 1024

        /** Enough of the body to tell the two forms apart, leading whitespace included. */
        private const val HEAD_BYTES = 1032
        private val MAGIC = BackupCipher.MAGIC.toByteArray(Charsets.US_ASCII)

        private const val NOT_FOUND = "not_found"
        private const val NOT_PAIRED = "not_paired"
        private const val BAD_REQUEST = "bad_request"
        private const val EXPIRED = "expired"
        private const val SHORT_PASSWORD = "short_password"
        private const val BACKUP_FAILED = "backup_failed"
        private const val UPLOAD_FAILED = "upload_failed"
        private const val NOT_BACKUP = "not_backup"
        private const val NEWER_VERSION = "newer_version"
        private const val NEEDS_PASSWORD = "needs_password"
        private const val WRONG_PASSWORD = "wrong_password"
        private const val NOT_INSPECTED = "not_inspected"
        private const val RESTORE_FAILED = "restore_failed"
    }
}
