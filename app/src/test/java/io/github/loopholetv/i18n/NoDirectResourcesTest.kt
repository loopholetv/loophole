package io.github.loopholetv.i18n

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Text is read through [Texts], `stringResource` or [AppLocale], never from a context's or the
 * system's resources directly: those may be in another language than the one chosen.
 */
class NoDirectResourcesTest {
    private val root: File = listOf("src/main/java", "app/src/main/java").map(::File).first { it.isDirectory }
        .resolve("io/github/loopholetv")

    @Test fun textGoesThroughTexts() {
        val files = root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue("no sources under $root", files.isNotEmpty())
        val offenders = files
            .filterNot { it.relativeTo(root).invariantSeparatorsPath.startsWith("i18n/") }
            .flatMap { f ->
                f.readLines().mapIndexedNotNull { i, line ->
                    banned.firstOrNull { it in line }?.let { "${f.relativeTo(root).invariantSeparatorsPath}:${i + 1} $it" }
                }
            }
        assertEquals("", offenders.joinToString("\n"))
    }

    private companion object {
        val banned = listOf("getString(R.", "getQuantityString(", "getText(R.", "Resources.getSystem()")
    }
}
