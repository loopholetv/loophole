package io.github.loopholetv.backup

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import io.github.loopholetv.i18n.EnglishTexts
import io.github.loopholetv.i18n.resolve

@RunWith(RobolectricTestRunner::class)
class BackupTargetsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val day = LocalDate.of(2026, 11, 27)
    private val base = "loophole-backup-2026-11-27.loophole"

    private fun targets(sdk: Int = 28, names: (() -> Set<String>)? = null) = BackupTargets(context, sdk, names)

    @Test
    fun namesCountUpOnTheSameDay() {
        assertEquals(base, backupFileName(day, emptySet()))
        assertEquals("loophole-backup-2026-11-27-2.loophole", backupFileName(day, setOf(base)))
        assertEquals(
            "loophole-backup-2026-11-27-3.loophole",
            backupFileName(day, setOf(base, "loophole-backup-2026-11-27-2.loophole")),
        )
        // A lone -3 leaves the base name free.
        assertEquals(base, backupFileName(day, setOf("loophole-backup-2026-11-27-3.loophole")))
    }

    private fun twoOnOneDay(target: BackupTarget, dir: java.io.File) {
        val t = targets()
        for (i in 1..2) {
            val d = t.create(target, day)
            d.stream.use { it.write("backup $i".toByteArray()) }
            d.commit()
        }
        assertEquals(setOf(base, "loophole-backup-2026-11-27-2.loophole"), dir.list().orEmpty().toSet())
        assertEquals("backup 1", java.io.File(dir, base).readText())
        assertEquals("backup 2", java.io.File(dir, "loophole-backup-2026-11-27-2.loophole").readText())
    }

    @Test
    @Config(sdk = [28])
    fun secondBackupSameDayGetsDash2InTheLoopholeFolder() {
        val dir = tmp.newFolder("folder")
        twoOnOneDay(BackupTarget.Folder(dir), dir)
    }

    @Test
    @Config(sdk = [28])
    @Suppress("DEPRECATION")
    fun secondBackupSameDayGetsDash2InDownloads() {
        val dir = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)
        dir.deleteRecursively()
        try {
            twoOnOneDay(BackupTarget.Downloads, dir)
        } finally {
            dir.deleteRecursively()
        }
    }

    /** Takes any row: Robolectric's own media provider refuses a generic MIME type. */
    class AnyRowProvider : android.content.ContentProvider() {
        var deleted = 0
        override fun onCreate() = true
        override fun query(u: android.net.Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): android.database.Cursor? = null
        override fun getType(u: android.net.Uri): String? = null
        override fun insert(u: android.net.Uri, v: android.content.ContentValues?): android.net.Uri? =
            android.content.ContentUris.withAppendedId(u, 1)
        override fun delete(u: android.net.Uri, s: String?, a: Array<String>?): Int = ++deleted
        override fun update(u: android.net.Uri, v: android.content.ContentValues?, s: String?, a: Array<String>?): Int = 1
        override fun openFile(u: android.net.Uri, mode: String): android.os.ParcelFileDescriptor =
            android.os.ParcelFileDescriptor.open(
                java.io.File.createTempFile("row", null),
                android.os.ParcelFileDescriptor.MODE_READ_WRITE,
            )
    }

    @Test
    @Config(sdk = [29])
    fun downloadsOnApi29UsesOwnNames() {
        org.robolectric.Robolectric.setupContentProvider(AnyRowProvider::class.java, "media")
        val d = targets(sdk = 29, names = { setOf(base) }).create(BackupTarget.Downloads, day)
        assertEquals("loophole-backup-2026-11-27-2.loophole", d.name)
        d.discard()
    }

    @Test
    fun defaultTargetsAreDownloadAndLoopholeFolder() {
        val list = targets().saveTargets("")
        assertEquals(listOf("Download", "Loophole folder"), list.map { it.label.resolve(EnglishTexts) })
        assertTrue(list[0] is BackupTarget.Downloads)
        assertTrue(list[1] is BackupTarget.Folder)
    }

    @Test
    fun aStoredDriveWithoutAGrantIsNotListed() {
        val list = targets().saveTargets("content://com.android.externalstorage.documents/tree/1234-ABCD%3A")
        assertEquals(listOf("Download", "Loophole folder"), list.map { it.label.resolve(EnglishTexts) })
    }

    @Test
    fun discardRemovesTheFile() {
        val dir = tmp.newFolder("folder")
        val d = targets().create(BackupTarget.Folder(dir), day)
        d.stream.write(ByteArray(2048))
        d.stream.close()
        assertFalse("nothing is named like a backup before commit", dir.list().orEmpty().any { it.endsWith(".loophole") })
        d.discard()
        assertEquals(emptyList<String>(), dir.list().orEmpty().toList())
    }

    @Test
    fun aFileIsPublishedOnlyOnCommit() {
        val dir = tmp.newFolder("folder")
        val d = targets().create(BackupTarget.Folder(dir), day)
        d.stream.use { it.write(1) }
        d.commit()
        assertEquals(listOf(base), dir.list().orEmpty().toList())
    }
}
