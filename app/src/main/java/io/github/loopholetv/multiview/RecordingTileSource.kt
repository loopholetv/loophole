package io.github.loopholetv.multiview

import io.github.loopholetv.data.db.RecordDao
import io.github.loopholetv.data.db.RecordingEntity
import io.github.loopholetv.data.db.RecordingState
import io.github.loopholetv.record.RecordingsRoute
import io.github.loopholetv.record.playable
import java.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/** What a recording picture needs to know about its recording. [toString] shows no title and no address. */
data class RecordingInfo(
    val title: String,
    /** The loopback address of the file; null while this TV cannot serve it. */
    val url: String?,
    /** Where the recording was last left. */
    val positionMs: Long,
    /** The length of a finished recording; null while it is being written, and when unknown. */
    val finishedLengthMs: Long?,
    /** Still being written. */
    val inProgress: Boolean,
    /** The channel the recording was made from, for the lock check. */
    val lock: RecordingLock,
) {
    override fun toString(): String = "RecordingInfo(inProgress=$inProgress)"
}

/** This TV's recordings as the grid reads them. */
interface RecordingTileSource {
    /** The recording's state now and whenever it changes; null once it is gone or can no longer be played. */
    fun observe(id: Long): Flow<RecordingInfo?>

    /** Remembers [positionMs] as where the recording was last left. */
    suspend fun savePosition(id: Long, positionMs: Long)

    companion object {
        /** No recordings: every one is gone. */
        val NONE: RecordingTileSource = object : RecordingTileSource {
            override fun observe(id: Long): Flow<RecordingInfo?> = flowOf(null)
            override suspend fun savePosition(id: Long, positionMs: Long) = Unit
        }
    }
}

/** [RecordingTileSource] over this TV's recordings table and the loopback route that serves their files. */
class RoomRecordingTileSource(
    private val dao: RecordDao,
    private val route: RecordingsRoute,
) : RecordingTileSource {

    override fun observe(id: Long): Flow<RecordingInfo?> =
        dao.observeRecording(id).map { row -> row?.takeIf(::playable)?.let(::info) }.distinctUntilChanged()

    override suspend fun savePosition(id: Long, positionMs: Long) {
        dao.setPosition(id, positionMs)
    }

    private fun info(row: RecordingEntity): RecordingInfo {
        val inProgress = row.state == RecordingState.RECORDING
        return RecordingInfo(
            title = row.title,
            url = route.localFileUrl(row.id),
            positionMs = row.positionMs,
            finishedLengthMs = if (inProgress) null else lengthMs(row.startedAt, row.endedAt),
            inProgress = inProgress,
            lock = RecordingLock(row.playlistId, row.channelKey, row.channelName),
        )
    }

    private fun lengthMs(startedAt: Instant?, endedAt: Instant?): Long? {
        if (startedAt == null || endedAt == null) return null
        return (endedAt.toEpochMilli() - startedAt.toEpochMilli()).coerceAtLeast(0L)
    }
}
