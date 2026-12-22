package io.github.loopholetv.backup

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.emptyPreferences
import androidx.test.core.app.ApplicationProvider
import io.github.loopholetv.data.db.AppDatabase
import io.github.loopholetv.data.db.ChannelRef
import io.github.loopholetv.data.db.PlaylistEntity
import io.github.loopholetv.data.db.PlaylistType
import io.github.loopholetv.data.db.ProfileEntity
import io.github.loopholetv.data.db.highestStamp
import io.github.loopholetv.data.db.inMemoryDb
import io.github.loopholetv.data.profile.ProfileId
import io.github.loopholetv.data.profile.ProfileMerger
import io.github.loopholetv.data.profile.ProfileRepository
import io.github.loopholetv.data.profile.ProfilesSignal
import io.github.loopholetv.data.repo.LocalM3uOpener
import io.github.loopholetv.data.settings.SettingsStore
import io.github.loopholetv.setup.SetupExporter
import io.github.loopholetv.setup.SetupImportResult
import io.github.loopholetv.setup.SetupImporter
import io.github.loopholetv.sync.SyncClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.SecureRandom
import java.time.Instant

/** What a restored backup does to the profiles a TV already has. */
@RunWith(RobolectricTestRunner::class)
class BackupRestoreProfilesTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dbs = ArrayList<AppDatabase>()
    private val nowMs = 1_700_000_000_000L
    private val oldStamp = (nowMs - 10_000) shl 16
    private val ann = ProfileId.parse("0123456789abcdef")!!
    private val bob = ProfileId.parse("fedcba9876543210")!!
    private val cat = ProfileId.parse("aaaaaaaaaaaaaaaa")!!
    private val url = "http://m3u.example.test/list.m3u"

    @After fun tearDown() {
        dbs.forEach { it.close() }
        scope.cancel()
    }

    private val resolver get() = ApplicationProvider.getApplicationContext<Context>().contentResolver

    private inner class Tv(val id: String) {
        val db = inMemoryDb().also { dbs += it }
        val settings = SettingsStore(
            PreferenceDataStoreFactory.create(
                corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
                scope = scope,
            ) { File(tmp.root, "$id/settings.preferences_pb") },
        )
        val files = LocalM3uOpener(resolver, File(tmp.root, "$id/sources"))
        val repo = ProfileRepository(
            db, SyncClock({ id }, { nowMs }, { db.highestStamp() }), { true }, ProfilesSignal(), SecureRandom(), now = { nowMs },
        )

        fun importer() = SetupImporter(
            db, settings, files, profiles = repo, merger = ProfileMerger(db, repo, { nowMs }), nowMs = { nowMs },
        )

        fun playlist(): Long = runBlocking {
            db.playlistDao().insert(
                PlaylistEntity(
                    name = "List", type = PlaylistType.M3U, url = url, xtreamServer = null, xtreamUser = null, xtreamPass = null,
                    epgUrlsFromSource = "", manualEpgUrl = null, lastRefreshedAt = null, lastError = null,
                ),
            )
        }

        fun profile(id: ProfileId, name: String, kids: Boolean = false) = runBlocking {
            db.profileDao().upsert(ProfileEntity(id.value, name, 1, kids, false, oldStamp, "tv-a", 1L, null))
        }

        fun favourite(id: ProfileId, playlist: Long, key: String, at: Long) = runBlocking {
            db.favouriteDao().add(id.value, ChannelRef(playlist, key), Instant.ofEpochMilli(at))
        }

        fun keys(id: ProfileId): List<String> = runBlocking {
            db.setupDao().favourites().filter { it.profileId == id.value }.sortedBy { it.position }.map { it.channelKey }
        }

        fun liveIds(): List<String> = runBlocking { db.setupDao().liveProfiles().map { it.id } }
    }

    private fun restore(bytes: ByteArray, onto: Tv) {
        val contents = BackupFile.read(bytes.inputStream(), null, onto.files::newTemp)
        val result = runBlocking { onto.importer().import((contents as BackupRead.Contents).bundle) }
        assertTrue(result is SetupImportResult.Ok)
    }

    @Test fun aV2BackupRestoresIntoMain() {
        val fixture = javaClass.classLoader!!.getResourceAsStream("fixtures/backup/bundle2.loophole")!!.readBytes()
        val target = Tv("dst")
        target.profile(ann, "Ann")
        val old = target.playlist()
        target.favourite(ann, old, "ann-key", 1)
        target.favourite(ProfileId.MAIN, old, "main-old", 2)
        val before = runBlocking { target.db.profileDao().allOnce() }

        restore(fixture, target)

        // The fixture's favourite is the original profile's; no profile record is touched.
        assertEquals(1, target.keys(ProfileId.MAIN).size)
        assertFalse(target.keys(ProfileId.MAIN).contains("main-old"))
        assertEquals(before, runBlocking { target.db.profileDao().allOnce() })
    }

    @Test fun aV3BackupRestoresOnATvWithADifferentProfileList() {
        val source = Tv("src")
        source.profile(ann, "Ann")
        source.profile(bob, "Bob")
        val sp = source.playlist()
        source.favourite(ProfileId.MAIN, sp, "m1", 1)
        source.favourite(ann, sp, "a1", 2)
        source.favourite(bob, sp, "b1", 3)
        val out = ByteArrayOutputStream()
        val bundle = runBlocking { SetupExporter(source.db, source.settings, source.files).export("Den").bundle }
        BackupFile.write(out, bundle, Instant.parse("2026-12-22T10:00:00Z"), "Den", null, SecureRandom(), 100_000)

        val target = Tv("dst")
        target.profile(ann, "Anna")
        target.profile(cat, "Cat")
        val tp = target.playlist()
        target.favourite(ProfileId.MAIN, tp, "main-old", 1)
        target.favourite(ann, tp, "ann-old", 2)
        target.favourite(cat, tp, "cat-keeps", 3)

        restore(out.toByteArray(), target)

        // The profiles the backup names are replaced per the backup; the other keeps its data.
        assertEquals(listOf("m1"), target.keys(ProfileId.MAIN))
        assertEquals(listOf("a1"), target.keys(ann))
        assertEquals(listOf("b1"), target.keys(bob))
        assertEquals(listOf("cat-keeps"), target.keys(cat))
        assertEquals(setOf("main", ann.value, bob.value, cat.value), target.liveIds().toSet())
        assertEquals("Ann", runBlocking { target.db.profileDao().get(ann.value)!!.name })
    }
}
