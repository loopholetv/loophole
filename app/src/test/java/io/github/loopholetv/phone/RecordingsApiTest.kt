package io.github.loopholetv.phone

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.loopholetv.cast.net.HttpRequest
import io.github.loopholetv.cast.net.HttpResponse
import io.github.loopholetv.cast.net.LocalHttpServer
import io.github.loopholetv.data.db.AppDatabase
import io.github.loopholetv.data.db.ChannelEntity
import io.github.loopholetv.data.db.ChannelPrefsEntity
import io.github.loopholetv.data.db.GroupPrefsEntity
import io.github.loopholetv.data.db.PlaylistEntity
import io.github.loopholetv.data.db.PlaylistType
import io.github.loopholetv.data.db.RecordingEntity
import io.github.loopholetv.data.db.RecordingReason
import io.github.loopholetv.data.db.RecordingState
import io.github.loopholetv.data.db.ReminderEntity
import io.github.loopholetv.data.db.SeriesKind
import io.github.loopholetv.data.db.SeriesRuleEntity
import io.github.loopholetv.data.settings.AppSettings
import io.github.loopholetv.data.settings.ParentalSettings
import io.github.loopholetv.record.ScheduleRepository
import io.github.loopholetv.record.storage.StorageKind
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RecordingsApiTest {
    private val loopback = InetAddress.getByName("127.0.0.1") as Inet4Address
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val store = InMemoryPairingStore()
    private val pairing = PhonePairing(store, System::currentTimeMillis)
    private val http = LocalHttpServer(scope, maxPerRemote = 4)
    private val client = OkHttpClient.Builder()
        .cookieJar(MemoryCookieJar())
        .readTimeout(10, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()
    private val now = Instant.parse("2026-11-22T20:00:00Z")

    @Volatile private var parental = ParentalSettings()
    private val phone = PhoneServer(
        scope = scope,
        server = http,
        pairing = pairing,
        store = store,
        lanAddress = { loopback },
        watchNetwork = { AutoCloseable { } },
        asset = { null },
        tvName = { "Living room" },
        parental = PhoneParental(ready = { }, settings = { parental }, matches = { it == PIN }),
    )

    private lateinit var db: AppDatabase
    private var p = 0L
    private var port = 0
    private val stopped = mutableListOf<Long>()
    private val events = mutableListOf<String>()
    private var deleteResult: suspend (Long) -> Boolean = { id ->
        events += "file"
        db.recordDao().deleteRecording(id)
        events += "row"
        true
    }
    private var space = RecordingSpace(StorageKind.INTERNAL, 5_000L)

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        p = runBlocking {
            val id = db.playlistDao().insert(
                PlaylistEntity(
                    name = "P", type = PlaylistType.M3U, url = null, xtreamServer = null, xtreamUser = null, xtreamPass = null,
                    epgUrlsFromSource = "", manualEpgUrl = null, lastRefreshedAt = null, lastError = null,
                ),
            )
            db.channelDao().insertAll(listOf(ch(id, "open", "News"), ch(id, "own", "News"), ch(id, "grouped", "Adult")))
            db.channelPrefsDao().upsert(ChannelPrefsEntity(id, "own", locked = true))
            db.groupPrefsDao().upsert(GroupPrefsEntity(id, "Adult", locked = true))
            id
        }
        val schedule = ScheduleRepository(db, settings = { AppSettings() }, clock = { now })
        RecordingsApi(
            db, schedule,
            stop = { stopped += it },
            deleteWithFile = { deleteResult(it) },
            space = { space },
            clock = { now },
            zone = java.time.ZoneOffset.UTC,
        ).register(phone)
        phone.onForeground(true)
        port = runBlocking { withTimeout(5_000) { phone.address.first { it != null }!!.port } }
        pairing.open()
        post("/api/pair", """{"code":"${pairing.code.value}"}""").use { assertEquals(200, it.code) }
    }

    @After fun tearDown() {
        phone.onForeground(false)
        http.stop()
        scope.cancel()
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
        db.close()
    }

    private fun ch(playlist: Long, key: String, group: String) = ChannelEntity(
        playlistId = playlist, key = key, number = 1, name = "Name $key", streamUrl = "http://s.example.test/$key",
        logo = null, groupTitle = group, groupOrder = 0, sortOrder = 1, tvgId = null, tvgName = null,
        userAgent = null, referrer = null, catchupType = null, catchupDays = null, catchupSource = null,
        epgChannelId = null,
    )

    private fun min(n: Long) = now.plusSeconds(n * 60)

    private fun rec(
        title: String,
        channel: String = "open",
        state: RecordingState = RecordingState.SCHEDULED,
        startMin: Long = 60,
        seriesId: Long? = null,
        file: String? = null,
    ): Long = runBlocking {
        db.recordDao().insertRecording(
            RecordingEntity(
                playlistId = p, channelKey = channel, channelName = "Channel $channel", epgChannelId = null, title = title,
                subTitle = null, episodeKey = null, description = null, start = min(startMin), stop = min(startMin + 30),
                padBeforeMin = 0, padAfterMin = 0, seriesId = seriesId, state = state, reason = RecordingReason.NONE,
                fileName = file, storageId = file?.let { "smb://nas.example.test/share" }, createdAt = now,
            ),
        )
    }

    private fun rule(title: String, kind: SeriesKind = SeriesKind.RECORD, channel: String = "open"): Long = runBlocking {
        db.recordDao().upsertSeries(
            SeriesRuleEntity(
                kind = kind, playlistId = p, channelKey = channel, channelName = "Channel $channel", epgChannelId = null,
                title = title, padBeforeMin = 0, padAfterMin = 0, createdAt = now,
            ),
        )
    }

    private fun remind(title: String, channel: String = "open", startMin: Long = 60, seriesId: Long? = null): Long = runBlocking {
        db.recordDao().upsertReminder(
            ReminderEntity(
                playlistId = p, channelKey = channel, channelName = "Channel $channel", epgChannelId = null, title = title,
                subTitle = null, episodeKey = null, start = min(startMin), stop = min(startMin + 30), seriesId = seriesId,
            ),
        )
    }

    private fun url(path: String) = "http://127.0.0.1:$port$path"

    private fun get(path: String): Pair<Int, String> =
        client.newCall(Request.Builder().url(url(path)).build()).execute().use { it.code to it.body.string() }

    private fun post(path: String, body: String = "{}") = client.newCall(
        Request.Builder().url(url(path)).post(body.toRequestBody("application/json".toMediaType()))
            .header("X-Loophole", "1").build(),
    ).execute()

    private fun postFor(path: String, body: String = "{}"): Pair<Int, String> = post(path, body).use { it.code to it.body.string() }

    private fun listing(): JSONObject = JSONObject(get("/api/recordings").second)

    private fun ids(section: String, json: JSONObject = listing()) =
        json.getJSONArray(section).let { a -> (0 until a.length()).map { a.getJSONObject(it).getLong("id") } }

    private fun titles(section: String, json: JSONObject = listing()) =
        json.getJSONArray(section).let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("title") } }

    /** The titles of the rows that carry one (a locked row has none). */
    private fun shownTitles(section: String, json: JSONObject) =
        json.getJSONArray(section).let { a -> (0 until a.length()).map { a.getJSONObject(it) }.filter { it.has("title") }.map { it.getString("title") } }

    private fun setPin() {
        parental = ParentalSettings("hash", "salt", 15)
    }

    private fun enterPin() = postFor("/api/pin", """{"pin":"$PIN"}""")

    private fun gone(id: Long) = runBlocking { db.recordDao().recording(id) } == null

    @Test fun listsInTheScreensOrder() {
        val late = rec("Late", startMin = 300)
        val soon = rec("Soon", startMin = 30)
        val running = rec("Running", state = RecordingState.RECORDING, startMin = -10)
        val olderDone = rec("Older", state = RecordingState.DONE, startMin = -600, file = "a.ts")
        val newerDone = rec("Newer", state = RecordingState.DONE, startMin = -300, file = "b.ts")
        val failed = rec("Failed", state = RecordingState.FAILED, startMin = -100)
        val stoppedRow = rec("Stopped", state = RecordingState.STOPPED, startMin = -200)
        val json = listing()
        assertEquals(listOf(running), ids("now", json))
        assertEquals(listOf(soon, late), ids("scheduled", json))
        assertEquals(listOf(newerDone, olderDone), ids("done", json))
        assertEquals(listOf(failed, stoppedRow), ids("notDone", json))
        val first = json.getJSONArray("scheduled").getJSONObject(0)
        assertEquals("Soon", first.getString("title"))
        assertEquals("Channel open", first.getString("channel"))
        assertEquals(min(30).toEpochMilli(), first.getLong("start"))
        assertEquals(min(60).toEpochMilli(), first.getLong("stop"))
        assertEquals("scheduled", first.getString("state"))
        assertTrue(first.isNull("series"))
        assertTrue(first.isNull("next"))
        assertFalse(first.getBoolean("locked"))
        assertEquals("recording", json.getJSONArray("now").getJSONObject(0).getString("state"))
    }

    @Test fun seriesShownOnceWithNextShowing() {
        val series = rule("Serial")
        rec("Serial", startMin = 120, seriesId = series)
        val next = rec("Serial", startMin = 30, seriesId = series)
        rec("Serial", startMin = 240, seriesId = series)
        val other = rec("Other", startMin = 60)
        val json = listing()
        assertEquals(listOf(next, other), ids("scheduled", json))
        val row = json.getJSONArray("scheduled").getJSONObject(0)
        assertEquals(series, row.getLong("series"))
        assertEquals(min(30).toEpochMilli(), row.getLong("next"))
    }

    @Test fun stopKeepsWhatIsRecorded() {
        val running = rec("Running", state = RecordingState.RECORDING, startMin = -10, file = "r.ts")
        val booked = rec("Booked")
        assertEquals(200 to "{}", postFor("/api/recordings/$running/stop"))
        assertEquals(listOf(running), stopped)
        // Only a running recording is stopped; nothing is deleted either way.
        assertEquals(200 to "{}", postFor("/api/recordings/$booked/stop"))
        assertEquals(listOf(running), stopped)
        assertFalse(gone(running))
        assertTrue(events.isEmpty())
    }

    @Test fun cancelBooking() {
        val single = rec("Single")
        val series = rule("Serial")
        val episode = rec("Serial", startMin = 90, seriesId = series)
        assertEquals(200 to "{}", postFor("/api/recordings/$single/cancel"))
        assertTrue(gone(single))
        // A series' showing is skipped, so the next re-match does not book it again.
        assertEquals(200 to "{}", postFor("/api/recordings/$episode/cancel"))
        assertEquals(RecordingState.SKIPPED, runBlocking { db.recordDao().recording(episode)!!.state })
    }

    @Test fun cancelSeriesKeepsExistingRecordings() {
        val series = rule("Serial")
        val kept = rec("Serial", state = RecordingState.DONE, startMin = -300, seriesId = series, file = "k.ts")
        val future = rec("Serial", startMin = 90, seriesId = series)
        assertEquals(200 to "{}", postFor("/api/recordings/series/$series/cancel"))
        assertTrue(gone(future))
        assertFalse(gone(kept))
        assertNull(runBlocking { db.recordDao().series(series) })
        // A reminder series is not a recording series.
        val reminders = rule("Remind", SeriesKind.REMIND)
        assertEquals(404, postFor("/api/recordings/series/$reminders/cancel").first)
        assertNotNull(runBlocking { db.recordDao().series(reminders) })
    }

    @Test fun deleteRemovesFileThenRow() {
        val done = rec("Done", state = RecordingState.DONE, startMin = -300, file = "d.ts")
        assertEquals(200 to "{}", postFor("/api/recordings/$done/delete"))
        assertEquals(listOf("file", "row"), events)
        assertTrue(gone(done))
        // A booking is cancelled, never deleted.
        val booked = rec("Booked")
        assertEquals(409, postFor("/api/recordings/$booked/delete").first)
        assertFalse(gone(booked))
    }

    @Test fun deleteFailureAsksThenForceRemovesTheRow() {
        val done = rec("Done", state = RecordingState.DONE, startMin = -300, file = "d.ts")
        var calls = 0
        deleteResult = { calls++; false }
        val (code, body) = postFor("/api/recordings/$done/delete")
        assertEquals(409, code)
        assertEquals("""{"error":"file_not_deleted"}""", body)
        assertFalse(gone(done))
        // A storage that can't be reached raises: the same answer.
        deleteResult = { calls++; throw java.io.IOException("gone") }
        assertEquals(409, postFor("/api/recordings/$done/delete").first)
        assertFalse(gone(done))
        // The page asked, and was told yes: the file is tried again, and only the row goes when it still can't.
        assertEquals(200 to "{}", postFor("/api/recordings/$done/delete?force=1"))
        assertTrue(gone(done))
        assertEquals(3, calls)
    }

    @Test fun forceStillRemovesTheFileWhenItCan() {
        val done = rec("Done", state = RecordingState.DONE, startMin = -300, file = "d.ts")
        assertEquals(200 to "{}", postFor("/api/recordings/$done/delete?force=1"))
        assertEquals(listOf("file", "row"), events)
        assertTrue(gone(done))
    }

    @Test fun aFailingListingIsACleanFailure() {
        db.close()
        for (path in listOf("/api/recordings", "/api/reminders")) {
            val (code, body) = get(path)
            assertEquals(500, code)
            assertEquals("""{"error":"failed"}""", body)
        }
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
    }

    @Test fun aLockLookupThatFailsCountsAsLocked() {
        setPin()
        val open = rec("Secret open title")
        val reminder = remind("Secret reminder title")
        db.openHelper.writableDatabase.execSQL("DROP TABLE channel_prefs")
        val body = get("/api/recordings").second
        assertTrue(body.contains("""{"id":$open,"locked":true}"""))
        assertFalse(body.contains("Secret"))
        assertTrue(get("/api/reminders").second.contains("""{"id":$reminder,"locked":true}"""))
        assertFalse(get("/api/reminders").second.contains("Secret"))
        assertEquals(401, postFor("/api/recordings/$open/cancel").first)
        assertFalse(gone(open))
    }

    @Test fun reminderCancelAndSeriesCancel() {
        val single = remind("Single")
        val rule = rule("Remind", SeriesKind.REMIND)
        val inSeries = remind("Remind", startMin = 120, seriesId = rule)
        val upcoming = { JSONObject(get("/api/reminders").second).getJSONArray("upcoming") }
        assertEquals(2, upcoming().length())
        assertEquals(200 to "{}", postFor("/api/reminders/$single/cancel"))
        assertNull(runBlocking { db.recordDao().reminder(single) })
        // A series' own reminder is only dismissed.
        assertEquals(200 to "{}", postFor("/api/reminders/$inSeries/cancel"))
        assertEquals(0, upcoming().length())
        assertNotNull(runBlocking { db.recordDao().reminder(inSeries) })
        val again = remind("Remind", startMin = 180, seriesId = rule)
        assertEquals(200 to "{}", postFor("/api/reminders/series/$rule/cancel"))
        assertNull(runBlocking { db.recordDao().series(rule) })
        assertNull(runBlocking { db.recordDao().reminder(again) })
        // A recording series is not a reminder series.
        val recording = rule("Serial")
        assertEquals(404, postFor("/api/reminders/series/$recording/cancel").first)
    }

    @Test fun listsReminderFieldsAndSeries() {
        val rule = rule("Remind", SeriesKind.REMIND)
        val id = remind("Remind", startMin = 45, seriesId = rule)
        val row = JSONObject(get("/api/reminders").second).getJSONArray("upcoming").getJSONObject(0)
        assertEquals(id, row.getLong("id"))
        assertEquals("Remind", row.getString("title"))
        assertEquals("Channel open", row.getString("channel"))
        assertEquals(min(45).toEpochMilli(), row.getLong("start"))
        assertEquals(rule, row.getLong("series"))
        assertFalse(row.getBoolean("locked"))
    }

    @Test fun lockedRowHasNoTitleTimeOrChannel() {
        setPin()
        val own = rec("Secret own", channel = "own", startMin = 71, file = "own-secret.ts")
        val grouped = rec("Secret grouped", channel = "grouped", state = RecordingState.DONE, startMin = -73, file = "grouped-secret.ts")
        val series = rule("Secret series", channel = "own")
        val episode = rec("Secret series", channel = "own", startMin = 77, seriesId = series)
        val open = rec("Open show", state = RecordingState.DONE, startMin = -50, file = "open-secret.ts")
        val reminder = remind("Secret reminder", channel = "grouped", startMin = 79)
        val body = get("/api/recordings").second
        val json = JSONObject(body)
        for (id in listOf(own, grouped, episode)) {
            assertTrue(body.contains("""{"id":$id,"locked":true}"""))
        }
        for (leak in listOf(
            "Secret", "Channel own", "Channel grouped", "own-secret", "grouped-secret", "smb://", "nas.example",
            min(71).toEpochMilli().toString(), min(-73).toEpochMilli().toString(), min(101).toEpochMilli().toString(),
            min(77).toEpochMilli().toString(), "\"series\":$series",
        )) {
            assertFalse("leaked $leak", body.contains(leak))
        }
        // The row that is not locked is shown, without its file.
        assertEquals(listOf("Open show"), shownTitles("done", json))
        assertFalse(body.contains("open-secret"))
        assertEquals(listOf(own, episode).sorted(), (ids("scheduled", json)).sorted())
        val reminders = get("/api/reminders").second
        assertTrue(reminders.contains("""{"id":$reminder,"locked":true}"""))
        assertFalse(reminders.contains("Secret"))
        assertFalse(reminders.contains("Channel grouped"))
        assertFalse(reminders.contains(min(79).toEpochMilli().toString()))
        assertTrue(open in ids("done", json) && grouped in ids("done", json))
        // With the PIN the rows come back.
        assertEquals(200, enterPin().first)
        assertTrue(get("/api/recordings").second.contains("Secret own"))
        assertTrue(get("/api/reminders").second.contains("Secret reminder"))
        // And no answer ever carries a file, a storage or a share.
        for (text in listOf(get("/api/recordings").second, get("/api/reminders").second)) {
            assertFalse(text.contains("smb://"))
            assertFalse(text.contains(".ts"))
            assertFalse(text.contains("fileName"))
        }
    }

    @Test fun lockedRowActionNeedsPin() {
        setPin()
        val running = rec("Secret run", channel = "own", state = RecordingState.RECORDING, startMin = -5, file = "x.ts")
        val booked = rec("Secret booked", channel = "grouped")
        val done = rec("Secret done", channel = "own", state = RecordingState.DONE, startMin = -90, file = "y.ts")
        val series = rule("Secret series", channel = "own")
        val seriesEpisode = rec("Secret series", channel = "own", startMin = 200, seriesId = series)
        val reminder = remind("Secret reminder", channel = "own")
        val reminderRule = rule("Secret remind", SeriesKind.REMIND, channel = "grouped")
        val actions = listOf(
            "/api/recordings/$running/stop", "/api/recordings/$booked/cancel", "/api/recordings/$done/delete",
            "/api/recordings/$done/delete?force=1", "/api/recordings/series/$series/cancel",
            "/api/reminders/$reminder/cancel", "/api/reminders/series/$reminderRule/cancel",
        )
        for (path in actions) {
            post(path).use {
                assertEquals(path, 401, it.code)
                assertEquals("""{"pin":true}""", it.body.string())
                assertEquals("1", it.header("X-Loophole-Own"))
            }
        }
        assertTrue(stopped.isEmpty())
        assertTrue(events.isEmpty())
        for (id in listOf(running, booked, done, seriesEpisode)) assertFalse(gone(id))
        assertNotNull(runBlocking { db.recordDao().series(series) })
        assertNotNull(runBlocking { db.recordDao().reminder(reminder) })
        // Unlocked, they work.
        assertEquals(200, enterPin().first)
        assertEquals(200, postFor("/api/recordings/$running/stop").first)
        assertEquals(200, postFor("/api/recordings/$booked/cancel").first)
        assertEquals(200, postFor("/api/recordings/$done/delete").first)
        assertEquals(200, postFor("/api/recordings/series/$series/cancel").first)
        assertEquals(200, postFor("/api/reminders/$reminder/cancel").first)
        assertEquals(200, postFor("/api/reminders/series/$reminderRule/cancel").first)
        assertEquals(listOf(running), stopped)
        assertTrue(gone(booked) && gone(done) && gone(seriesEpisode))
    }

    /** A phone paired with another TV, as the target of its forwarded requests. */
    private class Captured : HttpResponse {
        var code = 0
        val out = ByteArrayOutputStream()
        override fun start(code: Int, contentType: String?, length: Long?, headers: Map<String, String>) {
            this.code = code
        }
        override val body: OutputStream get() = out
        fun text() = out.toString("UTF-8")
    }

    private fun forwarded(method: String, path: String, hash: String, body: String = ""): Pair<Int, String> {
        val bytes = body.toByteArray()
        val out = Captured()
        runBlocking {
            phone.serveForwarded(
                HttpRequest(method, path, emptyMap(), mapOf("content-type" to "application/json"), loopback, bytes.inputStream(), bytes.size.toLong()),
                out, hash,
            )
        }
        return out.code to out.text()
    }

    @Test fun pinClearsLockedRowsForThatTvOnly() {
        setPin()
        val locked = rec("Secret", channel = "own")
        val hashA = "aa".repeat(32)
        val hashB = "bb".repeat(32)
        // The phone typed this TV's PIN on this TV: its rows show, a phone coming through another TV's page has not.
        assertEquals(200, enterPin().first)
        assertTrue(get("/api/recordings").second.contains("Secret"))
        assertFalse(forwarded("GET", "/api/recordings", hashA).second.contains("Secret"))
        // The forwarded phone enters the PIN for its own session: only that session opens.
        assertEquals(200, forwarded("POST", "/api/pin", hashA, """{"pin":"$PIN"}""").first)
        assertTrue(forwarded("GET", "/api/recordings", hashA).second.contains("Secret"))
        assertFalse(forwarded("GET", "/api/recordings", hashB).second.contains("Secret"))
        assertEquals(401, forwarded("POST", "/api/recordings/$locked/stop", hashB).first)
        // A phone that never typed it directly stays locked while another direct phone's PIN was entered.
        val stranger = OkHttpClient.Builder().cookieJar(MemoryCookieJar()).retryOnConnectionFailure(false).build()
        pairing.open()
        stranger.newCall(
            Request.Builder().url(url("/api/pair")).header("X-Loophole", "1")
                .post("""{"code":"${pairing.code.value}"}""".toRequestBody("application/json".toMediaType())).build(),
        ).execute().use { assertEquals(200, it.code) }
        stranger.newCall(Request.Builder().url(url("/api/recordings")).build()).execute().use {
            assertFalse(it.body.string().contains("Secret"))
        }
        stranger.dispatcher.executorService.shutdown()
    }

    @Test fun forwardedListingStaysLockedWithoutPin() {
        setPin()
        val own = rec("Secret", channel = "own")
        val open = rec("Open")
        val (code, body) = forwarded("GET", "/api/recordings", "cc".repeat(32))
        assertEquals(200, code)
        assertTrue(body.contains("""{"id":$own,"locked":true}"""))
        assertFalse(body.contains("Secret"))
        assertTrue(body.contains("Open"))
        assertEquals(listOf(open), ids("scheduled", JSONObject(body)).filter { it == open })
        val (reminderCode, reminders) = forwarded("GET", "/api/reminders", "cc".repeat(32))
        assertEquals(200, reminderCode)
        assertEquals(0, JSONObject(reminders).getJSONArray("upcoming").length())
        val action = forwarded("POST", "/api/recordings/$own/cancel", "cc".repeat(32))
        assertEquals(401, action.first)
        assertFalse(gone(own))
        val ownMark = Captured()
        runBlocking {
            phone.serveForwarded(HttpRequest("POST", "/api/recordings/$own/cancel", emptyMap(), emptyMap(), loopback), ownMark, "cc".repeat(32))
        }
        assertEquals(401, ownMark.code)
    }

    @Test fun unknownIdIs404() {
        for (path in listOf(
            "/api/recordings/9999/stop", "/api/recordings/9999/cancel", "/api/recordings/9999/delete",
            "/api/recordings/series/9999/cancel", "/api/reminders/9999/cancel", "/api/reminders/series/9999/cancel",
            "/api/recordings/abc/stop", "/api/recordings/1/explode", "/api/recordings/-1/stop", "/api/recordings/1/stop/extra",
            "/api/recordings", "/api/reminders/series/cancel",
        )) {
            assertEquals(path, 404, postFor(path).first)
        }
        assertEquals(404, get("/api/recordings/1/stop").first)
        assertTrue(stopped.isEmpty())
    }

    @Test fun freeSpaceAndWhereShown() {
        for ((kind, where) in listOf(
            StorageKind.INTERNAL to "tv", StorageKind.USB to "usb", StorageKind.SMB to "network", StorageKind.NFS to "network",
        )) {
            space = RecordingSpace(kind, 123_456L)
            val json = listing()
            assertEquals(where, json.getString("where"))
            assertEquals(123_456L, json.getLong("free"))
        }
        space = RecordingSpace(StorageKind.NONE, null)
        val none = listing()
        assertTrue(none.isNull("where"))
        assertTrue(none.isNull("free"))
        assertEquals(JSONArray().toString(), none.getJSONArray("now").toString())
    }

    @Test fun postsRequireThePageGuard() {
        val booked = rec("Booked")
        client.newCall(Request.Builder().url(url("/api/recordings/$booked/cancel")).post("{}".toRequestBody()).build()).execute()
            .use { assertEquals(403, it.code) }
        assertFalse(gone(booked))
        val stranger = OkHttpClient.Builder().retryOnConnectionFailure(false).build()
        stranger.newCall(Request.Builder().url(url("/api/recordings")).build()).execute().use { assertEquals(401, it.code) }
        stranger.newCall(
            Request.Builder().url(url("/api/recordings/$booked/cancel")).header("X-Loophole", "1").post("{}".toRequestBody()).build(),
        ).execute().use { assertEquals(401, it.code) }
        assertFalse(gone(booked))
        stranger.dispatcher.executorService.shutdown()
    }

    private companion object {
        const val PIN = "1234"
    }
}
