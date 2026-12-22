package io.github.loopholetv.data.db

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A raw `@Query` is not checked by the compiler for a missing profile, so a query on a table that is kept per
 * profile must either name `profileId` or be one of the maintenance and sync queries that deliberately act on
 * every profile. A new query on one of these tables fails here until it does one or the other.
 */
class ProfileSourceScanTest {
    private val root: File = listOf("src/main/java", "app/src/main/java").map(::File).first { it.isDirectory }

    /** Queries that act on every profile, as `File.kt:function`, with the reason. */
    private val allowed = mapOf(
        "MaintenanceDao.kt:rekeyFavourites" to "key carry-over moves the row of every profile",
        "MaintenanceDao.kt:rekeyHistory" to "key carry-over moves the row of every profile",
        "MaintenanceDao.kt:keysWithUserData" to "reads which keys hold any user data, whoever holds it",
        "VodProgressDao.kt:rekey" to "key carry-over moves the progress of every profile",
        "VodProgressDao.kt:deleteOrphans" to "orphan clean-up acts on every profile",
        "VodProgressDao.kt:deleteForPlaylist" to "playlist delete removes the rows of every profile",
        "VodLibraryDao.kt:rekeyListFilm" to "key carry-over moves the entry of every profile",
        "VodLibraryDao.kt:rekeyDismissedFilm" to "key carry-over moves the entry of every profile",
        "VodLibraryDao.kt:deleteListForPlaylist" to "playlist delete removes the rows of every profile",
        "VodLibraryDao.kt:deleteDismissedForPlaylist" to "playlist delete removes the rows of every profile",
        "VodLibraryDao.kt:deleteOrphanList" to "orphan clean-up acts on every profile",
        "VodLibraryDao.kt:deleteOrphanDismissals" to "orphan clean-up acts on every profile",
        "FavouriteDao.kt:profilesHolding" to "lists the profiles that hold a row, across all of them",
        "VodLibraryDao.kt:profilesHoldingTitle" to "lists the profiles that hold a title, across all of them",
        "VodLibraryDao.kt:allMyListRows" to "keeps the sync marks in line with every profile's My list",
        "Daos.kt:favourites" to "copy setup reads every profile's favourites",
        "Daos.kt:history" to "copy setup reads every profile's history",
    ) + listOf(
        "maxSeq", "above", "maxStamp", "purgeRemovedBefore", "count", "presentMarks",
        "deleteRemovals", "unresolvedAfter", "unresolvedCount",
    ).associate { "SyncMarkDao.kt:$it" to "marks of every profile are paged, counted, purged or retried together" }

    private val tables = listOf("favourites", "history", "vod_progress", "vod_my_list", "vod_continue_dismissed", "sync_marks")

    /** The table names as whole tokens, and the shared join text that stands for the favourites table. */
    private val table = Regex("""(?<![\w.`])(${tables.joinToString("|")}|VISIBLE)(?![\w])""")

    /** A bind or comparison on the profile, not only the column in a select list. */
    private fun binds(text: String) = Regex(""":profileId\b|\bprofileId\s*(=|IN\b)|profileId = '""").containsMatchIn(text)

    private class Found(val file: String, val function: String, val text: String) {
        val key get() = "${file.substringAfterLast('/')}:$function"
    }

    private fun sources() = root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    @Test fun everySourceQueryNamesTheProfile() {
        val queries = sources().flatMap { queriesIn(it.relativeTo(root).path, it.readText()) }
        assertTrue("no queries found under $root", queries.size > 50)
        val offenders = queries.filter { q ->
            table.containsMatchIn(q.text) && !binds(q.text) && q.key !in allowed
        }
        assertEquals(
            "name the profile in these queries, or allow them as cross-profile: " +
                offenders.map { it.key },
            emptyList<String>(),
            offenders.map { it.function },
        )
    }

    @Test fun everyAllowedNameStillExists() {
        val names = sources().flatMap { queriesIn(it.relativeTo(root).path, it.readText()) }
            .filter { table.containsMatchIn(it.text) }.map { it.key }.toSet()
        assertEquals("allowed names without a query on these tables", emptySet<String>(), allowed.keys - names)
    }

    @Test fun theQueriesThatMoveAndRemoveAProfilesRowsAreScannedAndNameTheProfile() {
        val queries = sources().flatMap { queriesIn(it.relativeTo(root).path, it.readText()) }
            .filter { it.file.endsWith("ProfileRowsDao.kt") || it.key in setOf("SyncMarkDao.kt:marksOf", "SyncMarkDao.kt:deleteMarksOf") }
        assertTrue("expected the moving and removing queries, found ${queries.map { it.function }}", queries.size >= 15)
        val unnamed = queries.filter { table.containsMatchIn(it.text) && !binds(it.text) }
        assertEquals(emptyList<String>(), unnamed.map { it.function })
        // None of them needs the cross-profile allow-list: each names the profile it acts on.
        assertEquals(emptyList<String>(), queries.map { it.key }.filter { it in allowed })
    }

    @Test fun theScanFindsTheShapesItShouldCatch() {
        val source = """
            @Query("DELETE FROM favourites WHERE playlistId = :p")
            abstract suspend fun bad(p: Long)
            @Query(
                ${"\"\"\""}SELECT c.* FROM ${'$'}VISIBLE WHERE f.position > 1${"\"\"\""},
            )
            abstract fun worse(): Int
            @Query("SELECT * FROM favourites_backup")
            abstract fun fine(): Int
            @Query("SELECT * FROM favourites WHERE profileId = :profileId")
            abstract fun named(profileId: String): Int
        """.trimIndent()
        val found = queriesIn("x.kt", source)
        assertEquals(listOf("bad", "worse", "fine", "named"), found.map { it.function })
        val bare = found.filter { table.containsMatchIn(it.text) && !binds(it.text) }
        assertEquals(listOf("bad", "worse"), bare.map { it.function })
    }

    /** Every `@Query(...)` of [source] with the name of the function it annotates; string quotes are respected. */
    private fun queriesIn(file: String, source: String): List<Found> {
        val out = ArrayList<Found>()
        var from = 0
        while (true) {
            val at = source.indexOf("@Query(", from)
            if (at < 0) break
            val open = at + "@Query".length
            val close = matchingParen(source, open)
            val text = source.substring(open, close)
            val fn = Regex("""fun\s+(?:<[^>]*>\s*)?(\w+)""").find(source, close)?.groupValues?.get(1) ?: "?"
            out += Found(file, fn, text)
            from = close
        }
        return out
    }

    private fun matchingParen(s: String, open: Int): Int {
        var depth = 0
        var i = open
        while (i < s.length) {
            when {
                s.startsWith("\"\"\"", i) -> i = s.indexOf("\"\"\"", i + 3) + 2
                s[i] == '"' -> {
                    i++
                    while (s[i] != '"') {
                        if (s[i] == '\\') i++
                        i++
                    }
                }
                s[i] == '(' -> depth++
                s[i] == ')' -> if (--depth == 0) return i
            }
            i++
        }
        error("unbalanced @Query")
    }
}
