package io.github.loopholetv.multiview

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.loopholetv.data.db.AppDatabase
import io.github.loopholetv.data.db.RecordingEntity
import io.github.loopholetv.data.db.RecordingState
import io.github.loopholetv.record.RecordingsRoute
import java.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@Config(application = Application::class)
@RunWith(RobolectricTestRunner::class)
class RoomRecordingTileSourceTest {
    private lateinit var db: AppDatabase
    private var port: Int? = 4321
    private lateinit var route: RecordingsRoute
    private lateinit var source: RoomRecordingTileSource

    private val base = Instant.parse("2026-12-07T10:00:00Z")

    @Before fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        route = RecordingsRoute({ emptyList() }, { null }, { null }, port = { port }, token = "tok")
        source = RoomRecordingTileSource(db.recordDao(), route)
    }

    @After fun tearDown() {
        db.close()
    }

    private fun row(
        state: RecordingState = RecordingState.DONE,
        file: String? = "r.ts",
        positionMs: Long = 0,
    ) = RecordingEntity(
        playlistId = 1, channelKey = "c1", channelName = "News", epgChannelId = null, title = "Show",
        subTitle = null, episodeKey = null, description = null,
        start = base, stop = base.plusSeconds(3600), padBeforeMin = 1, padAfterMin = 5,
        state = state, fileName = file, storageId = "mem", bytes = 10,
        startedAt = base, endedAt = if (state == RecordingState.RECORDING) null else base.plusSeconds(600),
        positionMs = positionMs, createdAt = base,
    )

    @Test fun aFinishedRecordingHasItsLengthPositionAndLoopbackAddress() = runBlocking {
        val id = db.recordDao().insertRecording(row(positionMs = 42_000))
        val info = source.observe(id).first()!!
        assertEquals("Show", info.title)
        assertEquals("http://127.0.0.1:4321/r/tok/file/$id", info.url)
        assertEquals(42_000L, info.positionMs)
        assertEquals(600_000L, info.finishedLengthMs)
        assertFalse(info.inProgress)
    }

    @Test fun aRecordingBeingWrittenIsInProgressWithNoLength() = runBlocking {
        val id = db.recordDao().insertRecording(row(RecordingState.RECORDING))
        val info = source.observe(id).first()!!
        assertTrue(info.inProgress)
        assertNull(info.finishedLengthMs)
    }

    @Test fun aServerThatIsDownGivesNoAddress() = runBlocking {
        port = null
        val id = db.recordDao().insertRecording(row())
        assertNull(source.observe(id).first()!!.url)
    }

    @Test fun aMissingRowIsGone() = runBlocking {
        assertNull(source.observe(99).first())
    }

    @Test fun aRowWithNoFileOrNothingToPlayIsGone() = runBlocking {
        val noFile = db.recordDao().insertRecording(row(file = null))
        assertNull(source.observe(noFile).first())
        val scheduled = db.recordDao().insertRecording(row(RecordingState.SCHEDULED).copy(start = base.plusSeconds(9)))
        assertNull(source.observe(scheduled).first())
    }

    @Test fun deletingTheRowEndsItWithNull() = runBlocking {
        val id = db.recordDao().insertRecording(row())
        assertTrue(source.observe(id).first() != null)
        db.recordDao().deleteRecording(id)
        assertNull(source.observe(id).first())
    }

    @Test fun savePositionWritesTheRow() = runBlocking {
        val id = db.recordDao().insertRecording(row())
        source.savePosition(id, 77_000)
        assertEquals(77_000L, db.recordDao().recording(id)!!.positionMs)
    }

    @Test fun infoShowsNeitherTitleNorAddress() {
        val shown = recordingInfo().toString()
        assertFalse(shown.contains("127.0.0.1"))
        assertFalse(shown.contains("Programme title"))
    }
}
