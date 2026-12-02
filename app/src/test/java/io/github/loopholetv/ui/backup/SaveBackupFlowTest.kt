package io.github.loopholetv.ui.backup

import io.github.loopholetv.backup.BackupSaved
import io.github.loopholetv.backup.BackupTarget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import io.github.loopholetv.R
import io.github.loopholetv.i18n.EnglishTexts
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.i18n.resolve

class SaveBackupFlowTest {
    private val folder = BackupTarget.Folder(File("/storage/emulated/0/Android/data/app/files"))

    private fun SaveBackupFlow.done(): Pair<String, Boolean> =
        (step.value as SaveStep.Done).let { it.message.resolve(EnglishTexts) to it.failed }
    private val targets = listOf(BackupTarget.Downloads, folder)
    private val writes = mutableListOf<Pair<BackupTarget, String?>>()
    private var result: BackupSaved = BackupSaved.Saved(UiText.Raw("Download"), 0)

    private fun flow() = SaveBackupFlow(
        write = { t, pw -> writes += t to pw; result },
        targets = { targets },
        usbPickable = { false },
        // Unconfined: the fake write finishes before choose() returns.
        scope = CoroutineScope(Dispatchers.Unconfined),
    )

    @Test fun pinRefusedClosesWithoutSaving() {
        val f = flow()
        assertEquals(SaveStep.AskPin, f.step.value)
        f.pinResult(false)
        assertTrue(f.closed.value)
        assertTrue(writes.isEmpty())
    }

    @Test fun pinAcceptedAsksAboutAPassword() {
        val f = flow()
        f.pinResult(true)
        assertEquals(SaveStep.AskProtect, f.step.value)
        assertFalse(f.closed.value)
    }

    @Test fun noPasswordGoesStraightToTargets() {
        val f = flow()
        f.pinResult(true)
        f.noPassword()
        assertEquals(SaveStep.ChooseTarget(targets, usbPickable = false), f.step.value)
    }

    @Test fun shortPasswordRefused() {
        val f = flow()
        f.pinResult(true)
        f.addPassword()
        assertEquals(SaveStep.EnterPassword(null), f.step.value)
        f.enterPassword("12345")
        assertEquals("Use at least 6 characters", (f.step.value as SaveStep.EnterPassword).error?.resolve(EnglishTexts))
        f.enterPassword("123456")
        assertEquals(SaveStep.ConfirmPassword("123456"), f.step.value)
    }

    @Test fun mismatchSaysPasswordsDontMatchAndStartsAgain() {
        val f = flow()
        f.pinResult(true)
        f.addPassword()
        f.enterPassword("abcdef")
        f.confirmPassword("abcdeg")
        assertEquals("Passwords don't match", (f.step.value as SaveStep.EnterPassword).error?.resolve(EnglishTexts))
        // Starting again works and the mismatched attempt is not kept.
        f.enterPassword("ghijkl")
        f.confirmPassword("ghijkl")
        f.choose(BackupTarget.Downloads)
        assertEquals("ghijkl", writes.single().second)
    }

    @Test fun matchingPasswordGoesToTargets() {
        val f = flow()
        f.pinResult(true)
        f.addPassword()
        f.enterPassword("abcdef")
        f.confirmPassword("abcdef")
        assertTrue(f.step.value is SaveStep.ChooseTarget)
    }

    @Test fun passwordReachesWrite() {
        val withPassword = flow()
        withPassword.pinResult(true)
        withPassword.addPassword()
        withPassword.enterPassword("s3cret!")
        withPassword.confirmPassword("s3cret!")
        withPassword.choose(folder)
        assertEquals(folder to "s3cret!", writes.single())

        writes.clear()
        val without = flow()
        without.pinResult(true)
        without.noPassword()
        without.choose(BackupTarget.Downloads)
        assertEquals(BackupTarget.Downloads to null, writes.single())
    }

    @Test fun savedShowsFolder() {
        val f = flow()
        f.pinResult(true)
        f.noPassword()
        f.choose(BackupTarget.Downloads)
        assertEquals("Backup saved to Download" to false, f.done())
    }

    @Test fun savedWithSkippedFilesSaysSo() {
        result = BackupSaved.Saved(UiText.Raw("Download"), 2)
        val f = flow()
        f.pinResult(true)
        f.noPassword()
        f.choose(BackupTarget.Downloads)
        assertEquals("Backup saved to Download. 2 playlist files were too large to include." to false, f.done())
    }

    @Test fun failedShowsReason() {
        result = BackupSaved.Failed(UiText.Res(R.string.backup_usb_removed))
        val f = flow()
        f.pinResult(true)
        f.noPassword()
        f.choose(BackupTarget.Downloads)
        assertEquals("Couldn't save the backup. The USB drive was removed." to true, f.done())
    }

    @Test fun downloadNotAllowedMessage() {
        val f = flow()
        f.pinResult(true)
        f.noPassword()
        f.downloadNotAllowed()
        assertEquals("Couldn't save the backup. Loophole wasn't allowed to save in Download." to true, f.done())
        assertTrue(writes.isEmpty())
    }

    @Test fun stepToStringHidesPassword() {
        assertFalse(SaveStep.ConfirmPassword("hunter22").toString().contains("hunter22"))
    }

    @Test fun closeClosesAndIgnoresLaterSteps() {
        val f = flow()
        f.pinResult(true)
        f.close()
        assertTrue(f.closed.value)
        f.noPassword()
        f.choose(BackupTarget.Downloads)
        assertTrue(writes.isEmpty())
    }

    @Test fun choosingTwiceWritesOnce() {
        val f = flow()
        f.pinResult(true)
        f.noPassword()
        f.choose(BackupTarget.Downloads)
        f.choose(folder)
        assertEquals(1, writes.size)
    }

    @Test fun aFailingWriteStillEndsInAMessage() {
        val f = SaveBackupFlow(
            write = { _, _ -> throw IllegalStateException("secret detail") },
            targets = { targets },
            usbPickable = { false },
            scope = CoroutineScope(Dispatchers.Unconfined),
        )
        f.pinResult(true)
        f.noPassword()
        f.choose(BackupTarget.Downloads)
        val done = f.step.value as SaveStep.Done
        assertTrue(done.failed)
        assertEquals("Couldn't save the backup", done.message.resolve(EnglishTexts))
    }
}
