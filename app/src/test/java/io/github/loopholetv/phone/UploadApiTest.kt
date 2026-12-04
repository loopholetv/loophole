package io.github.loopholetv.phone

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.squareup.moshi.Moshi
import io.github.loopholetv.cast.CastPeer
import io.github.loopholetv.cast.CastStatus
import io.github.loopholetv.cast.net.HttpRequest
import io.github.loopholetv.cast.net.HttpResponse
import io.github.loopholetv.cast.net.LocalHttpServer
import io.github.loopholetv.data.db.AppDatabase
import io.github.loopholetv.data.db.ChannelRef
import io.github.loopholetv.data.db.PlaylistEntity
import io.github.loopholetv.data.db.PlaylistType
import io.github.loopholetv.data.db.inMemoryDb
import io.github.loopholetv.data.parental.PinHasher
import io.github.loopholetv.data.repo.ChannelEdits
import io.github.loopholetv.data.repo.ChannelOverlay
import io.github.loopholetv.data.repo.ImportError
import io.github.loopholetv.data.repo.ImportResult
import io.github.loopholetv.data.repo.LocalM3uOpener
import io.github.loopholetv.data.repo.PlaylistRepository
import io.github.loopholetv.data.repo.PlaylistUploads
import io.github.loopholetv.data.repo.sweepToPlaylists
import io.github.loopholetv.data.settings.ParentalSettings
import io.github.loopholetv.data.settings.SettingsLock
import io.github.loopholetv.data.xtream.XtreamClient
import io.github.loopholetv.setup.SetupExporter
import io.github.loopholetv.setup.SetupImporter
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.emptyPreferences
import io.github.loopholetv.data.settings.SettingsStore
import io.github.loopholetv.link.ForwardCall
import io.github.loopholetv.link.LinkAuth
import io.github.loopholetv.link.LinkClient
import io.github.loopholetv.link.LinkGroup
import io.github.loopholetv.link.LinkHost
import io.github.loopholetv.link.LinkedTv
import io.github.loopholetv.link.PhoneForward
import io.github.loopholetv.link.groupTag
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Socket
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
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

private const val FULL_TEXT = "This TV already keeps 40 MB of uploaded playlists. Delete one first."

private val anyJson = Moshi.Builder().build().adapter(Any::class.java)

