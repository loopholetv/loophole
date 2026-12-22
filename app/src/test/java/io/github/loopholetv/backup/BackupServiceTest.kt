package io.github.loopholetv.backup

import android.content.Context
import android.system.ErrnoException
import android.system.OsConstants
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.emptyPreferences
import androidx.test.core.app.ApplicationProvider
import io.github.loopholetv.data.db.ChannelRef
import io.github.loopholetv.data.db.PlaylistEntity
import io.github.loopholetv.data.db.PlaylistType
import io.github.loopholetv.data.db.inMemoryDb
import io.github.loopholetv.data.parental.LockState
import io.github.loopholetv.data.parental.ParentalLock
import io.github.loopholetv.data.parental.clearedForTv
import io.github.loopholetv.data.repo.ChannelEdits
import io.github.loopholetv.data.repo.ChannelOverlay
import io.github.loopholetv.data.repo.LocalM3uOpener
import io.github.loopholetv.data.settings.SettingsStore
import io.github.loopholetv.setup.SetupExportResult
import io.github.loopholetv.setup.SetupExporter
import io.github.loopholetv.setup.SetupImporter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import io.github.loopholetv.setup.SetupImportResult
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.OutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger
import io.github.loopholetv.R
import io.github.loopholetv.i18n.EnglishTexts
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.i18n.resolve

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class BackupServiceTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val tvs = ArrayList<Tv>()
    private val now = Instant.parse("2026-11-27T10:15:30Z")
    private val password = "correct horse"

    @After fun tearDown() {
        tvs.forEach { it.db.close() }
        scope.cancel()
    }

    /** One TV: its own database, settings, playlist files and PIN, wired as in the app. */
    private inner class Tv(val id: String, val name: String = "Den TV", maxFileBytes: Int = 8 * 1024 * 1024) {
        val db = inMemoryDb()
        val settings = SettingsStore(
            PreferenceDataStoreFactory.create(
                corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
                scope = scope,
            ) { File(tmp.root, "$id/settings.preferences_pb") },
        )
        val sources = File(tmp.root, "$id/sources")
        val files = LocalM3uOpener(ApplicationProvider.getApplicationContext<Context>().contentResolver, sources)
        val overlay = ChannelOverlay(db)
        val edits = ChannelEdits(db, overlay)
        val lock = ParentalLock(settings, edits, overlay, scope) { System.currentTimeMillis() }
        val exporter = SetupExporter(db, settings, files, maxFileBytes = maxFileBytes)
        val importer = SetupImporter(db, settings, files, startLocked = lock::startLocked, lockForImport = lock::lockForImport)
        val afterImports = AtomicInteger()
        val created = ArrayList<BackupDestination>()
        val discarded = AtomicInteger()

        init {
            tvs += this
        }

        fun service(
            create: (BackupTarget, LocalDate) -> BackupDestination = { _, _ -> memory() },
            export: suspend (String) -> SetupExportResult = exporter::export,
            clock: () -> Instant = { now },
            zone: ZoneId = ZoneId.of("UTC"),
        ) = BackupService(
            export = export,
            import = importer::import,
            afterImport = { afterImports.incrementAndGet() },
            create = create,
            tvName = { name },
            stage = files::newTemp,
            scope = scope,
            clock = clock,
            zone = { zone },
        )

        /** Written to memory; the bytes are in [out]. */
        val out = ByteArrayOutputStream()

        fun memory() = BackupDestination("mem.loophole", out, commit = {}, discard = { discarded.incrementAndGet() })

        fun temps(): List<File> = sources.listFiles().orEmpty().filter { it.name.startsWith(".tmp-") }

        fun addPlaylist(name: String, type: PlaylistType = PlaylistType.M3U, url: String? = "http://$name.example.test/list.m3u") =
            runBlocking {
                db.playlistDao().insert(
                    PlaylistEntity(
                        name = name, type = type, url = url, xtreamServer = null, xtreamUser = null, xtreamPass = null,
                        epgUrlsFromSource = "", manualEpgUrl = null, lastRefreshedAt = null, lastError = null,
                    ),
                )
            }

        /** A proof that this TV's PIN is cleared: the TV is unlocked first when it has one. */
        fun cleared() = lock.clearedForTv() ?: runBlocking { lock.unlock(); lock.clearedForTv()!! }

        fun playlistNames() = runBlocking { db.setupDao().playlists().map { it.name } }

        fun localFile(name: String, size: Int): Long {
            val f = File(tmp.root, "media/$id/$name").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(size) { 'a'.code.toByte() }) }
            return addPlaylist(name, PlaylistType.M3U_FILE, f.absolutePath)
        }
    }

    /** A TV with a playlist of each kind that matters, edits, locks, a favourite, a PIN and a copied setting. */
    private fun sourceTv(): Tv = Tv("src").also { tv ->
        val m3u = tv.addPlaylist("Main")
        val xtream = tv.addPlaylist("Xtream", PlaylistType.XTREAM, null).also { id ->
            runBlocking {
                tv.db.playlistDao().update(
                    tv.db.playlistDao().byId(id)!!.copy(xtreamServer = "http://xt.example.test", xtreamUser = "zeta-user", xtreamPass = "omega-pass"),
                )
            }
        }
        runBlocking {
            tv.edits.setLocked(ChannelRef(m3u, "ch1"), true)
            tv.edits.setGroupLocked(m3u, "News", true)
            tv.db.favouriteDao().add("main", ChannelRef(xtream, "7"), Instant.ofEpochMilli(10))
            tv.lock.setPin("4321")
            tv.settings.update { it.copy(userAgent = "Source/1", playlistUpdateHours = 6, openOnBoot = false, castTvName = "Source name") }
        }
    }

    private data class Copied(
        val playlists: List<String>,
        val lockedChannels: List<String>,
        val lockedGroups: List<String>,
        val favourites: List<String>,
        val pinHash: String?,
        val userAgent: String?,
        val updateHours: Int,
    )

    private fun copied(tv: Tv): Copied = runBlocking {
        val dao = tv.db.setupDao()
        val s = tv.settings.current()
        Copied(
            playlists = dao.playlists().map { "${it.name}|${it.type}|${it.url}|${it.xtreamUser}|${it.xtreamPass}" },
            lockedChannels = dao.channelPrefs().filter { it.locked }.map { it.channelKey },
            lockedGroups = dao.groupPrefs().filter { it.locked }.map { it.groupTitle },
            favourites = dao.favourites().map { it.channelKey },
            pinHash = s.parental.pinHash,
            userAgent = s.userAgent,
            updateHours = s.playlistUpdateHours,
        )
    }

    private fun backupThenRestore(password: String?) {
        val source = sourceTv()
        val target = Tv("dst")
        target.addPlaylist("Old")

        val saved = runBlocking { source.service().write(BackupTarget.Folder(tmp.root), password, source.cleared()) }
        assertEquals(BackupSaved.Saved(UiText.Res(R.string.files_loophole_folder), 0), saved)
        val bytes = source.out.toByteArray()
        assertEquals(password != null, BackupCipher.isEncrypted(bytes))

        val service = target.service()
        val read = runBlocking { service.read({ bytes.inputStream() }, password) }
        val contents = read as BackupRead.Contents
        assertEquals(password != null, contents.info.encrypted)
        assertEquals(BackupRestored.Restored(0), runBlocking { service.restore(contents, target.cleared()) })
        assertEquals(copied(source), copied(target))
        StatefulWait.eventually { target.afterImports.get() == 1 }
        Thread.sleep(100)
        assertEquals(1, target.afterImports.get())
    }

    @Test fun backupThenRestoreReplacesSetup() = backupThenRestore(null)

    @Test fun backupThenRestoreWithAPassword() = backupThenRestore(password)

    @Test fun restoreKeepsPerTvSettings() {
        val source = sourceTv()
        val target = Tv("dst")
        runBlocking {
            target.settings.update {
                it.copy(openOnBoot = true, openOnWake = true, castTvName = "Den", castAllowJoin = false, usbTreeUri = "content://usb/tree")
            }
            source.service().write(BackupTarget.Folder(tmp.root), null, source.cleared())
            val service = target.service()
            service.restore(service.read({ source.out.toByteArray().inputStream() }, null) as BackupRead.Contents, target.cleared())
            val s = target.settings.current()
            assertTrue(s.openOnBoot)
            assertTrue(s.openOnWake)
            assertEquals("Den", s.castTvName)
            assertFalse(s.castAllowJoin)
            assertEquals("content://usb/tree", s.usbTreeUri)
            assertEquals("Source/1", s.userAgent)
        }
    }

    @Test fun restoreStartsLocked() {
        val source = sourceTv()
        val target = Tv("dst")
        runBlocking {
            target.lock.setPin("1111")
            target.lock.unlock()
            assertTrue(target.lock.state.value is LockState.Unlocked)
            source.service().write(BackupTarget.Folder(tmp.root), null, source.cleared())
            val service = target.service()
            service.restore(service.read({ source.out.toByteArray().inputStream() }, null) as BackupRead.Contents, target.cleared())
            assertEquals(LockState.Locked, target.lock.state.value)
            assertFalse(target.db.lockDao().unlocked().first())
        }
    }

    /** Fails with a full disk once more than [limit] bytes would have been written. */
    private class FullDisk(private val to: OutputStream, private val limit: Int) : OutputStream() {
        private var written = 0

        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            val room = limit - written
            if (len > room) {
                if (room > 0) to.write(b, off, room)
                written = limit
                throw IOException(ErrnoException("write", OsConstants.ENOSPC))
            }
            to.write(b, off, len)
            written += len
        }

        override fun flush() = to.flush()
        override fun close() = to.close()
    }

    @Test fun failedWriteRemovesPartialFile() {
        val source = sourceTv()
        source.localFile("big.m3u", 5 * 1024)
        val dir = tmp.newFolder("target")
        val real = BackupTargets(ApplicationProvider.getApplicationContext(), 28)
        val service = source.service(create = { t, d ->
            val dest = real.create(t, d)
            BackupDestination(dest.name, FullDisk(dest.stream, 1024), dest.commit, { source.discarded.incrementAndGet(); dest.discard() })
        })
        val result = runBlocking { service.write(BackupTarget.Folder(dir), null, source.cleared()) }
        assertEquals(BackupSaved.Failed(UiText.Res(R.string.backup_no_space)), result)
        assertEquals(1, source.discarded.get())
        assertEquals(emptyList<String>(), dir.list().orEmpty().toList())
        assertEquals(emptyList<File>(), source.temps())
    }

    @Test fun aSuccessfulWriteLeavesNoStagedPlaylistTemp() {
        val source = sourceTv()
        source.localFile("small.m3u", 200)
        val result = runBlocking { source.service().write(BackupTarget.Folder(tmp.root), null, source.cleared()) }
        assertEquals(BackupSaved.Saved(UiText.Res(R.string.files_loophole_folder), 0), result)
        assertEquals(emptyList<File>(), source.temps())
    }

    @Test fun skippedFilesCounted() {
        val source = Tv("src", maxFileBytes = 100)
        source.localFile("big.m3u", 500)
        val result = runBlocking { source.service().write(BackupTarget.Folder(tmp.root), null, source.cleared()) }
        assertEquals(BackupSaved.Saved(UiText.Res(R.string.files_loophole_folder), 1), result)
        assertEquals(
            "Backup saved to Loophole folder. 1 playlist file was too large to include.",
            backupSavedText(UiText.Res(R.string.files_loophole_folder), 1).resolve(EnglishTexts),
        )
    }

    @Test fun fileNameUsesTheTvsDay() {
        val source = sourceTv()
        val dir = tmp.newFolder("target")
        val real = BackupTargets(ApplicationProvider.getApplicationContext(), 28)
        val auckland = ZoneId.of("Pacific/Auckland")
        val clock = { Instant.parse("2026-11-27T23:30:00Z") }
        val service = source.service(create = real::create, clock = clock, zone = auckland)
        runBlocking { service.write(BackupTarget.Folder(dir), null, source.cleared()) }
        assertEquals(listOf("loophole-backup-2026-11-28.loophole"), dir.list().orEmpty().toList())
        assertEquals("loophole-backup-2026-11-28.loophole", service.todayFileName())
    }

    @Test fun bundle2FixtureRestores() {
        val target = Tv("dst")
        val service = target.service()
        val fixture = javaClass.classLoader!!.getResourceAsStream("fixtures/backup/bundle2.loophole")!!.readBytes()
        val contents = runBlocking { service.read({ fixture.inputStream() }, null) } as BackupRead.Contents
        assertEquals(BackupRestored.Restored(0), runBlocking { service.restore(contents, target.cleared()) })
        runBlocking {
            val dao = target.db.setupDao()
            assertEquals(2, dao.playlists().size)
            assertTrue(dao.groupPrefs().any { it.locked })
            assertEquals(1, dao.favourites().size)
            assertTrue(target.lock.hasPin())
            assertEquals(LockState.Locked, target.lock.state.value)
        }
    }

    @Test fun noSecretsInReasonsOrNames() {
        val source = sourceTv()
        val leaky = "http://zeta-user:omega-pass@host.example.test/list.m3u?password=omega-pass"
        val failing = source.service(export = { throw IllegalStateException(leaky) })
        val folder = BackupTarget.Folder(tmp.root)
        assertEquals(BackupSaved.Failed(null), runBlocking { failing.write(folder, null, source.cleared()) })

        val usb = BackupTarget.UsbTree(android.net.Uri.parse("content://usb/tree"), UiText.Raw("Drive"))
        assertEquals("The USB drive was removed.", saveFailureReason(FileNotFoundException(leaky), usb)?.resolve(EnglishTexts))
        assertNull(saveFailureReason(FileNotFoundException(leaky), folder))
        assertNull(saveFailureReason(IOException(leaky), folder))

        val dir = tmp.newFolder("target")
        val real = BackupTargets(ApplicationProvider.getApplicationContext(), 28)
        runBlocking { source.service(create = real::create).write(BackupTarget.Folder(dir), null, source.cleared()) }
        val name = dir.list().orEmpty().single().lowercase()
        for (secret in listOf("den", "tv", "zeta-user", "omega-pass", "main", "xtream", "example")) {
            assertFalse("the file name holds $secret", name.contains(secret))
        }
    }

    @Test fun reasonsComeFromTheTypeAndErrnoOnly() {
        val folder = BackupTarget.Folder(tmp.root)
        val usb = BackupTarget.UsbTree(android.net.Uri.parse("content://usb/tree"), UiText.Raw("Drive"))
        fun io(errno: Int) = IOException(ErrnoException("write", errno))
        assertEquals("There's no space left.", saveFailureReason(io(OsConstants.ENOSPC), folder)?.resolve(EnglishTexts))
        assertEquals("There's no space left.", saveFailureReason(io(OsConstants.ENOSPC), usb)?.resolve(EnglishTexts))
        for (code in listOf(OsConstants.ENODEV, OsConstants.ENOENT, OsConstants.EIO)) {
            assertEquals("The USB drive was removed.", saveFailureReason(io(code), usb)?.resolve(EnglishTexts))
        }
        assertEquals("Loophole can't write here.", saveFailureReason(SecurityException("x"), folder)?.resolve(EnglishTexts))
        assertEquals("Loophole can't write here.", saveFailureReason(io(OsConstants.EACCES), usb)?.resolve(EnglishTexts))
        assertEquals("Loophole can't write here.", saveFailureReason(io(OsConstants.EROFS), folder)?.resolve(EnglishTexts))
        assertNull(saveFailureReason(io(OsConstants.EIO), folder))
    }

    @Test fun phoneRestoreAnnounces() {
        val source = sourceTv()
        val target = Tv("dst")
        runBlocking {
            source.service().write(BackupTarget.Folder(tmp.root), null, source.cleared())
            val service = target.service()
            val contents = service.read({ source.out.toByteArray().inputStream() }, null) as BackupRead.Contents
            val heard = async(start = CoroutineStart.UNDISPATCHED) { service.messages.first() }
            service.restore(contents, target.cleared(), fromPhone = true)
            assertEquals("Backup restored from your phone", withTimeout(5_000) { heard.await() }.resolve(EnglishTexts))
        }
    }

    @Test fun aCallerThatIsCancelledMidRestoreStillGetsTheRefresh() {
        val tv = Tv("cancel")
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        val refreshed = AtomicInteger()
        val refreshDone = kotlinx.coroutines.CompletableDeferred<Unit>()
        val service = BackupService(
            export = tv.exporter::export,
            import = { started.complete(Unit); release.await(); SetupImportResult.Ok(skippedFiles = 0) },
            afterImport = { refreshed.incrementAndGet(); refreshDone.complete(Unit) },
            create = { _, _ -> tv.memory() },
            tvName = { tv.name },
            stage = tv.files::newTemp,
            scope = scope,
        )
        val contents = BackupRead.Contents(
            BackupInfo(now, "Den TV", encrypted = false),
            io.github.loopholetv.setup.sampleBundle(),
        )
        val cleared = tv.cleared()
        runBlocking {
            val caller = launch(Dispatchers.IO) { service.restore(contents, cleared) }
            withTimeout(5_000) { started.await() }
            caller.cancel()
            release.complete(Unit)
            withTimeout(5_000) { refreshDone.await() }
            caller.join()
        }
        assertEquals(1, refreshed.get())
    }

    @Test fun aSourceThatCantBeOpenedFails() {
        val service = Tv("dst").service()
        runBlocking {
            assertEquals(BackupRead.Failed, service.inspect({ throw IOException("gone") }, null))
            assertEquals(BackupRead.Failed, service.read({ throw SecurityException("no grant") }, null))
        }
    }

    @Test fun writeToStreamsABackupAndCountsSkippedFiles() {
        val source = Tv("src", maxFileBytes = 100)
        source.localFile("big.m3u", 500)
        val out = ByteArrayOutputStream()
        assertEquals(1, runBlocking { source.service().writeTo(out, null, source.cleared()) })
        val read = runBlocking { source.service().inspect({ out.toByteArray().inputStream() }, null) }
        assertEquals(BackupRead.Info(BackupInfo(now, "Den TV", encrypted = false)), read)
    }

    @Test fun textsMatchTheCopy() {
        assertEquals("Backup saved to Download", backupSavedText(UiText.Raw("Download"), 0).resolve(EnglishTexts))
        assertEquals("Backup saved to Download. 3 playlist files were too large to include.", backupSavedText(UiText.Raw("Download"), 3).resolve(EnglishTexts))
        assertEquals("Couldn't save the backup", saveFailedText(null).resolve(EnglishTexts))
        assertEquals("Couldn't save the backup. There's no space left.", saveFailedText(UiText.Res(R.string.backup_no_space)).resolve(EnglishTexts))
        assertEquals("Backup restored", backupRestoredText(0).resolve(EnglishTexts))
        assertEquals("Backup restored. 1 playlist file wasn't in the backup.", backupRestoredText(1).resolve(EnglishTexts))
        assertEquals("Backup restored. 2 playlist files weren't in the backup.", backupRestoredText(2).resolve(EnglishTexts))
        assertEquals("Backup restored from your phone. 2 playlist files weren't in the backup.", backupRestoredText(2, fromPhone = true).resolve(EnglishTexts))
        assertEquals(
            "It replaces this TV's playlists, channel edits, favourites and settings. Backup from 28 Nov 2026 on Den TV.",
            restoreConfirmBody(BackupInfo(Instant.parse("2026-11-27T23:30:00Z"), "Den TV", false), ZoneId.of("Pacific/Auckland")).resolve(EnglishTexts),
        )
        assertEquals("This isn't a Loophole backup", backupProblemText(BackupRead.NotBackup)?.resolve(EnglishTexts))
        assertEquals("This backup is from a newer version of Loophole. Update this TV first.", backupProblemText(BackupRead.Newer)?.resolve(EnglishTexts))
        assertEquals("Wrong password", backupProblemText(BackupRead.WrongPassword)?.resolve(EnglishTexts))
        assertEquals("Couldn't restore the backup", backupProblemText(BackupRead.Failed)?.resolve(EnglishTexts))
        assertNull(backupProblemText(BackupRead.NeedsPassword)?.resolve(EnglishTexts))
        assertEquals("Use at least 6 characters", passwordProblem("12345")?.resolve(EnglishTexts))
        assertNull(passwordProblem("123456"))
        // Six code points, though twelve UTF-16 units.
        assertNull(passwordProblem("😀".repeat(6)))
    }

    @Test fun aLockedTvWithAPinCantGetAProof() {
        val tv = sourceTv()
        assertTrue(tv.lock.clearedForTv() != null)
        runBlocking { tv.lock.relock() }
        assertEquals(LockState.Locked, tv.lock.state.value)
        assertNull(tv.lock.clearedForTv())
        runBlocking { tv.lock.unlock() }
        assertTrue(tv.lock.clearedForTv() != null)
        val empty = Tv("empty")
        runBlocking { empty.lock.startLocked() }
        assertTrue(empty.lock.clearedForTv() != null)
    }

    @Test fun aFailedSyncFailsTheSaveAndRemovesTheFile() {
        val source = sourceTv()
        val dir = tmp.newFolder("target")
        val real = BackupTargets(ApplicationProvider.getApplicationContext(), 28, sync = { throw IOException(ErrnoException("fsync", OsConstants.EIO)) })
        val result = runBlocking { source.service(create = real::create).write(BackupTarget.Folder(dir), null, source.cleared()) }
        assertEquals(BackupSaved.Failed(null), result)
        assertEquals(emptyList<String>(), dir.list().orEmpty().toList())
    }

    @Test fun aGoneDriveGivesItsReason() {
        val source = sourceTv()
        val real = BackupTargets(ApplicationProvider.getApplicationContext(), 28)
        val usb = BackupTarget.UsbTree(android.net.Uri.parse("content://com.android.externalstorage.documents/tree/1234-ABCD%3A"), UiText.Raw("Drive"))
        assertEquals(
            BackupSaved.Failed(UiText.Res(R.string.backup_usb_removed)),
            runBlocking { source.service(create = real::create).write(usb, null, source.cleared()) },
        )
    }

    @Test fun passwordsOver128AreRefused() {
        assertNull(passwordProblem("a".repeat(128)))
        assertEquals("Use at most 128 characters", passwordProblem("a".repeat(129))?.resolve(EnglishTexts))
        assertNull(passwordProblem("\uD83D\uDE00".repeat(128)))
    }

    private object StatefulWait {
        fun eventually(timeoutMs: Long = 10_000, check: () -> Boolean) {
            val deadline = System.nanoTime() + timeoutMs * 1_000_000
            while (!check()) {
                if (System.nanoTime() > deadline) throw AssertionError("timed out")
                Thread.sleep(20)
            }
        }
    }
}
