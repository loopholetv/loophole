package io.github.loopholetv.data.repo

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PlaylistUploadsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val dir by lazy { File(tmp.root, "playlist-uploads") }
    private val uploads by lazy { PlaylistUploads(dir) }

    private fun staged(text: String): File = uploads.stage().also { it.writeText(text) }

    @Test fun deleteRemovesTheFile() {
        val file = uploads.commit(staged("a"), 7)
        assertTrue(file.isFile)
        uploads.delete(7)
        assertFalse(file.exists())
        // Nothing to delete is fine.
        uploads.delete(7)
        uploads.delete(8)
    }

    @Test fun sweepRemovesTempsAndOrphansAtStart() {
        val kept = uploads.commit(staged("kept"), 1)
        val orphan = uploads.commit(staged("orphan"), 2)
        val temp = staged("temp")
        val stray = File(dir, "notes.txt").also { it.writeText("x") }
        uploads.sweep(setOf(1L, 99L))
        assertTrue(kept.isFile)
        assertFalse(orphan.exists())
        assertFalse(temp.exists())
        assertFalse(stray.exists())
        assertEquals(listOf("1.m3u"), dir.list().orEmpty().toList())
    }

    @Test fun sweepCanLeaveTempsAlone() {
        val temp = staged("in flight")
        uploads.commit(staged("x"), 3)
        uploads.sweep(emptySet(), keepTemps = true)
        assertTrue(temp.isFile)
        assertFalse(File(dir, "3.m3u").exists())
    }

    @Test fun isUploadedOnlyInsideTheFolder() {
        val file = uploads.commit(staged("a"), 5)
        assertTrue(uploads.isUploaded(file.absolutePath, 5))
        // The folder as reached through a longer way round.
        assertTrue(uploads.isUploaded(File(dir, "../playlist-uploads/5.m3u").path, 5))
        // Path traversal out of the folder.
        val outside = File(tmp.root, "5.m3u").also { it.writeText("x") }
        assertFalse(uploads.isUploaded(File(dir, "../5.m3u").path, 5))
        assertFalse(uploads.isUploaded(outside.absolutePath, 5))
        // A file of the same name in a sub-folder.
        File(dir, "sub").mkdirs()
        assertFalse(uploads.isUploaded(File(dir, "sub/5.m3u").path, 5))
        // A link inside the folder that points out of it.
        val secret = File(tmp.root, "secret.m3u").also { it.writeText("x") }
        Files.createSymbolicLink(File(dir, "6.m3u").toPath(), secret.toPath())
        assertFalse(uploads.isUploaded(File(dir, "6.m3u").absolutePath, 6))
        // A folder that is a link to somewhere else.
        val elsewhere = tmp.newFolder("elsewhere")
        File(elsewhere, "9.m3u").writeText("x")
        Files.createSymbolicLink(File(dir, "linked").toPath(), elsewhere.toPath())
        assertFalse(uploads.isUploaded(File(dir, "linked/9.m3u").path, 9))
        // Temps, other names, other kinds of address and nothing at all.
        assertFalse(uploads.isUploaded(staged("t").absolutePath, 5))
        assertFalse(uploads.isUploaded(File(dir, "list.m3u").path, 5))
        // A stored file of another playlist is not this playlist's.
        assertFalse(uploads.isUploaded(file.absolutePath, 6))
        assertFalse(uploads.isUploaded(file.absolutePath, 50))
        assertFalse(uploads.isUploaded("content://files/5.m3u", 5))
        assertFalse(uploads.isUploaded("http://x.example/5.m3u", 5))
        assertFalse(uploads.isUploaded("5.m3u", 5))
        assertFalse(uploads.isUploaded("", 5))
        assertFalse(uploads.isUploaded(null, 5))
        assertFalse(uploads.isUploaded(dir.absolutePath, 5))
    }

    @Test fun usedBytesCountsOnlyCommittedFiles() {
        assertEquals(0L, uploads.usedBytes())
        uploads.commit(staged("12345"), 1)
        uploads.commit(staged("123"), 2)
        // A temp being received, a stray file and a folder do not count.
        staged("x".repeat(1000))
        File(dir, "notes.txt").writeText("y".repeat(500))
        File(dir, "3.m3u").mkdirs()
        assertEquals(8L, uploads.usedBytes())
    }

    @Test fun commitReplacesAtomicallyAndStashKeepsTheOldOne() {
        uploads.commit(staged("old"), 4)
        val old = uploads.stash(4)!!
        assertFalse(File(dir, "4.m3u").exists())
        assertEquals("old", old.readText())
        assertEquals(0L, uploads.usedBytes())
        uploads.commit(staged("new"), 4)
        assertEquals("new", File(dir, "4.m3u").readText())
        uploads.restore(old, 4)
        assertEquals("old", File(dir, "4.m3u").readText())
        assertEquals(listOf("4.m3u"), dir.list().orEmpty().toList())
        assertEquals(null, uploads.stash(99))
    }

    @Test fun commitRefusesAFileFromElsewhere() {
        val foreign = File(tmp.root, "foreign.tmp").also { it.writeText("x") }
        try {
            uploads.commit(foreign, 1)
            org.junit.Assert.fail("committed a file from outside the folder")
        } catch (_: IllegalArgumentException) {
            // Expected.
        }
        assertTrue(foreign.isFile)
    }
}
