package io.github.loopholetv.phone

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.emptyPreferences
import androidx.test.core.app.ApplicationProvider
import com.squareup.moshi.Moshi
import io.github.loopholetv.backup.BackupCipher
import io.github.loopholetv.backup.BackupFile
import io.github.loopholetv.backup.BackupRead
import io.github.loopholetv.backup.BackupService
import io.github.loopholetv.cast.net.LocalHttpServer
import io.github.loopholetv.data.db.AppDatabase
import io.github.loopholetv.data.db.PlaylistEntity
import io.github.loopholetv.data.db.PlaylistType
import io.github.loopholetv.data.db.inMemoryDb
import io.github.loopholetv.data.parental.ParentalLock
import io.github.loopholetv.data.parental.PinHasher
import io.github.loopholetv.data.parental.clearedForTv
import io.github.loopholetv.data.repo.ChannelEdits
import io.github.loopholetv.data.repo.ChannelOverlay
import io.github.loopholetv.data.repo.LocalM3uOpener
import io.github.loopholetv.data.settings.ParentalSettings
import io.github.loopholetv.data.settings.SettingsLock
import io.github.loopholetv.data.settings.SettingsStore
import io.github.loopholetv.setup.SetupExporter
import io.github.loopholetv.setup.SetupImporter
import io.github.loopholetv.setup.discardFiles
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Socket
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import io.github.loopholetv.i18n.EnglishTexts
import io.github.loopholetv.i18n.resolve

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class PhoneBackupTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val loopback = InetAddress.getByName("127.0.0.1") as Inet4Address
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val store = InMemoryPairingStore()
    private val pairing = PhonePairing(store, System::currentTimeMillis)
    private val http = LocalHttpServer(scope, maxPerRemote = 4)
    private val jar = MemoryCookieJar()
    private val client = OkHttpClient.Builder()
        .cookieJar(jar)
        .readTimeout(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()

    @Volatile private var parental = ParentalSettings()
    @Volatile private var now = 1_000_000L
    private val created = Instant.parse("2026-11-27T10:15:30Z")
    private val password = "correct horse"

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
            clock = { now },
        ),
    )

    private lateinit var db: AppDatabase
    private lateinit var lock: ParentalLock
    private lateinit var service: BackupService
    private val uploads by lazy { tmp.newFolder("uploads") }
    private val staged = AtomicInteger()
    private var port = 0
    private var main = 0L

    @Before fun setUp() {
        db = inMemoryDb()
        val settings = SettingsStore(
            PreferenceDataStoreFactory.create(
                corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
                scope = scope,
            ) { File(tmp.root, "settings.preferences_pb") },
        )
        val files = LocalM3uOpener(ApplicationProvider.getApplicationContext<Context>().contentResolver, File(tmp.root, "sources"))
        val overlay = ChannelOverlay(db)
        lock = ParentalLock(settings, ChannelEdits(db, overlay), overlay, scope) { System.currentTimeMillis() }
        service = BackupService(
            export = SetupExporter(db, settings, files)::export,
            import = SetupImporter(db, settings, files, startLocked = lock::startLocked, lockForImport = lock::lockForImport)::import,
            afterImport = { },
            create = { _, _ -> error("not used") },
            tvName = { "Den TV" },
            stage = files::newTemp,
            scope = scope,
            clock = { created },
            zone = { ZoneId.of("UTC") },
        )
        main = addPlaylist("Main")
        BackupApi(
            service = service,
            stage = {
                val f = File(uploads, "upload-${staged.incrementAndGet()}")
                f to f.outputStream()
            },
            scope = scope,
            clock = { now },
        ).register(phone)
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

    private fun addPlaylist(name: String) = runBlocking {
        db.playlistDao().insert(
            PlaylistEntity(
                name = name, type = PlaylistType.M3U, url = "http://$name.example.test/list.m3u", xtreamServer = null,
                xtreamUser = null, xtreamPass = null, epgUrlsFromSource = "", manualEpgUrl = null, lastRefreshedAt = null,
                lastError = null,
            ),
        )
    }

    private fun playlistNames() = runBlocking { db.setupDao().playlists().map { it.name } }

    /** A backup of this TV as it is now. */
    private fun backup(password: String? = null): ByteArray {
        val out = ByteArrayOutputStream()
        runBlocking {
            val cleared = lock.clearedForTv() ?: run {
                lock.unlock()
                lock.clearedForTv()!!
            }
            service.writeTo(out, password, cleared)
        }
        return out.toByteArray()
    }

    private fun url(path: String) = "http://127.0.0.1:$port$path"

    private class Reply(val code: Int, val body: ByteArray, val disposition: String?) {
        val text get() = String(body, Charsets.UTF_8)
    }

    private fun get(path: String, c: OkHttpClient = client): Reply =
        c.newCall(Request.Builder().url(url(path)).build()).execute().use {
            Reply(it.code, it.body.bytes(), it.header("Content-Disposition"))
        }

    private fun postJson(path: String, body: String, c: OkHttpClient = client): Pair<Int, String> = c.newCall(
        Request.Builder().url(url(path)).post(body.toRequestBody("application/json".toMediaType()))
            .header("X-Loophole", "1").build(),
    ).execute().use { it.code to it.body.string() }

    private fun upload(bytes: ByteArray, c: OkHttpClient = client): Pair<Int, String> = c.newCall(
        Request.Builder().url(url("/api/backup/upload")).post(bytes.toRequestBody("application/octet-stream".toMediaType()))
            .header("X-Loophole", "1").build(),
    ).execute().use { it.code to it.body.string() }

    @Suppress("UNCHECKED_CAST")
    private fun json(text: String): Map<String, Any?> = anyJson.fromJson(text) as Map<String, Any?>

    private fun tokenOf(text: String) = json(text)["token"] as String

    private fun prepare(body: String = "{}"): String {
        val (code, text) = postJson("/api/backup/prepare", body)
        assertEquals(text, 200, code)
        return tokenOf(text)
    }

    private fun uploaded(bytes: ByteArray): String {
        val (code, text) = upload(bytes)
        assertEquals(text, 200, code)
        return tokenOf(text)
    }

    private fun inspect(token: String, password: String? = null): Pair<Int, String> {
        val pw = password?.let { "\"$it\"" } ?: "null"
        return postJson("/api/backup/inspect", """{"token":"$token","password":$pw}""")
    }

    private fun restore(token: String) = postJson("/api/backup/restore", """{"token":"$token"}""")

    private fun setPin(settingsLock: SettingsLock = SettingsLock.OFF, minutes: Int = 15) {
        val salt = PinHasher.newSalt()
        parental = ParentalSettings(PinHasher.hash("1234", salt), salt, minutes, settingsLock)
    }

    private fun enterPin() = postJson("/api/pin", """{"pin":"1234"}""")

    private fun stagedFiles(): List<File> = uploads.listFiles().orEmpty().toList()

    private fun eventually(timeoutMs: Long = 10_000, check: () -> Boolean) {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        while (!check()) {
            if (System.nanoTime() > deadline) throw AssertionError("timed out")
            Thread.sleep(20)
        }
    }

    private fun otherPhone(): OkHttpClient {
        val other = client.newBuilder().cookieJar(MemoryCookieJar()).build()
        pairing.open()
        assertEquals(200, postJson("/api/pair", """{"code":"${pairing.code.value}"}""", other).first)
        return other
    }

    private val expired = 410 to """{"error":"expired"}"""

    @Test fun downloadStreamsAPlainBackup() {
        val token = prepare()
        val reply = get("/api/backup?token=$token")
        assertEquals(200, reply.code)
        assertEquals("attachment; filename=\"loophole-backup-2026-11-27.loophole\"", reply.disposition)
        val read = BackupFile.read(reply.body.inputStream(), null) { null }
        assertTrue(read.toString(), read is BackupRead.Contents)
        read as BackupRead.Contents
        assertEquals("Den TV", read.info.tvName)
        assertEquals(listOf("Main"), read.bundle.playlists.map { it.name })
        read.bundle.discardFiles()
    }

    @Test fun downloadWithPasswordIsEncryptedAndTokenOneTime() {
        val token = prepare("""{"password":"$password"}""")
        val reply = get("/api/backup?token=$token")
        assertEquals(200, reply.code)
        assertTrue(BackupCipher.isEncrypted(reply.body.copyOf(8)))
        assertEquals(BackupRead.NeedsPassword, BackupFile.inspect(reply.body.inputStream(), null))
        val read = BackupFile.read(reply.body.inputStream(), password) { null }
        assertTrue(read.toString(), read is BackupRead.Contents)
        (read as BackupRead.Contents).bundle.discardFiles()
        val again = get("/api/backup?token=$token")
        assertEquals(expired, again.code to again.text)
    }

    @Test fun emptyPasswordMeansNone() {
        val reply = get("/api/backup?token=${prepare("""{"password":""}""")}")
        assertEquals(200, reply.code)
        assertEquals('{'.code.toByte(), reply.body[0])
    }

    @Test fun shortPasswordRefused() {
        assertEquals(400 to """{"error":"short_password"}""", postJson("/api/backup/prepare", """{"password":"abc"}"""))
    }

    @Test fun downloadTokenExpiresAfterTwoMinutes() {
        val token = prepare()
        now += 2 * 60_000L + 1_000L
        val reply = get("/api/backup?token=$token")
        assertEquals(expired, reply.code to reply.text)
        val unknown = get("/api/backup?token=nope")
        assertEquals(expired, unknown.code to unknown.text)
    }

    @Test fun tokensBelongToThePhoneThatAskedForThem() {
        val other = otherPhone()
        val download = prepare()
        val reply = get("/api/backup?token=$download", other)
        assertEquals(expired, reply.code to reply.text)
        // Still good for the phone that asked.
        assertEquals(200, get("/api/backup?token=$download").code)

        val token = uploaded(backup())
        assertEquals(expired, postJson("/api/backup/inspect", """{"token":"$token","password":null}""", other))
        assertEquals(200, inspect(token).first)
        assertEquals(expired, postJson("/api/backup/restore", """{"token":"$token"}""", other))
        assertEquals(200, restore(token).first)
    }

    @Test fun pinNeededForEveryBackupPostWhenPinSet() {
        setPin(SettingsLock.OFF)
        val bytes = backup()
        val need = 401 to """{"pin":true}"""
        assertEquals(need, postJson("/api/backup/prepare", "{}"))
        assertEquals(need, upload(bytes))
        assertEquals(need, inspect("x"))
        assertEquals(need, restore("x"))
        assertTrue(stagedFiles().isEmpty())
        assertEquals(200, enterPin().first)
        assertEquals(200, get("/api/backup?token=${prepare()}").code)
        val token = uploaded(bytes)
        assertEquals(200, inspect(token).first)
        assertEquals(200, restore(token).first)
    }

    @Test fun downloadNeedsTheSessionStillCleared() {
        setPin(SettingsLock.OFF, minutes = 1)
        assertEquals(200, enterPin().first)
        val token = prepare()
        // The phone's unlock runs out between asking and downloading.
        now += 61_000L
        val reply = get("/api/backup?token=$token")
        assertEquals(401, reply.code)
        assertEquals(expired, get("/api/backup?token=$token").let { it.code to it.text })
    }

    @Test fun uploadInspectRestoreFlow() {
        val bytes = backup(password)
        runBlocking { db.playlistDao().delete(main) }
        addPlaylist("Other")
        assertEquals(listOf("Other"), playlistNames())

        val (code, text) = upload(bytes)
        assertEquals(200, code)
        assertEquals(true, json(text)["encrypted"])
        val token = tokenOf(text)

        assertEquals(403 to """{"error":"needs_password"}""", inspect(token))
        assertEquals(403 to """{"error":"wrong_password"}""", inspect(token, "wrong one"))
        val (ok, info) = inspect(token, password)
        assertEquals(200, ok)
        assertEquals(mapOf("createdAt" to "2026-11-27T10:15:30Z", "tvName" to "Den TV"), json(info))

        runBlocking {
            val heard = async(start = CoroutineStart.UNDISPATCHED) { service.messages.first() }
            assertEquals(200 to """{"ok":true,"skippedFiles":0}""", restore(token))
            assertEquals("Backup restored from your phone", withTimeout(5_000) { heard.await() }.resolve(EnglishTexts))
        }
        assertEquals(listOf("Main"), playlistNames())
        assertTrue(stagedFiles().isEmpty())
    }

    @Test fun plainUploadIsNotEncrypted() {
        val (code, text) = upload(backup())
        assertEquals(200, code)
        assertEquals(false, json(text)["encrypted"])
    }

    @Test fun restoreBeforeInspectRefused() {
        val token = uploaded(backup())
        assertEquals(409 to """{"error":"not_inspected"}""", restore(token))
        assertEquals(200, inspect(token).first)
        assertEquals(200, restore(token).first)
    }

    @Test fun restoreTokenIsOneTime() {
        val token = uploaded(backup())
        assertEquals(200, inspect(token).first)
        assertEquals(200, restore(token).first)
        assertEquals(expired, restore(token))
        assertEquals(expired, inspect(token))
    }

    @Test fun uploadOver80MbRefused() {
        val cookie = jar.cookies.first { it.name == PHONE_COOKIE }.value
        Socket("127.0.0.1", port).use { s ->
            s.soTimeout = 5_000
            val head = "POST /api/backup/upload HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nX-Loophole: 1\r\n" +
                "Cookie: $PHONE_COOKIE=$cookie\r\nContent-Type: application/octet-stream\r\n" +
                "Content-Length: ${BackupApi.MAX_BACKUP_UPLOAD_BYTES + 1}\r\n\r\n"
            s.getOutputStream().write(head.toByteArray(Charsets.ISO_8859_1))
            assertEquals("HTTP/1.1 413 Content Too Large", s.getInputStream().bufferedReader(Charsets.ISO_8859_1).readLine())
        }
        assertTrue(stagedFiles().isEmpty())
    }

    @Test fun garbageUploadNotABackup() {
        assertEquals(422 to """{"error":"not_backup"}""", upload("hello, this is not a backup".toByteArray()))
        assertTrue(stagedFiles().isEmpty())
    }

    @Test fun abandonedUploadIsDeleted() {
        val token = uploaded(backup())
        assertEquals(1, stagedFiles().size)
        now += 10 * 60_000L + 1_000L
        assertEquals(expired, inspect(token))
        assertTrue(stagedFiles().isEmpty())

        val first = uploaded(backup())
        val firstFile = stagedFiles().single()
        val second = uploaded(backup())
        assertFalse(firstFile.exists())
        assertEquals(1, stagedFiles().size)
        assertEquals(expired, inspect(first))
        assertEquals(200, inspect(second).first)
    }

    @Test fun stoppingTheServerDeletesTheUpload() {
        uploaded(backup())
        assertEquals(1, stagedFiles().size)
        phone.onForeground(false)
        eventually { stagedFiles().isEmpty() }
    }

    @Test fun newerBackupRefused() {
        val newer = """{"format":"loophole-backup","version":2,"createdAt":"2030-01-01T00:00:00Z","tvName":"X","bundle":{}}"""
        val token = uploaded(newer.toByteArray())
        assertEquals(422 to """{"error":"newer_version"}""", inspect(token))
    }

    @Test fun damagedBackupFailsToRestore() {
        val bytes = backup()
        val token = uploaded(bytes.copyOf(bytes.size - 10))
        // Its head reads fine; the rest is cut short.
        assertEquals(200, inspect(token).first)
        assertEquals(500 to """{"error":"restore_failed"}""", restore(token))
        assertEquals(listOf("Main"), playlistNames())
        assertTrue(stagedFiles().isEmpty())
    }

    @Test fun uploadIsStoredAsSent() {
        val bytes = backup(password)
        uploaded(bytes)
        assertArrayEquals(bytes, stagedFiles().single().readBytes())
    }
}

private val anyJson = Moshi.Builder().build().adapter(Any::class.java)
