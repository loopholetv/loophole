package io.github.loopholetv.phone

import com.squareup.moshi.JsonWriter
import io.github.loopholetv.cast.net.HttpRequest
import io.github.loopholetv.cast.net.HttpResponse
import io.github.loopholetv.data.db.AppDatabase
import io.github.loopholetv.data.db.RecordingEntity
import io.github.loopholetv.data.db.RecordingState
import io.github.loopholetv.data.db.ReminderEntity
import io.github.loopholetv.data.db.SeriesKind
import io.github.loopholetv.data.db.failClosed
import io.github.loopholetv.data.db.isChannelLocked
import io.github.loopholetv.record.ScheduleRepository
import io.github.loopholetv.record.notificationLocked
import io.github.loopholetv.record.storage.StorageKind
import io.github.loopholetv.ui.recordings.RecordingRow
import io.github.loopholetv.ui.recordings.SectionKind
import io.github.loopholetv.ui.recordings.clashOf
import io.github.loopholetv.ui.recordings.recordingsSections
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

/** The chosen recording storage and what it has free, as the phone page shows it. */
data class RecordingSpace(val kind: StorageKind, val freeBytes: Long?)

/**
 * The phone page's recordings and reminders routes: the same sections in the same order as the TV's
 * Recordings screen, and the same stop, cancel and delete the screen runs. A row on a locked channel
 * (its own lock or its group's) is only `{"id","locked":true}` until the phone has entered this TV's PIN,
 * and every action on such a row asks for the PIN first. Nothing here names a file, a storage address or
 * a share, and nothing is logged.
 */