private fun m3u(vararg names: String) = "#EXTM3U\n" + names.joinToString("") { "#EXTINF:-1 group-title=\"G\",$it\nhttp://e.test/$it.ts\n" }

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class UploadApiTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val loopback = InetAddress.getByName("127.0.0.1") as Inet4Address
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val store = InMemoryPairingStore()
    private val pairing = PhonePairing(store, System::currentTimeMillis)
    private val http = LocalHttpServer(scope, maxPerRemote = 6)
    private val jar = MemoryCookieJar()
    private val client = OkHttpClient.Builder()
        .cookieJar(jar)
        .readTimeout(60, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()

    @Volatile private var parental = ParentalSettings()

    private val phone = PhoneServer(
        scope = scope,
        server = http,
        pairing = pairing,
        store = store,
        lanAddress = { loopback },
        watchNetwork = { AutoCloseable { } },
        asset = { null },
        tvName = { "Den TV" },
        parental = PhoneParental(
            ready = { },
            settings = { parental },
            matches = { pin -> PinHasher.matches(pin, parental.pinSalt!!, parental.pinHash!!) },
        ),
    )

    private lateinit var db: AppDatabase
    private lateinit var repo: PlaylistRepository
    private lateinit var uploads: PlaylistUploads
    private lateinit var opener: LocalM3uOpener
    private lateinit var upload: UploadApi
    private val jobs = PhoneJobs(scope)
    private val dir get() = File(tmp.root, "playlist-uploads")
    private var port = 0

    private fun newUploadApi(timeoutMs: Long = 300_000) = UploadApi(
        uploads = uploads,
        jobs = jobs,
        check = { opener.checkStaged(it) },
        addFile = { n, loc, p -> repo.addLocalFile(n, loc, p) },
        setLocation = { id, loc -> db.setupDao().setUrl(id, loc) },
        refreshPlaylist = { id, p -> repo.refresh(id, p) },
        refreshGuide = { _, _ -> },
        guideAfterRefresh = { false },
        delete = { repo.delete(it) },
        bodyTimeoutMs = timeoutMs,
    )

    private fun playlistApi(upload: UploadApi) = PlaylistApi(
        jobs = jobs,
        work = scope,
        playlists = { db.playlistDao().all().first() },
        channelCounts = { emptyMap() },
        playlist = { db.playlistDao().byId(it) },
        addM3u = { _, _, _ -> ImportResult.Failure(ImportError.Unexpected, "") },
        addXtream = { _, _, _ -> ImportResult.Failure(ImportError.Unexpected, "") },
        addStalker = { _, _, _ -> ImportResult.Failure(ImportError.Unexpected, "") },
        refreshGuide = { _, _ -> },
        updateSource = { id, _, _ -> ImportResult.Success(id, 0) },
        refreshPlaylist = { id, p -> repo.refresh(id, p) },
        guideAfterRefresh = { false },
        setEnabled = { _, _ -> },
        afterEnabled = { },
        delete = { repo.delete(it) },
        uploads = upload,
        isUploaded = uploads::isUploaded,
    )

    @Before fun setUp() {
        db = inMemoryDb()
        uploads = PlaylistUploads(dir)
        opener = LocalM3uOpener(ApplicationProvider.getApplicationContext<Context>().contentResolver, File(tmp.root, "sources"))
        repo = PlaylistRepository(db, OkHttpClient(), XtreamClient(OkHttpClient()), local = opener, uploads = uploads)
        ShadowLog.clear()
    }

    private fun start(timeoutMs: Long = 300_000) {
        upload = newUploadApi(timeoutMs)
        playlistApi(upload).register(phone)
        phone.onForeground(true)
        port = runBlocking { withTimeout(5_000) { phone.address.first { it != null }!!.port } }
        pairing.open()
        postJson("/api/pair", """{"code":"${pairing.code.value}"}""").let { assertEquals(200, it.first) }
    }

    @After fun tearDown() {
        phone.onForeground(false)
        http.stop()
        scope.cancel()
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
        db.close()
    }

    private fun url(path: String) = "http://127.0.0.1:$port$path"

    private fun postJson(path: String, body: String): Pair<Int, String> = client.newCall(
        Request.Builder().url(url(path)).post(body.toRequestBody("application/json".toMediaType())).header("X-Loophole", "1").build(),
    ).execute().use { it.code to it.body.string() }

    private fun send(path: String, body: RequestBody): Pair<Int, String> = client.newCall(
        Request.Builder().url(url(path)).post(body).header("X-Loophole", "1").build(),
    ).execute().use { it.code to it.body.string() }

    private fun upload(bytes: ByteArray, name: String = "Mine") =
        send("/api/playlists/upload?name=${java.net.URLEncoder.encode(name, "UTF-8")}", bytes.toRequestBody("application/octet-stream".toMediaType()))

    private fun upload(text: String, name: String = "Mine") = upload(text.toByteArray(), name)

    private fun replace(id: Long, text: String) =
        send("/api/playlists/$id/file", text.toByteArray().toRequestBody("application/octet-stream".toMediaType()))

    @Suppress("UNCHECKED_CAST")
    private fun json(text: String): Map<String, Any?> = anyJson.fromJson(text) as Map<String, Any?>

    private fun get(path: String): String =
        client.newCall(Request.Builder().url(url(path)).build()).execute().use { it.body.string() }

    /** Waits until the job [body] names has ended; returns its last state. */
    private fun finished(body: String): Map<String, Any?> {
        val id = (json(body)["job"] as Number).toLong()
        val end = System.currentTimeMillis() + 20_000
        while (true) {
            val job = json(get("/api/job"))
            if ((job["id"] as Number?)?.toLong() == id && (job["phase"] == "done" || job["phase"] == "failed")) return job
            check(System.currentTimeMillis() < end) { "job never ended: $job" }
            Thread.sleep(20)
        }
    }

    private fun stored(): List<String> = dir.list().orEmpty().sorted()

    private fun playlists(): List<PlaylistEntity> = runBlocking { db.playlistDao().all().first() }

    private fun eventually(timeoutMs: Long = 10_000, check: () -> Boolean) {
        val end = System.nanoTime() + timeoutMs * 1_000_000
        while (!check()) {
            if (System.nanoTime() > end) throw AssertionError("timed out")
            Thread.sleep(20)
        }
    }

    private fun rawHead(path: String, extra: String): String {
        val cookie = jar.cookies.first { it.name == PHONE_COOKIE }.value
        return "POST $path HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nX-Loophole: 1\r\nCookie: $PHONE_COOKIE=$cookie\r\n" +
            "Content-Type: application/octet-stream\r\n$extra\r\n"
    }

    @Test fun uploadsAFileAndCreatesALocalFilePlaylist() {
        start()
        val (code, body) = upload(m3u("One", "Two"), name = "Living room")
        assertEquals(body, 202, code)
        val job = finished(body)
        assertEquals("done", job["phase"])
        val p = playlists().single()
        assertEquals("Living room", p.name)
        assertEquals(PlaylistType.M3U_FILE, p.type)
        assertEquals(File(dir, "${p.id}.m3u").absolutePath, p.url)
        assertTrue(uploads.isUploaded(p.url, p.id))
        assertEquals(m3u("One", "Two"), File(p.url!!).readText())
        assertEquals(listOf("${p.id}.m3u"), stored())
        assertEquals(2, runBlocking { db.channelDao().channelsOf(p.id) }.size)
    }

    @Test fun deletingThePlaylistRemovesItsFile() {
        start()
        finished(upload(m3u("One")).second)
        val p = playlists().single()
        assertEquals(listOf("${p.id}.m3u"), stored())
        assertEquals(200, postJson("/api/playlists/${p.id}/delete", "{}").first)
        eventually { playlists().isEmpty() && stored().isEmpty() }
    }

    @Test fun oversizeFileGets413AndLeavesNothing() {
        start()
        Socket("127.0.0.1", port).use { s ->
            s.soTimeout = 5_000
            s.getOutputStream().write(rawHead("/api/playlists/upload?name=x", "Content-Length: ${20L * 1024 * 1024 + 1}\r\n").toByteArray())
            assertEquals("HTTP/1.1 413 Content Too Large", s.getInputStream().bufferedReader(Charsets.ISO_8859_1).readLine())
        }
        assertEquals(emptyList<String>(), stored())
        assertTrue(playlists().isEmpty())
    }

    @Test fun totalOver40MbIsRefusedWithTheTvsText() {
        start()
        val chunk = ByteArray(10 * 1024 * 1024)
        for (id in 101L..103L) uploads.commit(uploads.stage().also { it.writeBytes(chunk) }, id)
        val before = stored()
        val (code, body) = upload(m3u("One").padEnd(11 * 1024 * 1024, '#'))
        assertEquals(409, code)
        assertEquals("uploads_full", json(body)["error"])
        assertEquals(FULL_TEXT, json(body)["message"])
        assertEquals(before, stored())
        assertTrue(playlists().isEmpty())
    }

    @Test fun secondUploadWhileOneRuns409() {
        start()
        val bytes = m3u("One").toByteArray()
        Socket("127.0.0.1", port).use { s ->
            s.soTimeout = 20_000
            val out = s.getOutputStream()
            out.write(rawHead("/api/playlists/upload?name=first", "Content-Length: ${bytes.size}\r\n").toByteArray())
            out.write(bytes, 0, 10)
            out.flush()
            eventually { dir.list().orEmpty().any { it.startsWith(".up-") } }
            val (code, body) = upload(m3u("Two"), name = "second")
            assertEquals(409, code)
            assertEquals("upload_busy", json(body)["error"])
            out.write(bytes, 10, bytes.size - 10)
            out.flush()
            val reply = s.getInputStream().bufferedReader(Charsets.ISO_8859_1).readLine()
            assertEquals("HTTP/1.1 202 Status", reply)
        }
        eventually { playlists().size == 1 && stored() == listOf("${playlists().single().id}.m3u") }
        assertEquals("first", playlists().single().name)
        // Free again afterwards.
        assertEquals(202, upload(m3u("Three"), name = "third").first)
    }

    @Test fun bodyDeadline408ThrowsTheTempAway() {
        start(timeoutMs = 700)
        Socket("127.0.0.1", port).use { s ->
            s.soTimeout = 10_000
            val out = s.getOutputStream()
            out.write(rawHead("/api/playlists/upload?name=slow", "Content-Length: 1000\r\n").toByteArray())
            out.write("#EXTM3U\n".toByteArray())
            out.flush()
            val reader = s.getInputStream().bufferedReader(Charsets.ISO_8859_1)
            assertEquals("HTTP/1.1 408 Request Timeout", reader.readLine())
        }
        eventually { stored().isEmpty() }
        assertTrue(playlists().isEmpty())
    }

    @Test fun emptyFileSaysSo() {
        start()
        val (code, body) = upload(ByteArray(0))
        assertEquals(400, code)
        assertEquals("empty_file", json(body)["error"])
        assertEquals("The file is empty.", json(body)["message"])
        assertEquals(emptyList<String>(), stored())
    }

    @Test fun htmlPageIsRejectedWithTheFileWording() {
        start()
        val (code, body) = upload("<!DOCTYPE html><html><body>Login</body></html>")
        assertEquals(422, code)
        assertEquals("not_a_playlist", json(body)["error"])
        assertEquals("The file is a web page, not an M3U playlist.", json(body)["message"])
        assertEquals(emptyList<String>(), stored())
        assertTrue(playlists().isEmpty())
    }

    @Test fun failedLoadDeletesTheFile() {
        start()
        val (code, body) = upload("hello\nthis is not a playlist\n")
        assertEquals(202, code)
        val job = finished(body)
        assertEquals("failed", job["phase"])
        assertEquals("That file isn't an M3U playlist.", job["message"])
        assertEquals(emptyList<String>(), stored())
        assertTrue(playlists().isEmpty())
        // A list with no channels in it is the other failure.
        val (code2, body2) = upload("#EXTM3U\n# nothing here\n")
        assertEquals(202, code2)
        assertEquals("failed", finished(body2)["phase"])
        assertEquals(emptyList<String>(), stored())
        assertTrue(playlists().isEmpty())
    }

    /** A body that counts what is asked of it and how far the temp file has kept up. */
    private inner class CountingBody(private val total: Long) : InputStream() {
        var consumed = 0L
        var biggestRead = 0
        var worstLag = 0L
        private val line = ("# " + "x".repeat(1021) + "\n").toByteArray()
        private val head = m3u("Big").toByteArray()

        override fun read(): Int = throw UnsupportedOperationException()

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (consumed >= total) return -1
            biggestRead = maxOf(biggestRead, len)
            val temp = dir.listFiles().orEmpty().firstOrNull { it.name.startsWith(".up-") }
            worstLag = maxOf(worstLag, consumed - (temp?.length() ?: 0L))
            val n = minOf(len.toLong(), total - consumed).toInt()
            for (i in 0 until n) {
                val at = (consumed + i)
                b[off + i] = if (at < head.size) head[at.toInt()] else line[((at - head.size) % line.size).toInt()]
            }
            consumed += n
            return n
        }
    }

    private class Captured : HttpResponse {
        var code = 0
        val out = ByteArrayOutputStream()
        override fun start(code: Int, contentType: String?, length: Long?, headers: Map<String, String>) {
            this.code = code
        }
        override val body: OutputStream get() = out
    }

    @Test fun neverHoldsTheBodyInMemory() {
        start()
        val total = 20L * 1024 * 1024
        val body = CountingBody(total)
        val res = Captured()
        val req = HttpRequest("POST", "/api/playlists/upload", mapOf("name" to "Big"), emptyMap(), loopback, body = body, bodyLength = total)
        runBlocking { upload.upload(req, res) }
        assertEquals(res.out.toString(), 202, res.code)
        assertEquals(total, body.consumed)
        assertTrue("asked for ${body.biggestRead} at once", body.biggestRead <= 64 * 1024)
        assertTrue("temp file lagged ${body.worstLag} bytes", body.worstLag <= 1024 * 1024)
        val job = finished(res.out.toString())
        assertEquals("done", job["phase"])
        assertEquals(total, File(playlists().single().url!!).length())
    }

    @Test fun needsTheSettingsLock() {
        start()
        val salt = PinHasher.newSalt()
        parental = ParentalSettings(PinHasher.hash("1234", salt), salt, 15, SettingsLock.ALL)
        val (code, body) = upload(m3u("One"))
        assertEquals(401, code)
        assertEquals("""{"pin":true}""", body)
        assertEquals(emptyList<String>(), stored())
        assertTrue(playlists().isEmpty())
        assertEquals(200, postJson("/api/pin", """{"pin":"1234"}""").first)
        assertEquals(202, upload(m3u("One")).first)
    }

    @Test fun noContentLengthIs411() {
        start()
        Socket("127.0.0.1", port).use { s ->
            s.soTimeout = 5_000
            s.getOutputStream().write(rawHead("/api/playlists/upload?name=x", "").toByteArray())
            assertEquals("HTTP/1.1 411 Length Required", s.getInputStream().bufferedReader(Charsets.ISO_8859_1).readLine())
        }
        Socket("127.0.0.1", port).use { s ->
            s.soTimeout = 5_000
            s.getOutputStream().write(rawHead("/api/playlists/upload?name=x", "Transfer-Encoding: chunked\r\n").toByteArray())
            assertEquals("HTTP/1.1 411 Length Required", s.getInputStream().bufferedReader(Charsets.ISO_8859_1).readLine())
        }
        assertEquals(emptyList<String>(), stored())
    }

    @Test fun pathIsNeverInResponsesOrLogs() {
        start()
        val seen = StringBuilder()
        seen.append(upload(m3u("One"), name = "../../etc/passwd").also { finished(it.second) }.second)
        seen.append(upload("<html></html>").second)
        seen.append(upload(ByteArray(0)).second)
        seen.append(upload("junk\n").also { finished(it.second) }.second)
        seen.append(get("/api/job"))
        seen.append(get("/api/playlists"))
        val id = playlists().single().id
        seen.append(replace(id, "<html></html>").second)
        seen.append(replace(id, m3u("Two")).also { finished(it.second) }.second)
        seen.append(replace(999, m3u("Two")).second)
        val text = seen.toString()
        val secrets = listOf(tmp.root.absolutePath, "playlist-uploads", ".up-", "$id.m3u", "etc/passwd")
        for (s in secrets) assertFalse(s, text.contains(s) && s != "etc/passwd")
        // The name is the user's text, kept as text, and never makes a path.
        assertEquals("../../etc/passwd", playlists().single().name)
        assertEquals(listOf("$id.m3u"), stored())
        assertFalse(File(tmp.root, "etc").exists())
        val logs = ShadowLog.getLogs().joinToString("\n") { it.msg.orEmpty() }
        for (s in secrets) assertFalse("log has $s", logs.contains(s))
    }

    @Test fun replaceFileKeepsChannelEdits() {
        start()
        val first = upload(m3u("Alpha", "Beta"))
        finished(first.second)
        val p = playlists().single()
        val alpha = runBlocking { db.channelDao().channelsOf(p.id) }.single { it.name == "Alpha" }
        runBlocking { ChannelEdits(db, ChannelOverlay(db)).rename(ChannelRef(p.id, alpha.key), "My Alpha") }

        val (code, body) = replace(p.id, m3u("Alpha", "Beta", "Gamma"))
        assertEquals(body, 202, code)
        assertEquals("done", finished(body)["phase"])
        val channels = runBlocking { db.channelDao().channelsOf(p.id) }
        assertEquals(3, channels.size)
        assertEquals("My Alpha", channels.single { it.name == "Alpha" }.customName)
        assertEquals(m3u("Alpha", "Beta", "Gamma"), File(playlists().single().url!!).readText())
        assertEquals(listOf("${p.id}.m3u"), stored())
        assertEquals(p.id, playlists().single().id)
    }

    @Test fun aReplaceThatFailsKeepsTheOldFile() {
        start()
        finished(upload(m3u("Alpha", "Beta")).second)
        val p = playlists().single()
        // A web page is turned away before anything changes.
        val (code, body) = replace(p.id, "<html>no</html>")
        assertEquals(422, code)
        assertEquals("not_a_playlist", json(body)["error"])
        // Text with no channels fails in the load, which puts the old file back.
        val job = finished(replace(p.id, "# no channels\n").second)
        assertEquals("failed", job["phase"])
        assertEquals(m3u("Alpha", "Beta"), File(playlists().single().url!!).readText())
        assertEquals(listOf("${p.id}.m3u"), stored())
        assertEquals(2, runBlocking { db.channelDao().channelsOf(p.id) }.size)
    }

    @Test fun replaceOnATvOnlyPlaylistIs403() {
        start()
        val copies = File(tmp.root, "sources").also { it.mkdirs() }
        val other = File(copies, "7.m3u").also { it.writeText(m3u("Old")) }
        val tvOnly = runBlocking {
            db.playlistDao().insert(
                PlaylistEntity(
                    name = "Copied", type = PlaylistType.M3U_FILE, url = other.absolutePath, xtreamServer = null, xtreamUser = null,
                    xtreamPass = null, epgUrlsFromSource = "", manualEpgUrl = null, lastRefreshedAt = null, lastError = null,
                ),
            )
        }
        val remote = runBlocking {
            db.playlistDao().insert(
                PlaylistEntity(
                    name = "Link", type = PlaylistType.M3U, url = "http://x.example/l.m3u", xtreamServer = null, xtreamUser = null,
                    xtreamPass = null, epgUrlsFromSource = "", manualEpgUrl = null, lastRefreshedAt = null, lastError = null,
                ),
            )
        }
        for (id in listOf(tvOnly, remote)) {
            val (code, body) = replace(id, m3u("New"))
            assertEquals(403, code)
            assertEquals("""{"error":"not_uploaded"}""", body)
        }
        assertEquals(m3u("Old"), other.readText())
        assertEquals(emptyList<String>(), stored())
        assertEquals(404, replace(999, m3u("New")).first)
    }

    @Test fun copyOfAnUploadedPlaylistOnAnotherTvIsTvOnlyForReplace() {
        // TV A keeps an uploaded playlist; its setup is copied to this TV.
        val dbA = inMemoryDb()
        val uploadsA = PlaylistUploads(File(tmp.root, "a/playlist-uploads"))
        val fileA = uploadsA.commit(uploadsA.stage().also { it.writeText(m3u("One")) }, 1)
        assertTrue(uploadsA.isUploaded(fileA.absolutePath, 1))
        runBlocking {
            dbA.playlistDao().insert(
                PlaylistEntity(
                    name = "Up", type = PlaylistType.M3U_FILE, url = fileA.absolutePath, xtreamServer = null, xtreamUser = null,
                    xtreamPass = null, epgUrlsFromSource = "", manualEpgUrl = null, lastRefreshedAt = null, lastError = null,
                ),
            )
        }
        fun settings(name: String) = SettingsStore(
            PreferenceDataStoreFactory.create(corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }, scope = scope) {
                File(tmp.root, "$name.preferences_pb")
            },
        )
        val resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver
        val bundle = runBlocking { SetupExporter(dbA, settings("a"), LocalM3uOpener(resolver, File(tmp.root, "a/sources"))).export("A").bundle }
        dbA.close()
        start()
        runBlocking { SetupImporter(db, settings("b"), opener).import(bundle) }

        val copy = playlists().single()
        assertEquals(PlaylistType.M3U_FILE, copy.type)
        assertTrue(File(copy.url!!).isFile)
        assertFalse(uploads.isUploaded(copy.url, copy.id))
        val (code, body) = replace(copy.id, m3u("New"))
        assertEquals(403, code)
        assertEquals("""{"error":"not_uploaded"}""", body)
        // It can still be refreshed from the phone, and deleted.
        assertEquals("done", finished(postJson("/api/playlists/${copy.id}/refresh", "{}").second)["phase"])
        assertEquals(200, postJson("/api/playlists/${copy.id}/delete", "{}").first)
    }

    @Test fun truncatedBodyIsRefusedAndLeavesNothing() {
        start()
        Socket("127.0.0.1", port).use { s ->
            s.soTimeout = 10_000
            val out = s.getOutputStream()
            out.write(rawHead("/api/playlists/upload?name=short", "Content-Length: 1000\r\n").toByteArray())
            out.write("#EXTM3U\n".toByteArray())
            out.flush()
            s.shutdownOutput()
            val line = s.getInputStream().bufferedReader(Charsets.ISO_8859_1).readLine()
            assertTrue(line, line.startsWith("HTTP/1.1 4"))
        }
        eventually { stored().isEmpty() }
        assertTrue(playlists().isEmpty())
    }

    @Test fun anotherPlaylistsFileIsNotReplaceable() {
        start()
        finished(upload(m3u("One")).second)
        val first = playlists().single()
        // A playlist whose address is the stored file of a different playlist is not an uploaded one.
        val other = runBlocking {
            db.playlistDao().insert(
                PlaylistEntity(
                    name = "Borrowed", type = PlaylistType.M3U_FILE, url = File(dir, "${first.id}.m3u").absolutePath, xtreamServer = null,
                    xtreamUser = null, xtreamPass = null, epgUrlsFromSource = "", manualEpgUrl = null, lastRefreshedAt = null, lastError = null,
                ),
            )
        }
        val (code, body) = replace(other, m3u("New"))
        assertEquals(403, code)
        assertEquals("""{"error":"not_uploaded"}""", body)
        assertEquals(m3u("One"), File(first.url!!).readText())
        assertEquals(listOf("${first.id}.m3u"), stored())
    }

    @Test fun replaceAndRenameNeedTheSettingsLock() {
        start()
        finished(upload(m3u("One")).second)
        val p = playlists().single()
        val salt = PinHasher.newSalt()
        parental = ParentalSettings(PinHasher.hash("1234", salt), salt, 15, SettingsLock.ALL)
        assertEquals(401 to """{"pin":true}""", replace(p.id, m3u("Two")))
        assertEquals(401 to """{"pin":true}""", postJson("/api/playlists/${p.id}/rename", """{"name":"Other"}"""))
        assertEquals(m3u("One"), File(p.url!!).readText())
        assertEquals("Mine", playlists().single().name)
        assertEquals(listOf("${p.id}.m3u"), stored())
        assertEquals(200, postJson("/api/pin", """{"pin":"1234"}""").first)
        assertEquals(200, postJson("/api/playlists/${p.id}/rename", """{"name":"Other"}""").first)
        assertEquals("done", finished(replace(p.id, m3u("Two")).second)["phase"])
    }

    @Test fun replaceCountsTheFileItFrees() {
        start()
        val mb = 1024 * 1024
        // 15 MB held by the playlist being replaced and 20 MB by another file: 35 MB of the 40.
        val id = runBlocking {
            db.playlistDao().insert(
                PlaylistEntity(
                    name = "Big", type = PlaylistType.M3U_FILE, url = null, xtreamServer = null, xtreamUser = null,
                    xtreamPass = null, epgUrlsFromSource = "", manualEpgUrl = null, lastRefreshedAt = null, lastError = null,
                ),
            )
        }
        val stored = uploads.commit(uploads.stage().also { it.writeText(m3u("Old").padEnd(15 * mb, '#')) }, id)
        runBlocking { db.setupDao().setUrl(id, stored.absolutePath) }
        uploads.commit(uploads.stage().also { it.writeBytes(ByteArray(20 * mb)) }, 900)
        // A new playlist of 6 MB does not fit; a 19 MB file in place of the 15 MB one does (35 - 15 + 19 = 39).
        val (code, body) = upload(m3u("New").padEnd(6 * mb, '#'))
        assertEquals(409, code)
        assertEquals("uploads_full", json(body)["error"])
        val (code2, body2) = replace(id, m3u("New").padEnd(19 * mb, '#'))
        assertEquals(body2, 202, code2)
        assertEquals("done", finished(body2)["phase"])
        assertEquals(19L * mb, File(playlists().single().url!!).length())
    }

    @Test fun sweepAfterACopiedSetupRemovesFilesOfReplacedPlaylists() {
        start()
        finished(upload(m3u("One")).second)
        val old = playlists().single()
        val inFlight = uploads.stage()
        val stray = uploads.commit(uploads.stage().also { it.writeText("x") }, 777)
        val dbA = inMemoryDb()
        runBlocking {
            dbA.playlistDao().insert(
                PlaylistEntity(
                    name = "From A", type = PlaylistType.M3U, url = "http://a.example/l.m3u", xtreamServer = null, xtreamUser = null,
                    xtreamPass = null, epgUrlsFromSource = "", manualEpgUrl = null, lastRefreshedAt = null, lastError = null,
                ),
            )
        }
        val settings = { name: String ->
            SettingsStore(
                PreferenceDataStoreFactory.create(corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }, scope = scope) {
                    File(tmp.root, "$name.preferences_pb")
                },
            )
        }
        val resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver
        val bundle = runBlocking { SetupExporter(dbA, settings("a"), LocalM3uOpener(resolver, File(tmp.root, "a/sources"))).export("A").bundle }
        dbA.close()
        runBlocking {
            SetupImporter(db, settings("b"), opener, onReplaced = { uploads.sweepToPlaylists(db, keepTemps = true) }).import(bundle)
        }
        assertEquals(listOf("From A"), playlists().map { it.name })
        assertFalse(File(dir, "${old.id}.m3u").exists())
        assertFalse(stray.exists())
        // A file being received at that moment is left alone.
        assertTrue(inFlight.isFile)
    }

    // --- Through another TV ---

    private val group = LinkGroup(
        "house-group",
        ByteArray(32) { (it + 5).toByte() },
        listOf(LinkedTv("tv-a", "A", 0), LinkedTv("tv-b", "B", 0)),
    )

    @Test fun uploadToAnotherTvThroughTheForwardHop() {
        start()
        // This TV (b) is the target; a second phone server (a) is the one the phone is paired with.
        val linkHttp = LocalHttpServer(scope, allow = { true }, maxPerRemote = 32)
        val host = LinkHost(LinkAuth({ group }, System::currentTimeMillis, { "tv-b" }, { true }), isLocal = { true })
        PhoneForward(peers = { emptyList() }, group = { group }, self = { "tv-b" }, call = ForwardCall { _, _, _, _, _ -> null }).install(phone, host)
        host.register(linkHttp)
        val linkPort = linkHttp.start(listOf(loopback))
        val aStore = InMemoryPairingStore()
        val aHttp = LocalHttpServer(scope, maxPerRemote = 8)
        val aPairing = PhonePairing(aStore, System::currentTimeMillis)
        val aPhone = PhoneServer(
            scope = scope, server = aHttp, pairing = aPairing, store = aStore,
            lanAddress = { loopback }, watchNetwork = { AutoCloseable { } }, asset = { null }, tvName = { "A" },
        )
        val linkClient = LinkClient(OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS).build(), group = { group })
        val peer = CastPeer("tv-b", "B", "127.0.0.1", linkPort, CastStatus.IDLE, true, null, null, null, 0, sync = 1, grp = groupTag(group.id))
        PhoneForward(
            peers = { listOf(peer) }, group = { group }, self = { "tv-a" },
            call = ForwardCall { p, path, body, length, read -> linkClient.call(p, "POST", path, body, length, read) },
        ).install(aPhone, LinkHost(LinkAuth({ group }, System::currentTimeMillis, { "tv-a" }, { true }), isLocal = { true }))
        aPhone.onForeground(true)
        val aPort = runBlocking { withTimeout(5_000) { aPhone.address.first { it != null }!!.port } }
        val aJar = MemoryCookieJar()
        val aClient = OkHttpClient.Builder().cookieJar(aJar).readTimeout(60, TimeUnit.SECONDS).retryOnConnectionFailure(false).build()
        try {
            aPairing.open()
            aClient.newCall(
                Request.Builder().url("http://127.0.0.1:$aPort/api/pair")
                    .post("""{"code":"${aPairing.code.value}"}""".toRequestBody("application/json".toMediaType())).header("X-Loophole", "1").build(),
            ).execute().use { assertEquals(200, it.code) }

            // A file of exactly 20 MB goes through.
            val total = 20L * 1024 * 1024
            val head = m3u("Hop").toByteArray()
            val body = object : RequestBody() {
                override fun contentType() = "application/octet-stream".toMediaType()
                override fun contentLength() = total
                override fun writeTo(sink: BufferedSink) {
                    sink.write(head)
                    val line = ("# " + "y".repeat(1021) + "\n").toByteArray()
                    var left = total - head.size
                    while (left > 0) {
                        val n = minOf(left, line.size.toLong()).toInt()
                        sink.write(line, 0, n)
                        left -= n
                    }
                }
            }
            val reply = aClient.newCall(
                Request.Builder().url("http://127.0.0.1:$aPort/api/tv/tv-b/playlists/upload?name=Hop").post(body).header("X-Loophole", "1").build(),
            ).execute().use { it.code to it.body.string() }
            assertEquals(reply.second, 202, reply.first)
            assertEquals("done", finished(reply.second)["phase"])
            assertEquals(total, File(playlists().single().url!!).length())
            assertEquals("Hop", playlists().single().name)

            // The target's own limit holds for a request that names a bigger body.
            val hash = "cd".repeat(32)
            val over = Captured()
            val big = HttpRequest(
                "POST", "/api/playlists/upload", mapOf("name" to "x"), emptyMap(), loopback,
                body = ByteArray(0).inputStream(), bodyLength = total + 1,
            )
            runBlocking { phone.serveForwarded(big, over, hash) }
            assertEquals(413, over.code)
            assertEquals(1, stored().size)
        } finally {
            aPhone.onForeground(false)
            aHttp.stop()
            linkHttp.stop()
            aClient.dispatcher.executorService.shutdown()
            aClient.connectionPool.evictAll()
        }
    }
}
