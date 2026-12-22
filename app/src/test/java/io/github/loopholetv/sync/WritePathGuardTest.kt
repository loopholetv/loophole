package io.github.loopholetv.sync

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Favourites and My list change in one place, so every change carries its sync mark. Writes to the tables, and
 * any mention of their DAOs or entities, are allowed only where listed here with the reason:
 * - whole files that are the write path itself (the repositories, the mark writer, the DAOs and declarations);
 * - single statements in other files, listed by their exact text, so a new direct write added next to an allowed
 *   one still fails;
 * - the methods a file may call on a DAO it holds.
 */
class WritePathGuardTest {
    private val root: File = listOf("src/main/java", "app/src/main/java").map(::File).first { it.isDirectory }
    private val base = "io/github/loopholetv/"

    /** Files that are the write path or declare it, each with the reason. */
    private val wholeFiles = mapOf(
        "data/repo/FavouritesRepository.kt" to "the favourites write path: row and mark in one transaction",
        "data/vod/VodLibraryRepository.kt" to "the My list write path: row and mark in one transaction",
        "data/db/FavouriteDao.kt" to "the DAO itself; called only from the favourites repository",
        "data/db/VodLibraryDao.kt" to "the DAO itself; called from the My list repository, the playlist clean-up and the re-key",
        "data/db/AppDatabase.kt" to "declares the DAOs and entities",
        "data/db/Entities.kt" to "declares the favourites entity",
        "data/db/VodEntities.kt" to "declares the My list entity",
    ).mapKeys { base + it.key }

    /** Single statements allowed in other files (whitespace collapsed), one entry per match, with the reason. */
    private val statements: Map<String, Pair<String, List<String>>> = mapOf(
        "AppContainer.kt" to ("reads the favourites in order, for the channel scopes" to listOf(
            "val scopedChannels: ScopedChannels by lazy { ScopedChannels(db.channelDao(), db.favouriteDao()) }",
        )),
        "setup/SetupImport.kt" to ("setup import and restore replace the rows; additions are marked, removals never" to listOf(
            "import io.github.loopholetv.data.db.FavouriteEntity",
            "dao.insertFavourites(replaced + carried)",
            "FavouriteEntity(ids[f.playlist], f.key, f.profile, position = position, addedAt = Instant.ofEpochMilli(f.addedAtMs))",
            "private fun replacedFavourites(b: SetupBundle, ids: LongArray, named: Set<String>): List<FavouriteEntity> {",
            // Listed twice on purpose: the scan counts one match per mention, and this line mentions FavouriteEntity twice.
            "private fun carriedFavourites(old: List<FavouriteEntity>, named: Set<String>, carriedTo: Map<Long, Long>): List<FavouriteEntity> =",
            "private fun carriedFavourites(old: List<FavouriteEntity>, named: Set<String>, carriedTo: Map<Long, Long>): List<FavouriteEntity> =",
            "private fun favouriteIdentities(favourites: List<FavouriteEntity>, old: List<PlaylistEntity>): Set<HeldFavourite> {",
        )),
        "setup/SetupExport.kt" to ("reads the favourites to send them" to listOf(
            "import io.github.loopholetv.data.db.FavouriteEntity",
            "val favourites: List<FavouriteEntity>,",
        )),
        "data/db/MaintenanceDao.kt" to ("re-key: moves a favourite to its new key after a source edit; the caller marks the new key" to listOf(
            "@Query(\"UPDATE OR IGNORE favourites SET channelKey = :to WHERE playlistId = :playlistId AND channelKey = :from\")",
        )),
        "data/db/ProfileRowsDao.kt" to ("a merged profile's rows move to the winner and a deleted profile's rows go; the marks follow with their own stamps" to listOf(
            "@Query(\"UPDATE OR IGNORE favourites SET profileId = :to, position = position + :offset WHERE profileId = :from\")",
            "@Query(\"UPDATE OR IGNORE vod_my_list SET profileId = :to WHERE profileId = :from\")",
            "@Query(\"DELETE FROM favourites WHERE profileId = :profileId\")",
            "@Query(\"DELETE FROM vod_my_list WHERE profileId = :profileId\")",
        )),
        "data/db/Daos.kt" to ("the setup DAO reads the favourites and inserts them on replace-all (marked by the importer)" to listOf(
            "abstract suspend fun favourites(): List<FavouriteEntity>",
            "abstract suspend fun insertFavourites(rows: List<FavouriteEntity>)",
            "abstract suspend fun insertFavourites(rows: List<FavouriteEntity>)",
        )),
        "sync/MarkWriter.kt" to ("writes marks only; reads the rows to reconcile them and to mark a re-key" to listOf(
            "val holders = db.favouriteDao().profilesHolding(playlistId, key).mapNotNull(ProfileId::parse)",
            "val holders = db.vodLibraryDao().profilesHoldingTitle(TitleKind.FILM, playlistId, key).mapNotNull(ProfileId::parse)",
            "for (row in db.vodLibraryDao().allMyListRows()) {",
        )),
        "data/repo/PlaylistRepository.kt" to ("playlist delete, My list clean-up and re-key (see the calls allowed below)" to listOf(
            "private val vodLibrary = db.vodLibraryDao()",
        )),
        "data/repo/ScopedChannels.kt" to ("reads the favourites in order (see the calls allowed below)" to listOf(
            "import io.github.loopholetv.data.db.FavouriteDao",
            "* ([FavouriteDao]). All of them wrap the same way and list visible channels only.",
            "class ScopedChannels(private val channelDao: ChannelDao, private val favouriteDao: FavouriteDao) {",
        )),
    ).mapKeys { base + it.key }