class RecordingsApi(
    private val db: AppDatabase,
    private val schedule: ScheduleRepository,
    /** Ends a running recording, keeping what it recorded. */
    private val stop: suspend (id: Long) -> Unit,
    /** Deletes the file, then the row; false (row kept) when the file can't be reached. May throw for the same reason. */
    private val deleteWithFile: suspend (id: Long) -> Boolean,
    private val space: suspend () -> RecordingSpace,
    private val clock: () -> Instant = Instant::now,
    private val zone: ZoneId = ZoneId.systemDefault(),
) {
    private val dao = db.recordDao()
    private val locks = db.lockDao()
    private lateinit var server: PhoneServer

    fun register(server: PhoneServer) {
        this.server = server
        server.api("GET", RECORDINGS, handler = ::get)
        server.api("POST", RECORDINGS, handler = ::post)
        server.api("GET", REMINDERS, handler = ::get)
        server.api("POST", REMINDERS, handler = ::post)
    }

    private suspend fun get(req: HttpRequest, res: HttpResponse) {
        try {
            when (req.path) {
                RECORDINGS -> listRecordings(req, res)
                REMINDERS -> listReminders(req, res)
                else -> res.sendError(404, NOT_FOUND)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            res.sendError(500, "failed")
        }
    }

    // --- listings ---

    private suspend fun listRecordings(req: HttpRequest, res: HttpResponse) {
        val now = clock()
        val rows = dao.observeRecordings().first()
        val series = dao.allSeries()
        val playlists = db.playlistDao().all().first()
        val sections = recordingsSections(
            rows, emptyList(), series, inGuide = { true }, now = now, zone = zone,
            clashWith = { r -> if (r.state == RecordingState.SCHEDULED) clashOf(r, rows, playlists) else null },
        ).associate { it.kind to it.rows }
        val cleared = server.pinCleared(req) != null
        val lockCache = HashMap<Pair<Long, String>, Boolean>()
        // Worked out before writing: what a locked row may show is decided here, once per channel.
        suspend fun shown(list: List<RecordingRow>): List<Shown> = list.mapNotNull { row ->
            val r = row.recording ?: return@mapNotNull null
            val hidden = !cleared && lockCache.getOrPut(r.playlistId to r.channelKey) { locks.notificationLocked(r) }
            Shown(row, r, hidden)
        }
        // The TV puts clashing bookings before the other scheduled ones.
        val running = shown(sections[SectionKind.RECORDING_NOW].orEmpty())
        val scheduled = shown(sections[SectionKind.CLASHES].orEmpty() + sections[SectionKind.SCHEDULED].orEmpty())
        val done = shown(sections[SectionKind.DONE].orEmpty())
        val notDone = shown(sections[SectionKind.NOT_COMPLETED].orEmpty())
        val space = space()
        val where = whereOf(space.kind)
        res.sendJson(200) {
            serializeNulls = true
            beginObject()
            name("free").value(space.freeBytes)
            name("where").value(where)
            section("now", running)
            section("scheduled", scheduled)
            section("done", done)
            section("notDone", notDone)
            endObject()
        }
    }

    private class Shown(val row: RecordingRow, val rec: RecordingEntity, val hidden: Boolean)

    private fun JsonWriter.section(name: String, rows: List<Shown>) {
        name(name).beginArray()
        for (item in rows) {
            val row = item.row
            val r = item.rec
            beginObject()
            name("id").value(r.id)
            if (item.hidden) {
                name("locked").value(true)
            } else {
                name("title").value(r.title)
                name("channel").value(r.channelName)
                name("start").value(r.start.toEpochMilli())
                name("stop").value(r.stop.toEpochMilli())
                name("state").value(r.state.name.lowercase())
                name("series").value(row.series?.id)
                name("next").value(if (r.state == RecordingState.SCHEDULED && row.series != null) r.start.toEpochMilli() else null)
                name("locked").value(false)
            }
            endObject()
        }
        endArray()
    }

    private suspend fun listReminders(req: HttpRequest, res: HttpResponse) {
        val now = clock()
        val reminders = schedule.upcomingReminders().first().filter { it.stop > now }.sortedBy { it.start }
        val rules = dao.allSeries().mapTo(HashSet()) { it.id }
        val cleared = server.pinCleared(req) != null
        val lockCache = HashMap<Pair<Long, String>, Boolean>()
        val hidden = reminders.map { r ->
            !cleared && lockCache.getOrPut(r.playlistId to r.channelKey) { channelLocked(r.playlistId, r.channelKey) }
        }
        res.sendJson(200) {
            serializeNulls = true
            beginObject()
            name("upcoming").beginArray()
            reminders.forEachIndexed { i, r ->
                beginObject()
                name("id").value(r.id)
                if (hidden[i]) {
                    name("locked").value(true)
                } else {
                    name("title").value(r.title)
                    name("channel").value(r.channelName)
                    name("start").value(r.start.toEpochMilli())
                    name("series").value(r.seriesId?.takeIf { it in rules })
                    name("locked").value(false)
                }
                endObject()
            }
            endArray()
            endObject()
        }
    }

    // --- actions ---

    private suspend fun post(req: HttpRequest, res: HttpResponse) {
        req.discardBody()
        val action = parse(req.path) ?: return res.sendError(404, NOT_FOUND)
        try {
            when (action) {
                is Action.OnRecording -> onRecording(action, req, res)
                is Action.OnSeries -> onSeries(action, req, res)
                is Action.OnReminder -> onReminder(action, req, res)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            res.sendError(500, "failed")
        }
    }

    private suspend fun onRecording(a: Action.OnRecording, req: HttpRequest, res: HttpResponse) {
        val r = dao.recording(a.id) ?: return res.sendError(404, NOT_FOUND)
        if (needsPin(req, r.playlistId, r.channelKey)) return res.sendPinRequired()
        when (a.verb) {
            "stop" -> {
                if (r.state == RecordingState.RECORDING) stop(r.id)
                done(res)
            }
            "cancel" -> {
                schedule.cancelRecording(r.id)
                done(res)
            }
            "delete" -> delete(r, req.query["force"] == "1", res)
            else -> res.sendError(404, NOT_FOUND)
        }
    }

    /** Deletes the file, then the row, as the TV does; when the file can't be removed, only `force` drops just the row (after trying the file again). */
    private suspend fun delete(r: RecordingEntity, force: Boolean, res: HttpResponse) {
        // A booking that has not started is cancelled, not deleted, as on the TV.
        if (r.state == RecordingState.SCHEDULED) return res.sendError(409, "wrong_state")
        val removed = try {
            deleteWithFile(r.id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        if (removed) return done(res)
        // The file is always tried first; only when it can't go does force drop just the row.
        if (!force) return res.sendError(409, "file_not_deleted")
        dao.deleteRecording(r.id)
        done(res)
    }

    private suspend fun onSeries(a: Action.OnSeries, req: HttpRequest, res: HttpResponse) {
        val rule = dao.series(a.id)?.takeIf { it.kind == if (a.reminder) SeriesKind.REMIND else SeriesKind.RECORD }
            ?: return res.sendError(404, NOT_FOUND)
        if (needsPin(req, rule.playlistId, rule.channelKey)) return res.sendPinRequired()
        schedule.cancelSeries(rule.id)
        done(res)
    }

    private suspend fun onReminder(a: Action.OnReminder, req: HttpRequest, res: HttpResponse) {
        val r: ReminderEntity = dao.reminder(a.id) ?: return res.sendError(404, NOT_FOUND)
        if (needsPin(req, r.playlistId, r.channelKey)) return res.sendPinRequired()
        schedule.cancelReminder(r.id)
        done(res)
    }

    private fun done(res: HttpResponse) = res.sendJson(200) {
        beginObject()
        endObject()
    }

    // --- locks ---

    /** The channel has a lock and this phone hasn't entered the PIN of this TV. */
    private suspend fun needsPin(req: HttpRequest, playlistId: Long, channelKey: String): Boolean =
        server.pinCleared(req) == null && channelLocked(playlistId, channelKey)

    /** Whether the channel has a lock of its own or through its group; a failed lookup counts as locked. */
    private suspend fun channelLocked(playlistId: Long, channelKey: String): Boolean =
        failClosed { locks.isChannelLocked(playlistId, channelKey) }

    // --- paths ---

    private sealed interface Action {
        data class OnRecording(val id: Long, val verb: String) : Action
        data class OnSeries(val id: Long, val reminder: Boolean) : Action
        data class OnReminder(val id: Long) : Action
    }

    /** `/api/recordings/<id>/<verb>`, `/api/recordings/series/<id>/cancel`, `/api/reminders/<id>/cancel`, `/api/reminders/series/<id>/cancel`. */
    private fun parse(path: String): Action? {
        val reminder = path.startsWith("$REMINDERS/")
        val parts = path.removePrefix(if (reminder) REMINDERS else RECORDINGS).split('/').drop(1)
        if (!reminder && !path.startsWith("$RECORDINGS/")) return null
        return when {
            parts.size == 3 && parts[0] == "series" && parts[2] == "cancel" -> number(parts[1])?.let { Action.OnSeries(it, reminder) }
            parts.size == 2 && reminder && parts[1] == "cancel" -> number(parts[0])?.let { Action.OnReminder(it) }
            parts.size == 2 && !reminder && parts[1] in VERBS -> number(parts[0])?.let { Action.OnRecording(it, parts[1]) }
            else -> null
        }
    }

    private fun number(text: String): Long? = text.takeIf { it.isNotEmpty() && it.length <= MAX_DIGITS && it.all { c -> c in '0'..'9' } }?.toLongOrNull()

    private fun whereOf(kind: StorageKind): String? = when (kind) {
        StorageKind.NONE -> null
        StorageKind.INTERNAL -> "tv"
        StorageKind.USB -> "usb"
        StorageKind.SMB, StorageKind.NFS -> "network"
    }

    private companion object {
        const val RECORDINGS = "/api/recordings"
        const val REMINDERS = "/api/reminders"
        const val NOT_FOUND = "not_found"
        const val MAX_DIGITS = 18
        val VERBS = setOf("stop", "cancel", "delete")
    }
}
