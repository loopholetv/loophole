package io.github.loopholetv.ui.backup

import io.github.loopholetv.backup.BackupInfo
import io.github.loopholetv.backup.BackupRead
import io.github.loopholetv.backup.BackupRestored
import io.github.loopholetv.backup.BackupSource
import io.github.loopholetv.setup.sampleBundle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class RestoreBackupFlowTest {
    private val source = BackupSource { java.io.ByteArrayInputStream(ByteArray(0)) }
    private val info = BackupInfo(Instant.parse("2026-11-27T10:15:30Z"), "Living room", encrypted = false)
    private var inspectResult: (String?) -> BackupRead = { BackupRead.Info(info) }
    private var readResult: BackupRead = BackupRead.Contents(info, sampleBundle())
    private var restoreResult: BackupRestored = BackupRestored.Restored(0)
    private var pinOk = true
    private val log = mutableListOf<String>()

    private fun flow() = RestoreBackupFlow(
        inspect = { _, pw -> log += "inspect"; inspectResult(pw) },
        read = { _, _ -> log += "read"; readResult },
        restore = { log += "restore"; restoreResult },
        askPin = { log += "pin"; pinOk },
        zone = { ZoneId.of("Europe/London") },
        scope = CoroutineScope(Dispatchers.Unconfined),
        locale = java.util.Locale.ENGLISH,
    )

    private fun done(f: RestoreBackupFlow) = f.step.value as RestoreStep.Done

    @Test fun notABackupMessage() {
        inspectResult = { BackupRead.NotBackup }
        val f = flow()
        f.picked(source)
        assertEquals(RestoreStep.Done("This isn't a Loophole backup", false), f.step.value)
    }

    @Test fun newerVersionMessage() {
        inspectResult = { BackupRead.Newer }
        val f = flow()
        f.picked(source)
        assertEquals("This backup is from a newer version of Loophole. Update this TV first.", done(f).message)
    }

    @Test fun unreadableSourceSaysCouldntRestore() {
        inspectResult = { BackupRead.Failed }
        val f = flow()
        f.picked(source)
        assertEquals(RestoreStep.Done("Couldn't restore the backup", false), f.step.value)
    }

    @Test fun encryptedAsksPassword() {
        inspectResult = { if (it == null) BackupRead.NeedsPassword else BackupRead.Info(info) }
        val f = flow()
        f.picked(source)
        assertEquals(RestoreStep.Password(null), f.step.value)
    }

    @Test fun wrongPasswordAsksAgainWithoutLimit() {
        inspectResult = { if (it == null) BackupRead.NeedsPassword else BackupRead.WrongPassword }
        val f = flow()
        f.picked(source)
        repeat(10) { f.password("wrong$it") }
        assertEquals(RestoreStep.Password("Wrong password"), f.step.value)
        assertFalse(f.closed.value)
    }

    @Test fun pinAskedAfterPasswordBeforeConfirm() {
        inspectResult = { if (it == null) BackupRead.NeedsPassword else BackupRead.Info(info) }
        val f = flow()
        f.picked(source)
        assertFalse("pin" in log)
        f.password("secret1")
        assertEquals(listOf("inspect", "inspect", "pin"), log)
        assertTrue(f.step.value is RestoreStep.Confirm)
    }

    @Test fun pinRefusedClosesWithoutRestoring() {
        pinOk = false
        val f = flow()
        f.picked(source)
        assertTrue(f.closed.value)
        assertFalse("restore" in log)
        assertFalse("read" in log)
    }

    @Test fun confirmBodyHasDateAndTvName() {
        val f = flow()
        f.picked(source)
        assertEquals(
            RestoreStep.Confirm("It replaces this TV's playlists, channel edits, favourites and settings. Backup from 27 Nov 2026 on Living room."),
            f.step.value,
        )
    }

    @Test fun confirmReadsThenRestores() {
        val f = flow()
        f.picked(source)
        f.confirm()
        assertEquals(listOf("inspect", "pin", "read", "restore"), log)
        assertEquals(RestoreStep.Done("Backup restored", true), f.step.value)
    }

    @Test fun cancelAtConfirmRestoresNothing() {
        val f = flow()
        f.picked(source)
        f.cancel()
        assertTrue(f.closed.value)
        assertFalse("read" in log)
        assertFalse("restore" in log)
    }

    @Test fun restoredCountsMissingFiles() {
        restoreResult = BackupRestored.Restored(2)
        val f = flow()
        f.picked(source)
        f.confirm()
        assertEquals(RestoreStep.Done("Backup restored. 2 playlist files weren't in the backup.", true), f.step.value)

        restoreResult = BackupRestored.Restored(1)
        val g = flow()
        g.picked(source)
        g.confirm()
        assertEquals("Backup restored. 1 playlist file wasn't in the backup.", done(g).message)
    }

    @Test fun restoreFailureSaysSo() {
        restoreResult = BackupRestored.Failed
        val f = flow()
        f.picked(source)
        f.confirm()
        assertEquals(RestoreStep.Done("Couldn't restore the backup", false), f.step.value)
    }

    @Test fun readProblemSaysSo() {
        readResult = BackupRead.Failed
        val f = flow()
        f.picked(source)
        f.confirm()
        assertEquals(RestoreStep.Done("Couldn't restore the backup", false), f.step.value)
        assertFalse("restore" in log)
    }

    @Test fun throwingRestoreSaysSo() {
        val f = RestoreBackupFlow(
            inspect = { _, _ -> BackupRead.Info(info) },
            read = { _, _ -> readResult },
            restore = { throw IllegalStateException("secret detail") },
            askPin = { true },
            zone = { ZoneId.of("UTC") },
            scope = CoroutineScope(Dispatchers.Unconfined),
        )
        f.picked(source)
        f.confirm()
        assertEquals(RestoreStep.Done("Couldn't restore the backup", false), f.step.value)
    }

    private fun stagedBundle(file: java.io.File): io.github.loopholetv.setup.SetupBundle {
        file.writeText("#EXTM3U")
        val base = sampleBundle()
        return base.copy(
            playlists = base.playlists.mapIndexed { i, p ->
                if (i == 0) p.copy(file = io.github.loopholetv.setup.SetupFile(file, file.length())) else p
            },
        )
    }

    @Test fun cancelBetweenReadAndRestoreDiscardsTheStagedFiles() {
        val staged = java.io.File.createTempFile("staged", ".m3u")
        val parent = kotlinx.coroutines.Job()
        val f = RestoreBackupFlow(
            inspect = { _, _ -> BackupRead.Info(info) },
            // The caller goes away just as the read finishes.
            read = { _, _ -> parent.cancel(); BackupRead.Contents(info, stagedBundle(staged)) },
            restore = { log += "restore"; BackupRestored.Restored(0) },
            askPin = { true },
            zone = { ZoneId.of("UTC") },
            scope = CoroutineScope(Dispatchers.Unconfined + parent),
        )
        f.picked(source)
        f.confirm()
        assertFalse("restore" in log)
        assertFalse(staged.exists())
    }

    @Test fun stagedFilesGoAfterARestoreToo() {
        val staged = java.io.File.createTempFile("staged", ".m3u")
        val f = RestoreBackupFlow(
            inspect = { _, _ -> BackupRead.Info(info) },
            read = { _, _ -> BackupRead.Contents(info, stagedBundle(staged)) },
            restore = { BackupRestored.Failed },
            askPin = { true },
            zone = { ZoneId.of("UTC") },
            scope = CoroutineScope(Dispatchers.Unconfined),
        )
        f.picked(source)
        f.confirm()
        assertFalse(staged.exists())
    }
}