    /** Methods a file may call on a DAO it holds: playlist clean-up never adds or removes one entry. */
    private val calls = mapOf(
        "data/repo/PlaylistRepository.kt" to ("vodLibrary" to setOf("deleteForPlaylist", "deleteOrphans", "rekeyFilm")),
        "data/repo/ScopedChannels.kt" to ("favouriteDao" to setOf("channels", "neighbour", "around", "contains")),
    ).mapKeys { base + it.key }

    private fun sources() = root.walkTopDown().filter { it.isFile && it.extension == "kt" }
        .map { it.relativeTo(root).invariantSeparatorsPath to it.readText() }.toList()

    @Test fun noDaoWriteOutsideTheStampingRepositories() {
        val all = sources()
        assertTrue("no sources under $root", all.isNotEmpty())
        val problems = ArrayList<String>()
        for ((path, text) in all) {
            if (path in wholeFiles) continue
            val found = matchedLines(text)
            val expected = statements[path]?.second.orEmpty()
            if (found.sorted() != expected.sorted()) {
                problems += "$path: found ${found.sorted()}, allowed ${expected.sorted()}"
            }
        }
        assertEquals("write favourites and My list through their repositories", emptyList<String>(), problems)
    }

    @Test fun heldDaosAreOnlyCalledForTheAllowedMethods() {
        for ((path, rule) in calls) {
            val (receiver, allowed) = rule
            val used = Regex("""\b$receiver\s*\.\s*(\w+)""").findAll(File(root, path).readText()).map { it.groupValues[1] }.toSet()
            assertEquals("$path calls $receiver", emptySet<String>(), used - allowed)
        }
    }

    @Test fun everyAllowanceStillMatches() {
        for (path in wholeFiles.keys) assertTrue("$path is missing; remove it from the list", File(root, path).isFile)
        for ((path, entry) in statements) {
            val file = File(root, path)
            assertTrue("$path is missing; remove it from the list", file.isFile)
            assertEquals("$path no longer matches its allowance", entry.second.sorted(), matchedLines(file.readText()).sorted())
        }
    }

    @Test fun theCheckCatchesEveryWayIn() {
        val caught = listOf(
            "db.favouriteDao().add(ref, at)",
            "val dao = db.favouriteDao()\ndao.remove(1, \"k\")",
            "class X(private val dao: FavouriteDao)",
            "db.vodLibraryDao().add(MyListEntity(kind, p, k, at))",
            "class X(private val dao: VodLibraryDao)",
            "val row = MyListEntity(kind, p, k, at)",
            "val row = FavouriteEntity(p, k, 1, at)",
            "setupDao().insertFavourites(rows)",
            "@Query(\"DELETE FROM favourites WHERE playlistId = :p\")",
            "@Query(\"delete from vod_my_list\")",
            "@Query(\"INSERT OR IGNORE INTO favourites (playlistId) VALUES (1)\")",
            "@Query(\"INSERT INTO vod_my_list SELECT * FROM x\")",
            "@Query(\"UPDATE favourites SET position = 1\")",
            "@Query(\"UPDATE OR IGNORE vod_my_list SET `key` = 'a'\")",
            "execSQL(\"DELETE FROM\n favourites\")",
            "execSQL(\"REPLACE INTO favourites VALUES (1)\")",
            "execSQL(\"INSERT OR REPLACE INTO `favourites` VALUES (1)\")",
            "execSQL(\"DELETE FROM \\\"vod_my_list\\\"\")",
            "execSQL(\"DELETE FROM main.favourites\")",
            "execSQL(\"UPDATE `main`.`vod_my_list` SET x = 1\")",
            "execSQL(\"DELETE FROM [favourites]\")",
        )
        for (source in caught) assertTrue(source, matchedLines(source).isNotEmpty())
        val fine = listOf(
            "favourites.toggle(profile, channel)",
            "library.setInMyList(profile, kind, p, k, true)",
            "@Query(\"SELECT * FROM favourites ORDER BY position\")",
            "@Query(\"SELECT EXISTS(SELECT 1 FROM vod_my_list)\")",
            "val favouriteRefs: Flow<Set<ChannelRef>>",
            "@Query(\"DELETE FROM favourites_backup\")",
        )
        for (source in fine) assertEquals(source, emptyList<String>(), matchedLines(source))
    }

    @Test fun anExtraStatementInAnAllowedFileIsCaught() {
        val allowed = statements.getValue(base + "AppContainer.kt").second
        val file = allowed.joinToString("\n") + "\ndb.favouriteDao().add(ref, at)"
        assertEquals(allowed.size + 1, matchedLines(file).size)
    }

    private companion object {
        val mentions = Regex("""\b(FavouriteDao|VodLibraryDao|FavouriteEntity|MyListEntity|insertFavourites)\b|\b(favouriteDao|vodLibraryDao)\s*\(\)""")
        val sql = Regex(
            """\b(?:INSERT\s+(?:OR\s+\w+\s+)?INTO|REPLACE\s+INTO|DELETE\s+FROM|UPDATE\s+(?:OR\s+\w+\s+)?)\s*""" +
                """(?:\\?["`'\[]?main\\?["`'\]]?\s*\.\s*)?\\?["`'\[]?(?:favourites|vod_my_list)(?!\w)""",
            RegexOption.IGNORE_CASE,
        )

        /** One entry per match: the text of its line, whitespace collapsed. */
        fun matchedLines(source: String): List<String> = (mentions.findAll(source) + sql.findAll(source)).map { m ->
            val start = source.lastIndexOf('\n', m.range.first) + 1
            val end = source.indexOf('\n', m.range.first).let { if (it < 0) source.length else it }
            source.substring(start, end).replace(Regex("""\s+"""), " ").trim()
        }.toList()
    }
}
