package io.github.loopholetv.phone

import io.github.loopholetv.cast.net.HttpRequest
import io.github.loopholetv.cast.net.HttpResponse
import io.github.loopholetv.data.db.PlaylistEntity
import io.github.loopholetv.data.repo.ImportError
import io.github.loopholetv.data.repo.ImportFailure
import io.github.loopholetv.data.repo.ImportResult
import io.github.loopholetv.data.repo.LocalM3uOpener
import io.github.loopholetv.data.repo.PlaylistUploads
import io.github.loopholetv.data.repo.errorCopy
import io.github.loopholetv.setup.MAX_SETUP_FILE_BYTES
import io.github.loopholetv.setup.MAX_SETUP_TOTAL_FILE_BYTES
import io.github.loopholetv.ui.onboarding.FILE_UNREADABLE
import io.github.loopholetv.ui.onboarding.Mode
import io.github.loopholetv.ui.onboarding.failureCopy
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** What the TV's playlist loader makes of a staged file. */
enum class UploadCheck { OK, WEB_PAGE, UNREADABLE }

/** Opens [file] as the TV form's loader does a local file and drops it again: the first look that turns a web page or an unreadable file away. */
internal suspend fun LocalM3uOpener.checkStaged(file: File): UploadCheck = try {
    open(file.absolutePath, null).use { }
    UploadCheck.OK
} catch (e: ImportFailure) {
    if (e.error == ImportError.NotAPlaylist) UploadCheck.WEB_PAGE else UploadCheck.UNREADABLE
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    UploadCheck.UNREADABLE
}

/**
 * Playlist files sent from the phone: `POST /api/playlists/upload?name=<text>` adds one and
 * `POST /api/playlists/<id>/file` (routed here by [PlaylistApi]) replaces the file of a playlist
 * that was added this way. The body is the raw file.
 *
 * The body is copied in 64 KiB pieces into a private temp of [uploads], never held whole and never
 * read as text. One file is received at a time; the declared length is needed, at most
 * [MAX_UPLOAD_BYTES], and the files kept for playlists may not pass [MAX_TOTAL_BYTES]. A staged file
 * is looked at like the TV form looks at a local file; the load itself then runs as a phone job. The
 * file is stored under its playlist's id, whatever the `name` says, and a temp is removed on every
 * way out. No path or file name is answered or logged.
 */
