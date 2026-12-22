package io.github.loopholetv.setup

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.loopholetv.backup.BackupFile
import io.github.loopholetv.backup.BackupRead
import io.github.loopholetv.data.parental.KidsKit
import io.github.loopholetv.data.parental.PinHasher
import io.github.loopholetv.data.repo.LocalM3uOpener
import io.github.loopholetv.data.settings.AppSettings
import io.github.loopholetv.data.settings.ParentalSettings
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.SecureRandom
import java.time.Instant

/**
 * A PIN that arrives with a copied setup or a restored backup, on a TV with none, makes a Kids-flagged profile in use
 * Kids at once. Real lock and session; nothing here refreshes the session by hand.
 */
@RunWith(RobolectricTestRunner::class)
class ImportedPinStartsKidsTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var kit: KidsKit
    private val resolver get() = ApplicationProvider.getApplicationContext<Context>().contentResolver

    @Before fun setUp() {
        kit = KidsKit(tmp.root)
        kit.withLockedPin()
    }

    @After fun tearDown() = kit.close()

    /** A TV with no PIN whose profile in use is flagged Kids. */
    private fun noPinInAKidsFlaggedProfile() = runBlocking {
        val kid = kit.make("Kid", kids = true)
        kit.lock.removeAll()
        kit.lock.startLocked()
        kit.session.load()
        kit.session.switchTo(kid)
        assertFalse(kit.session.isKids.value)
        assertFalse(kit.session.kidsAtExit.value)
    }

    private fun importer() = SetupImporter(
        kit.db, kit.store, LocalM3uOpener(resolver, File(tmp.root, "sources")), profiles = kit.repo,
        startLocked = kit.lock::startLocked, lockForImport = kit.lock::lockForImport,
        activeProfile = { kit.session.activeId.value }, isKids = { kit.session.isKids.value },
        kidsAtExit = { kit.session.kidsAtExit.value },
        refreshKids = kit.session::refresh,
    )

    private fun bundleWithAPin(): SetupBundle {
        val salt = PinHasher.newSalt()
        val settings = AppSettings(parental = ParentalSettings(pinHash = PinHasher.hash(KidsKit.PIN, salt), pinSalt = salt))
        return SetupBundle(fromName = "Den", playlists = emptyList(), favourites = emptyList(), settings = SetupSettings.from(settings))
    }

    private fun assertKidsOnAtOnce() {
        assertTrue(kit.session.isKids.value)
        assertTrue(kit.session.kidsAtExit.value)
        assertTrue(runBlocking { kit.store.current().kidsAtExit })
    }

    @Test fun aPinBroughtByCopySetupTurnsKidsOnAtOnce() {
        noPinInAKidsFlaggedProfile()
        assertTrue(runBlocking { importer().import(bundleWithAPin()) } is SetupImportResult.Ok)
        assertKidsOnAtOnce()
    }

    @Test fun aPinBroughtByARestoreTurnsKidsOnAtOnce() {
        noPinInAKidsFlaggedProfile()
        val out = ByteArrayOutputStream()
        BackupFile.write(out, bundleWithAPin(), Instant.parse("2026-12-22T10:00:00Z"), "Den", null, SecureRandom(), 100_000)
        val contents = BackupFile.read(out.toByteArray().inputStream(), null, LocalM3uOpener(resolver, File(tmp.root, "staged"))::newTemp)
        assertTrue(runBlocking { importer().import((contents as BackupRead.Contents).bundle) } is SetupImportResult.Ok)
        assertKidsOnAtOnce()
        assertEquals(kit.session.activeId.value, runBlocking { kit.repo.rowsNow().single { it.name == "Kid" }.id.let { io.github.loopholetv.data.profile.ProfileId.parse(it)!! } })
    }
}
