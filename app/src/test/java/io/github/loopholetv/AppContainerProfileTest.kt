package io.github.loopholetv

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A screen takes its profile once when it opens; nothing under the screens reads it later or hardcodes one. */
class AppContainerProfileTest {
    private val root: File = listOf("src/main/java", "app/src/main/java").map(::File).first { it.isDirectory }
        .resolve("io/github/loopholetv")
    private val ui = root.resolve("ui")

    private fun uiFiles() = ui.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    private val capture = Regex("""^\s*val \w+ = [\w.]*currentProfile\(\)\s*$""")
    private val factoryOpener = Regex("""initializer\s*\{|fun (<[^>]*> )?create\(|viewModelFactory\s*\{|fun factory\(""")

    /** The line that opens the innermost block still open at [index] of [lines] (braces in strings are ignored by luck). */
    private fun enclosingOpener(lines: List<String>, index: Int): String? {
        var depth = 0
        for (i in index downTo 0) {
            val text = if (i == index) lines[i].substringBefore("currentProfile") else lines[i]
            for (ch in text.reversed()) {
                if (ch == '}') depth++
                if (ch == '{') { if (depth == 0) return lines[i] else depth-- }
            }
        }
        return null
    }

    internal fun violations(files: List<File>, relativeTo: File): List<String> = buildList {
        for (f in files) {
            val lines = f.readLines()
            val hits = lines.indices.filter { "currentProfile()" in lines[it] }
            val name = f.relativeTo(relativeTo).path
            if (hits.size > 1) add("$name reads the profile ${hits.size} times")
            for (i in hits) {
                if (!capture.matches(lines[i])) add("$name:${i + 1} is not a plain local capture")
                else if (enclosingOpener(lines, i)?.let { factoryOpener.containsMatchIn(it) } != true) {
                    add("$name:${i + 1} is not directly in a factory body")
                }
            }
            if ("activeId" in f.readText()) add("$name reads the session")
            if (Regex("""\.activeProfile\b""").containsMatchIn(f.readText())) add("$name reads the session through an alias")
            if ("ProfileId.MAIN" in f.readText()) add("$name hardcodes the original profile")
        }
    }

    @Test fun screensCaptureTheProfileOnceInTheirFactoryAndNeverHardcodeOne() {
        val files = uiFiles()
        assertTrue("the scan found the screens", files.size > 20)
        assertEquals(emptyList<String>(), violations(files, ui))
        val capturing = files.count { "currentProfile()" in it.readText() }
        assertTrue("every screen factory was scanned", capturing >= 8)
    }

    @Test fun theScanCatchesAReadInsideALambdaOrAHardcodedProfile() {
        val dir = kotlin.io.path.createTempDirectory("scan").toFile()
        try {
            val lambda = File(dir, "A.kt").apply {
                writeText("val f = viewModelFactory {\n    initializer {\n        X(channelPages = { c.scopedChannels.pages(c.currentProfile(), it) })\n    }\n}\n")
            }
            val nested = File(dir, "B.kt").apply {
                writeText("val f = viewModelFactory {\n    initializer {\n        X(pages = {\n            val p = c.currentProfile()\n            p\n        })\n    }\n}\n")
            }
            val twice = File(dir, "C.kt").apply {
                writeText("val f = viewModelFactory {\n    initializer {\n        val a = c.currentProfile()\n        val b = c.currentProfile()\n    }\n}\n")
            }
            val main = File(dir, "D.kt").apply { writeText("val p = ProfileId.MAIN\n") }
            val good = File(dir, "E.kt").apply { writeText("val f = viewModelFactory {\n    initializer {\n        val profile = c.currentProfile()\n    }\n}\n") }
            assertEquals(1, violations(listOf(lambda), dir).size)
            assertEquals(1, violations(listOf(nested), dir).size)
            assertEquals(1, violations(listOf(twice), dir).size)
            assertEquals(1, violations(listOf(main), dir).size)
            assertEquals(emptyList<String>(), violations(listOf(good), dir))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun theOneRemainingReadSitesAreTheContainerAndItsLambdas() {
        val reads = root.walkTopDown().filter { it.isFile && it.extension == "kt" && !it.path.contains("/data/profile/") }
            .filter { "profiles.activeId" in it.readText() }.map { it.relativeTo(root).path }.toList()
        assertEquals(listOf("AppContainer.kt"), reads)
    }

    @Test fun theHistoryRecorderTakesTheProfileWhenAViewingBeginsAndThePhoneApiWhenItWrites() {
        val container = root.resolve("AppContainer.kt").readText()
        assertTrue(container.contains("record = { watcher, channel -> history.record(watcher, channel) }, profile = ::currentProfile"))
        assertTrue(container.contains("releaseMultiview = { multiviewIfBuilt()?.releaseAllAndForget() }"))
        assertTrue(container.contains("ChannelsApi(db, channelEdits, favourites, profiles = { profileRepository.liveNow() }) { currentProfile() }"))
    }

    @Test fun theImporterIsWiredToTheProfilesTheKidsStateAndTheSwitcher() {
        val container = root.resolve("AppContainer.kt").readText()
        val start = container.indexOf("SetupImporter(")
        assertTrue("the importer is built in the container", start >= 0)
        val block = importerBlock(container, start)
        for (line in listOf(
            "profiles = profileRepository,",
            "merger = profileMerger,",
            "activeProfile = ::currentProfile,",
            "isKids = { profiles.isKids.value },",
            "kidsAtExit = { profiles.kidsAtExit.value },",
            "leaveMissingProfile = { profileSwitcher.switchTo(io.github.loopholetv.data.profile.ProfileId.MAIN) },",
            "refreshKids = { profiles.refresh() },",
        )) assertTrue(line, block.contains(line))
    }

    /** The text of the call that opens at [start], up to its matching closing parenthesis. */
    private fun importerBlock(source: String, start: Int): String {
        val open = source.indexOf('(', start)
        var depth = 0
        for (i in open until source.length) {
            when (source[i]) {
                '(' -> depth++
                ')' -> if (--depth == 0) return source.substring(open, i + 1)
            }
        }
        return source.substring(open)
    }
}