class UploadApi(
    private val uploads: PlaylistUploads,
    private val jobs: PhoneJobs,
    private val check: suspend (File) -> UploadCheck,
    private val addFile: suspend (name: String, location: String, progress: (Int) -> Unit) -> ImportResult,
    /** Points the playlist at its stored file. */
    private val setLocation: suspend (playlistId: Long, location: String) -> Unit,
    private val refreshPlaylist: suspend (playlistId: Long, progress: (Int) -> Unit) -> ImportResult,
    private val refreshGuide: suspend (playlistId: Long, progress: (Int) -> Unit) -> Unit,
    private val guideAfterRefresh: suspend (playlistId: Long) -> Boolean,
    private val delete: suspend (playlistId: Long) -> Unit,
    /** The deadline for the whole body, from the end of the request head. */
    val bodyTimeoutMs: Long = UPLOAD_TIMEOUT_MS,
) {
    private val receiving = AtomicBoolean(false)

    /** Bytes of received files still waiting for their load to finish. */
    private val pending = AtomicLong(0)

    fun register(server: PhoneServer) {
        server.api("POST", UPLOAD, MAX_UPLOAD_BYTES, ::upload, bodyTimeoutMs)
    }

    internal suspend fun upload(req: HttpRequest, res: HttpResponse) {
        if (req.path != UPLOAD) {
            req.discardBody()
            return res.sendError(404, "not_found")
        }
        receive(req, res, null)
    }

    /** Replaces the file of [playlist]; only a playlist whose file is one of [uploads] may be. */
    internal suspend fun replace(playlist: PlaylistEntity, req: HttpRequest, res: HttpResponse) {
        if (!uploads.isUploaded(playlist.url, playlist.id)) {
            req.discardBody()
            return res.sendError(403, "not_uploaded")
        }
        if (jobs.isBusy(playlist.id)) {
            req.discardBody()
            return res.sendProblem(409, "busy", "Busy loading ${playlist.name}")
        }
        receive(req, res, playlist)
    }

    private suspend fun receive(req: HttpRequest, res: HttpResponse, target: PlaylistEntity?) {
        if (!receiving.compareAndSet(false, true)) {
            req.discardBody()
            return res.sendProblem(409, "upload_busy", BUSY)
        }
        try {
            receiveOne(req, res, target)
        } finally {
            receiving.set(false)
        }
    }

    private suspend fun receiveOne(req: HttpRequest, res: HttpResponse, target: PlaylistEntity?) {
        val length = req.bodyLength
        if (length == 0L) return res.sendProblem(400, "empty_file", EMPTY)
        val name = cleanName(req.query["name"])
        val replacing = target?.let { withContext(Dispatchers.IO) { uploads.sizeOf(it.id) } } ?: 0L
        val kept = withContext(Dispatchers.IO) { uploads.usedBytes() } - replacing + pending.get()
        if (kept + length > MAX_TOTAL_BYTES) {
            req.discardBody()
            return res.sendProblem(409, "uploads_full", FULL)
        }
        val temp = try {
            withContext(Dispatchers.IO) { uploads.stage() }
        } catch (_: IOException) {
            req.discardBody()
            return res.sendProblem(500, "upload_failed", FAILED)
        }
        var owned = false
        try {
            try {
                withContext(Dispatchers.IO) { copy(req, temp, length) }
            } catch (_: SocketTimeoutException) {
                return res.sendProblem(408, "timeout", TIMEOUT)
            } catch (_: StoreFailure) {
                return res.sendProblem(500, "upload_failed", FAILED)
            } catch (_: IOException) {
                return res.sendProblem(400, "upload_failed", FAILED)
            }
            when (check(temp)) {
                UploadCheck.OK -> Unit
                UploadCheck.WEB_PAGE -> return res.sendProblem(422, "not_a_playlist", WEB_PAGE)
                UploadCheck.UNREADABLE -> return res.sendProblem(422, "unreadable", FILE_UNREADABLE)
            }
            pending.addAndGet(length)
            val job = try {
                if (target == null) enqueueAdd(name, temp, length) else enqueueReplace(target, temp, length)
            } catch (e: Throwable) {
                pending.addAndGet(-length)
                throw e
            }
            owned = true
            res.sendJson(202) {
                beginObject()
                name("job").value(job)
                endObject()
            }
        } finally {
            if (!owned) temp.delete()
        }
    }

    /** Copies exactly [length] bytes of the body into [temp], whatever else the peer sends. */
    private fun copy(req: HttpRequest, temp: File, length: Long) {
        val buf = ByteArray(COPY_BUFFER)
        var total = 0L
        val out = try {
            FileOutputStream(temp)
        } catch (_: IOException) {
            throw StoreFailure()
        }
        try {
            while (true) {
                val n = req.body.read(buf)
                if (n < 0) break
                total += n
                if (total > MAX_UPLOAD_BYTES || total > length) throw IOException()
                try {
                    out.write(buf, 0, n)
                } catch (_: IOException) {
                    throw StoreFailure()
                }
            }
        } finally {
            try {
                out.close()
            } catch (_: IOException) {
                // A failed close shows as a short or damaged file; the checks that follow catch it.
            }
        }
        // A body that ends early (the peer went away) is the sender's failure, not the TV's.
        if (total != length) throw IOException()
    }

    /** Writing to the TV's own storage failed (a full disk, say), as opposed to receiving. */
    private class StoreFailure : IOException()

    private fun enqueueAdd(name: String, temp: File, length: Long): Long =
        jobs.enqueue(PhoneJobKind.ADD, null, name) { progress ->
            try {
                runAdd(name, temp, progress)
            } finally {
                pending.addAndGet(-length)
                temp.delete()
            }
        }

    private suspend fun runAdd(name: String, temp: File, progress: PhoneJobProgress): PhoneJobPhase {
        val channels = { n: Int -> progress(PhoneJobPhase.LoadingChannels(n)) }
        val result = addFile(name, temp.absolutePath, channels)
        val id = when (result) {
            is ImportResult.Failure -> return PhoneJobPhase.Failed(fileFailureCopy(result))
            // A copied setup replaced the playlists meanwhile: this one was never kept.
            ImportResult.Stopped -> return PhoneJobPhase.Failed(errorCopy(ImportError.Unexpected))
            is ImportResult.Success -> result.playlistId
        }
        progress.claim(id)
        // The playlist was loaded from the temp; from here on it reads its own stored file.
        try {
            val stored = withContext(Dispatchers.IO) { uploads.commit(temp, id) }
            setLocation(id, stored.absolutePath)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            withContext(NonCancellable) {
                runCatching { delete(id) }
                withContext(Dispatchers.IO) { uploads.delete(id) }
            }
            return PhoneJobPhase.Failed(errorCopy(ImportError.Unexpected))
        }
        loadGuide(id, progress)
        return PhoneJobPhase.Done(id)
    }

    private fun enqueueReplace(p: PlaylistEntity, temp: File, length: Long): Long =
        jobs.enqueue(PhoneJobKind.EDIT, p.id, p.name) { progress ->
            try {
                runReplace(p.id, temp, progress)
            } finally {
                pending.addAndGet(-length)
                temp.delete()
            }
        }

    /**
     * Puts [temp] in place of the playlist's file and refreshes: the channels keep their edits as
     * on any refresh. When the load fails the old file comes back.
     */
    private suspend fun runReplace(id: Long, temp: File, progress: PhoneJobProgress): PhoneJobPhase {
        val aside = try {
            withContext(Dispatchers.IO) { uploads.stash(id) }
        } catch (_: IOException) {
            return PhoneJobPhase.Failed(errorCopy(ImportError.Unexpected))
        }
        var done = false
        try {
            try {
                withContext(Dispatchers.IO) { uploads.commit(temp, id) }
            } catch (_: IOException) {
                return PhoneJobPhase.Failed(errorCopy(ImportError.Unexpected))
            }
            val result = refreshPlaylist(id) { n -> progress(PhoneJobPhase.LoadingChannels(n)) }
            if (result is ImportResult.Failure) return PhoneJobPhase.Failed(fileFailureCopy(result))
            done = true
            aside?.delete()
            if (result is ImportResult.Success && guideAfterRefresh(id)) loadGuide(id, progress)
            return PhoneJobPhase.Done(id)
        } finally {
            if (!done) {
                withContext(NonCancellable + Dispatchers.IO) {
                    if (aside != null) runCatching { uploads.restore(aside, id) } else uploads.delete(id)
                }
            }
        }
    }

    /** A guide error doesn't fail the job: the channels are in, and Settings shows the guide's status. */
    private suspend fun loadGuide(id: Long, progress: PhoneJobProgress) {
        progress(PhoneJobPhase.LoadingGuide(0))
        try {
            refreshGuide(id) { n -> progress(PhoneJobPhase.LoadingGuide(n)) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Stored by the guide's repository.
        }
    }

    private fun fileFailureCopy(failure: ImportResult.Failure): String =
        if (failure.error == ImportError.NotAPlaylist) NOT_A_PLAYLIST else failureCopy(Mode.FILE, failure)

    private fun HttpResponse.sendProblem(code: Int, error: String, message: String) = sendJson(code) {
        beginObject()
        name("error").value(error)
        name("message").value(message)
        endObject()
    }

    companion object {
        const val MAX_UPLOAD_BYTES = MAX_SETUP_FILE_BYTES.toLong()
        const val MAX_TOTAL_BYTES = MAX_SETUP_TOTAL_FILE_BYTES.toLong()
        const val UPLOAD_TIMEOUT_MS = 5 * 60_000L
        private const val UPLOAD = "/api/playlists/upload"
        private const val COPY_BUFFER = 64 * 1024
        private const val MAX_NAME_CODE_POINTS = 100
        private const val DEFAULT_NAME = "Playlist"

        private const val EMPTY = "The file is empty."
        private const val WEB_PAGE = "The file is a web page, not an M3U playlist."
        private const val NOT_A_PLAYLIST = "That file isn't an M3U playlist."
        private const val FULL = "This TV already keeps 40 MB of uploaded playlists. Delete one first."
        private const val BUSY = "Another file is being sent to this TV. Wait for it to finish."
        private const val TIMEOUT = "The file took too long to arrive. Try again."
        private const val FAILED = "The file couldn't be received. Try again."

        /** A name as text: no control characters, trimmed, at most 100 characters; empty when nothing is left. */
        internal fun nameText(raw: String?): String {
            val text = raw.orEmpty().filter { !Character.isISOControl(it) && it != '\u2028' && it != '\u2029' }.trim()
            val end = if (text.codePointCount(0, text.length) > MAX_NAME_CODE_POINTS) text.offsetByCodePoints(0, MAX_NAME_CODE_POINTS) else text.length
            return text.substring(0, end).trim()
        }

        /** [nameText], or a default name when it is empty. */
        internal fun cleanName(raw: String?): String = nameText(raw).ifEmpty { DEFAULT_NAME }
    }
}
