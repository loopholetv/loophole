package io.github.loopholetv.i18n

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * No hard-coded user-facing text in the app's Kotlin: text goes in string resources. Text that is
 * never shown (exception detail, logs, stored data) ends its line with `// not UI text`. Dates and
 * numbers shown on screen never follow the JVM's default locale: they use the chosen language.
 */
class HardcodedTextTest {
    private val module: File = listOf(File("."), File("app")).first { File(it, "src/main/java").isDirectory }
    private val root = File(module, "src/main/java/io/github/loopholetv")

    private class Offender(val path: String, val line: Int, val text: String)

    private fun sources(): List<File> {
        val files = root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue("no sources under $root", files.isNotEmpty())
        return files
    }

    private fun offenders(): List<Offender> = sources().flatMap { f ->
        val path = f.relativeTo(root).invariantSeparatorsPath
        if (exemptReason(path) != null) return@flatMap emptyList()
        KotlinLiterals.scan(f.readText()).filter(::isUserFacing).map { Offender(path, it.line, oneLine(it.text)) }
    }.sortedWith(compareBy({ it.path }, { it.line }))

    @Test fun noHardCodedText() {
        assertEquals(
            "Hard-coded text (move it to strings.xml, or end the line with // not UI text):",
            "",
            offenders().joinToString("\n") { "${it.path}:${it.line} \"${it.text}\"" },
        )
    }

    /** What the screen shows follows the chosen language (`Texts.locale`, `appLocale()`), never the JVM's default. */
    @Test fun noDefaultLocaleOnScreen() {
        val found = sources().flatMap { f ->
            val path = f.relativeTo(root).invariantSeparatorsPath
            if (!(path.startsWith("ui/") || path.startsWith("record/"))) return@flatMap emptyList()
            f.readLines().mapIndexedNotNull { i, line ->
                val code = line.substringBefore("//")
                val bad = DEFAULT_LOCALES.any { it in code }
                if (bad && !line.trimEnd().endsWith(NOT_UI) && !line.trimEnd().endsWith(FIXED_DIGITS)) "$path:${i + 1} ${line.trim()}" else null
            }
        }
        assertEquals("Default locale on screen (use the chosen language, or end the line with // fixed digits for digits that never change):", "", found.joinToString("\n"))
    }

    private companion object {
        /** Whole areas whose literals are not shown to the user, each with its reason. */
        val exempt = mapOf(
            "data/db/" to "Room queries and migrations: SQL",
            "cast/net/" to "the casting HTTP server and client: protocol text",
            "cast/relay/" to "the casting relay: HTTP protocol text",
            "phone/" to "the phone page is served in English",
        )

        /** Inside an exempt area, but shown on the TV (labels) or the phone-pairing screen. */
        val notExempt = setOf("phone/PhonePairing.kt", "data/db/ChannelScope.kt")

        fun exemptReason(path: String): String? =
            if (path in notExempt) null else exempt.entries.firstOrNull { path.startsWith(it.key) }?.value

        const val NOT_UI = "// not UI text"
        /** A shown number that deliberately keeps 0-9 digits in every language (time bars, the code pad). */
        const val FIXED_DIGITS = "// fixed digits"
        val DEFAULT_LOCALES = listOf("Locale.getDefault()", "Locale.US", "Locale.ROOT")

        fun oneLine(text: String) = text.replace("\n", "\\n").replace("\t", "\\t")
    }
}
