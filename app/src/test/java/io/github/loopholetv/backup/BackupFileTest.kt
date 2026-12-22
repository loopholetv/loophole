package io.github.loopholetv.backup

import com.squareup.moshi.JsonReader
import io.github.loopholetv.data.db.PlaylistType
import io.github.loopholetv.setup.SetupBundle
import io.github.loopholetv.setup.SetupFavourite
import io.github.loopholetv.setup.SetupFile
import io.github.loopholetv.setup.SetupPlaylist
import io.github.loopholetv.setup.SetupProfile
import io.github.loopholetv.setup.sampleBundle
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import java.time.Instant
import kotlin.random.Random

class BackupFileTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val stageDir by lazy { tmp.newFolder("staged") }
    private var staged = 0

    private fun stage(): Pair<File, OutputStream> {
        staged++
        val f = File.createTempFile(".tmp-", null, stageDir)
        return f to f.outputStream()
    }

    private fun stagedFiles() = stageDir.listFiles().orEmpty().toList()

    private val created = Instant.parse("2026-11-27T10:15:30.987654Z")
    private val createdText = "2026-11-27T10:15:30Z"
    private val tvName = "Den TV"
    private val password = "fixture-password"

    /** Fast enough for tests; the default count is checked through the committed fixture. */
    private val fastIterations = 100_000

    private fun backup(bundle: SetupBundle = sampleBundle(), password: String? = null): ByteArray {
        val out = ByteArrayOutputStream()
        BackupFile.write(out, bundle, created, tvName, password, SecureRandom(), fastIterations)
        return out.toByteArray()
    }

    private fun encrypt(plain: ByteArray, password: String = this.password): ByteArray {
        val out = ByteArrayOutputStream()
        BackupCipher.encrypting(out, password, SecureRandom(), fastIterations).use { it.write(plain) }
        return out.toByteArray()
    }

    private fun read(bytes: ByteArray, password: String? = null) = BackupFile.read(bytes.inputStream(), password, ::stage)

    private fun inspect(bytes: ByteArray, password: String? = null) = BackupFile.inspect(bytes.inputStream(), password)

    private fun fixture(name: String) = javaClass.classLoader!!.getResourceAsStream("fixtures/backup/$name")!!.readBytes()

    @Test
    fun plainIsReadableJsonInKeyOrder() {
        val json = String(backup(), Charsets.UTF_8)
        val keys = ArrayList<String>()
        JsonReader.of(Buffer().writeUtf8(json)).use { r ->
            r.beginObject()
            while (r.hasNext()) {
                keys += r.nextName()
                r.skipValue()
            }
            r.endObject()
        }
        assertEquals(listOf("format", "version", "createdAt", "tvName", "bundle"), keys)
        assertTrue(json, json.startsWith("{\"format\":\"loophole-backup\",\"version\":1,\"createdAt\":\"$createdText\","))
        assertTrue(json.contains("\"tvName\":\"$tvName\",\"bundle\":{\"version\":3,"))
    }

    @Test
    fun encryptedHidesEverything() {
        val bytes = backup(password = password)
        assertTrue(BackupCipher.isEncrypted(bytes))
        assertEquals("LOOPHOLE", String(bytes, 0, 8, Charsets.US_ASCII))
        val text = String(bytes, Charsets.ISO_8859_1)
        for (hidden in listOf(tvName, "http://m3u.example.test", "xtreamPass", createdText, "loophole-backup")) {
            assertFalse(hidden, text.contains(hidden))
        }
    }

    @Test
    fun roundTripPlainAndEncrypted() {
        val bundle = sampleBundle()
        assertTrue(bundle.playlists.any { it.file != null })
        for (pw in listOf(null, password)) {
            val result = read(backup(bundle, pw), pw)
            result as BackupRead.Contents
            assertEquals(BackupInfo(Instant.parse(createdText), tvName, encrypted = pw != null), result.info)
            assertEquals(bundle, result.bundle)
        }
        // A password given for a plain file is ignored.
        val plain = read(backup(bundle), password) as BackupRead.Contents
        assertEquals(bundle, plain.bundle)
        assertFalse(plain.info.encrypted)
    }

    @Test
    fun inspectReturnsInfoWithoutStaging() {
        for (pw in listOf(null, password)) {
            val result = inspect(backup(password = pw), pw)
            assertEquals(BackupRead.Info(BackupInfo(Instant.parse(createdText), tvName, encrypted = pw != null)), result)
        }
        assertEquals(0, staged)
        assertEquals(emptyList<File>(), stagedFiles())
    }

    @Test
    fun encryptedWithoutPasswordNeedsPassword() {
        val bytes = backup(password = password)
        assertEquals(BackupRead.NeedsPassword, inspect(bytes, null))
        assertEquals(BackupRead.NeedsPassword, read(bytes, null))
        assertEquals(0, staged)
    }

    @Test
    fun wrongPassword() {
        val bytes = backup(password = password)
        assertEquals(BackupRead.WrongPassword, inspect(bytes, "not-the-password"))
        assertEquals(BackupRead.WrongPassword, read(bytes, "not-the-password"))
        assertEquals(0, staged)
    }

    @Test
    fun newerFormatVersionIsNewer() {
        val json = String(backup(), Charsets.UTF_8)
        val newer = json.replace("\"version\":1,\"createdAt\"", "\"version\":2,\"createdAt\"").toByteArray()
        assertEquals(BackupRead.Newer, inspect(newer))
        assertEquals(BackupRead.Newer, read(newer))
        assertEquals(BackupRead.Newer, read(encrypt(newer), password))
        val older = json.replace("\"version\":1,\"createdAt\"", "\"version\":0,\"createdAt\"").toByteArray()
        assertEquals(BackupRead.NotBackup, read(older))
        assertEquals(0, staged)
    }

    @Test
    fun newerBundleVersionIsNewer() {
        val json = String(backup(), Charsets.UTF_8)
        val newer = json.replace("\"bundle\":{\"version\":3,", "\"bundle\":{\"version\":4,").toByteArray()
        assertEquals(BackupRead.Newer, read(newer))
        assertEquals(BackupRead.Newer, read(encrypt(newer), password))
        assertEquals(BackupRead.Newer, inspect(newer))
        assertEquals(BackupRead.Newer, inspect(encrypt(newer), password))
        // Turned away on the version, before any file is staged.
        assertEquals(0, staged)
    }

    @Test
    fun bundleVersion1IsNotABackup() {
        val json = String(backup(), Charsets.UTF_8)
        val older = json.replace("\"bundle\":{\"version\":3,", "\"bundle\":{\"version\":1,").toByteArray()
        assertEquals(BackupRead.NotBackup, read(older))
        assertEquals(BackupRead.NotBackup, inspect(older))
        assertEquals(0, staged)
    }

    @Test
    fun aVersionAboveThreeReadsAsNewer() {
        val json = String(backup(), Charsets.UTF_8)
        val newer = json.replace("\"bundle\":{\"version\":3,", "\"bundle\":{\"version\":4,").toByteArray()
        assertEquals(BackupRead.Newer, read(newer))
        assertEquals(BackupRead.Newer, inspect(newer))
    }

    @Test
    fun aVersionBelowTwoReadsAsNotABackup() {
        val json = String(backup(), Charsets.UTF_8)
        val older = json.replace("\"bundle\":{\"version\":3,", "\"bundle\":{\"version\":1,").toByteArray()
        assertEquals(BackupRead.NotBackup, read(older))
        assertEquals(BackupRead.NotBackup, inspect(older))
    }

    @Test
    fun aVersion2BundleInsideABackupStillReads() {
        val json = String(backup(), Charsets.UTF_8)
        val v2 = json.replace("\"bundle\":{\"version\":3,", "\"bundle\":{\"version\":2,")
            .replace(",\"profile\":\"main\"", "").replace(",\"profiles\":[]", "").toByteArray()
        assertTrue(read(v2) is BackupRead.Contents)
        assertTrue(inspect(v2) is BackupRead.Info)
    }

    @Test
    fun aVersion3BackupCarriesTheProfilesAndTheirFavourites() {
        val bundle = sampleBundle().copy(
            profiles = listOf(SetupProfile("main", null, 0, false), SetupProfile("0123456789abcdef", "Ann", 2, true)),
            favourites = listOf(SetupFavourite(1, "42", 1_000, "0123456789abcdef"), SetupFavourite(0, "k", 2_000, "main")),
        )
        assertEquals(bundle, (read(backup(bundle)) as BackupRead.Contents).bundle)
    }

    @Test
    fun inspectChecksTheBundleVersionWhenTheInfoFollowsIt() {
        val json = String(backup(), Charsets.UTF_8)
        val head = "{\"format\":\"loophole-backup\",\"version\":1,"
        val info = "\"createdAt\":\"$createdText\",\"tvName\":\"$tvName\""
        val bundleJson = json.substringAfter("\"bundle\":").removeSuffix("}")
        val bundleFirst = "$head\"bundle\":$bundleJson,$info}"
        val expected = BackupInfo(Instant.parse(createdText), tvName, encrypted = false)
        assertEquals(BackupRead.Info(expected), inspect(bundleFirst.toByteArray()))
        assertEquals(sampleBundle(), (read(bundleFirst.toByteArray()) as BackupRead.Contents).bundle)
        val newer = bundleFirst.replace("\"bundle\":{\"version\":3,", "\"bundle\":{\"version\":4,")
        assertEquals(BackupRead.Newer, inspect(newer.toByteArray()))
        val noVersion = "$head\"bundle\":{\"fromName\":\"x\"},$info}"
        assertEquals(BackupRead.NotBackup, inspect(noVersion.toByteArray()))
    }

    @Test
    fun craftedIterationCountIsRefusedWithoutDerivingAKey() {
        val bytes = backup(password = password).also { java.nio.ByteBuffer.wrap(it).putInt(10, 1_000_001) }
        val started = System.nanoTime()
        assertEquals(BackupRead.NotBackup, inspect(bytes, password))
        assertEquals(BackupRead.NotBackup, read(bytes, password))
        // A 1,000,001-round derivation alone takes far longer than this on a JVM.
        assertTrue((System.nanoTime() - started) < 300_000_000L)
    }

    @Test
    fun longInfoValuesAreRefused() {
        val json = String(backup(), Charsets.UTF_8)
        val okName = "n".repeat(256)
        val withName = { name: String -> json.replace("\"tvName\":\"$tvName\"", "\"tvName\":\"$name\"").toByteArray() }
        assertEquals(okName, (inspect(withName(okName)) as BackupRead.Info).info.tvName)
        // Escapes count as the characters they stand for.
        val escaped = "\\u00e9".repeat(256)
        assertEquals("\u00e9".repeat(256), (inspect(withName(escaped)) as BackupRead.Info).info.tvName)
        for (name in listOf("n".repeat(257), "\\u00e9".repeat(257), "n".repeat(4 * 1024 * 1024))) {
            assertEquals(BackupRead.NotBackup, inspect(withName(name)))
            assertEquals(BackupRead.NotBackup, read(withName(name)))
        }
        val longDate = json.replace(createdText, "2026-11-27T10:15:30" + "0".repeat(300) + "Z").toByteArray()
        assertEquals(BackupRead.NotBackup, inspect(longDate))
        assertEquals(BackupRead.NotBackup, read(longDate))
        assertEquals(emptyList<File>(), stagedFiles())
    }

    @Test
    fun aFailingSourceOrDiskIsFailedNotGarbage() {
        val big = SetupFile(Random(5).nextBytes(2 * 1024 * 1024))
        val bundle = sampleBundle().let { b ->
            b.copy(playlists = b.playlists + SetupPlaylist(name = "Big", type = PlaylistType.M3U_FILE, file = big))
        }
        for (pw in listOf(null, password)) {
            val bytes = backup(bundle, pw)
            // The source fails part-way through the big file.
            assertEquals(BackupRead.Failed, BackupFile.read(FailingInput(bytes, bytes.size / 2), pw, ::stage))
            assertTrue(staged > 0)
            assertEquals(emptyList<File>(), stagedFiles())
            // ...or before the info is read.
            assertEquals(BackupRead.Failed, BackupFile.inspect(FailingInput(bytes, 30), pw))
            // A file that simply ends early is damaged, not failed.
            assertEquals(BackupRead.NotBackup, read(bytes.copyOf(bytes.size / 2), pw))
            assertEquals(emptyList<File>(), stagedFiles())
        }
        // No temp file could be made, or the disk filled up while staging.
        val bytes = backup(bundle)
        assertEquals(BackupRead.Failed, BackupFile.read(bytes.inputStream(), null) { null })
        val full = BackupFile.read(bytes.inputStream(), null) {
            staged++
            val f = File.createTempFile(".tmp-", null, stageDir)
            f to object : OutputStream() {
                private var written = 0
                override fun write(b: Int) {
                    if (++written > 1024 * 1024) throw IOException("No space left on device")
                }
            }
        }
        assertEquals(BackupRead.Failed, full)
        assertEquals(emptyList<File>(), stagedFiles())
    }

    /** Gives [bytes] up to [failAt], then fails as a pulled drive does. */
    private class FailingInput(bytes: ByteArray, private val failAt: Int) : InputStream() {
        private val inner = bytes.inputStream()
        private var given = 0

        override fun read(): Int {
            if (given >= failAt) throw IOException("I/O error")
            given++
            return inner.read()
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (given >= failAt) throw IOException("I/O error")
            val n = inner.read(b, off, minOf(len, failAt - given))
            if (n > 0) given += n
            return n
        }
    }

    @Test
    fun garbageIsNotABackup() {
        val random = Random(7).nextBytes(4096).also { it[0] = 1 }
        val garbage = listOf(
            ByteArray(0),
            random,
            "#EXTM3U\n#EXTINF:-1,One\nhttp://example.invalid/1.ts\n".toByteArray(),
            "{\"format\":\"something-else\",\"version\":1,\"createdAt\":\"$createdText\",\"tvName\":\"x\",\"bundle\":{}}".toByteArray(),
            // The format must come first, then the version.
            "{\"version\":1,\"format\":\"loophole-backup\"}".toByteArray(),
            "{\"format\":\"loophole-backup\",\"tvName\":\"x\",\"version\":1}".toByteArray(),
            "{\"format\":\"loophole-backup\",\"version\":\"1\"}".toByteArray(),
            "{}".toByteArray(),
            "   ".toByteArray(),
            "LOOPHOL".toByteArray(),
        )
        for (bytes in garbage) {
            assertEquals(String(bytes, Charsets.ISO_8859_1), BackupRead.NotBackup, read(bytes, password))
            assertEquals(BackupRead.NotBackup, inspect(bytes, password))
        }
        // Valid envelope, but something after it.
        val trailing = backup() + "{}".toByteArray()
        assertEquals(BackupRead.NotBackup, read(trailing))
        assertEquals(emptyList<File>(), stagedFiles())
    }

    @Test
    fun leadingWhitespaceIsAccepted() {
        val bytes = " \n\t".toByteArray() + backup()
        assertTrue(read(bytes) is BackupRead.Contents)
    }

    @Test
    fun truncatedBackupChangesNothing() {
        val big = SetupFile(Random(3).nextBytes(3 * 1024 * 1024))
        val bundle = sampleBundle().let { b ->
            b.copy(playlists = b.playlists + SetupPlaylist(name = "Big", type = PlaylistType.M3U_FILE, file = big))
        }
        val bytes = backup(bundle, password)
        val sealed = BackupCipher.CHUNK_BYTES + 16
        val chunks = (bytes.size - 46 + sealed - 1) / sealed
        assertTrue(chunks >= 4)
        val cut = bytes.copyOf(46 + (chunks - 1) * sealed)
        assertEquals(BackupRead.NotBackup, read(cut, password))
        assertTrue(staged > 0)
        assertEquals(emptyList<File>(), stagedFiles())
        // The whole file still reads.
        assertEquals(bundle, (read(bytes, password) as BackupRead.Contents).bundle)
    }

    @Test
    fun bundle2FixtureStillReads() {
        val result = read(fixture("bundle2.loophole")) as BackupRead.Contents
        assertEquals(BackupInfo(Instant.parse("2026-11-27T10:15:30Z"), "Fixture TV", encrypted = false), result.info)
        val b = result.bundle
        assertEquals(2, b.playlists.size)
        val (list, xtream) = b.playlists
        assertEquals(PlaylistType.M3U, list.type)
        assertEquals("http://example.invalid/list.m3u", list.url)
        assertEquals(PlaylistType.XTREAM, xtream.type)
        assertEquals("http://example.invalid", xtream.xtreamServer)
        assertEquals("fake-user", xtream.xtreamUser)
        assertEquals("fake-pass", xtream.xtreamPass)
        assertTrue(list.groupEdits.single().locked)
        assertEquals(1, b.favourites.size)
        assertEquals(0, b.favourites.single().playlist)
        assertTrue(b.settings.parental.pinHash != null && b.settings.parental.pinSalt != null)
        assertEquals(0, staged)
    }

    @Test
    fun encryptedFixtureStillOpens() {
        val plain = read(fixture("bundle2.loophole")) as BackupRead.Contents
        val encrypted = fixture("bundle2-encrypted.loophole")
        assertTrue(BackupCipher.isEncrypted(encrypted))
        val result = read(encrypted, password) as BackupRead.Contents
        assertEquals(plain.bundle, result.bundle)
        assertEquals(plain.info.copy(encrypted = true), result.info)
    }
}
