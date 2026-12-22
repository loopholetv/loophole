package io.github.loopholetv.ui.profile

import androidx.activity.ComponentActivity
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.emptyPreferences
import io.github.loopholetv.data.db.AppDatabase
import io.github.loopholetv.data.db.inMemoryDb
import io.github.loopholetv.data.profile.CreateResult
import io.github.loopholetv.data.profile.ProfileId
import io.github.loopholetv.data.profile.ProfileRepository
import io.github.loopholetv.data.profile.ProfileSession
import io.github.loopholetv.data.profile.ProfilesSignal
import io.github.loopholetv.data.settings.SettingsStore
import io.github.loopholetv.sync.SyncClock
import io.github.loopholetv.ui.nav.StartSlot
import io.github.loopholetv.ui.theme.LoopholeTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.SecureRandom

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-mdpi")
class ProfilePickerScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var db: AppDatabase
    private lateinit var repo: ProfileRepository
    private lateinit var session: ProfileSession
    private var tick = 1L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Before fun setUp() {
        db = inMemoryDb()
        val store = SettingsStore(
            PreferenceDataStoreFactory.create(
                corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }, scope = scope,
            ) { File(tmp.root, "s.preferences_pb") },
        )
        repo = ProfileRepository(db, SyncClock({ "n" }, { 1_000L }, { db.profileDao().maxStamp() }), { true }, ProfilesSignal(), SecureRandom(), now = { tick++ })
        session = ProfileSession(repo, store, { true }, scope)
        runBlocking { session.load() }
    }

    @After fun tearDown() {
        scope.cancel()
        db.close()
    }

    private fun make(name: String, kids: Boolean = false) = runBlocking { (repo.create(name, 1, kids) as CreateResult.Created).id }

    private fun show(onPicked: () -> Unit = {}, confirmExit: Boolean = false): ProfilePickerViewModel {
        val vm = ProfilePickerViewModel(session, repo, { StartSlot(null) }, ProfileId.MAIN, { false }, {}, null)
        compose.setContent { LoopholeTheme { ProfilePickerScreen(vm, confirmExit, onPicked) } }
        val want = runBlocking { repo.liveNow().size }
        compose.waitUntil(10_000) { vm.state.value.entries.size == want }
        compose.waitForIdle()
        return vm
    }

    @Test fun tagsAndNamesShow() {
        make("Anna", kids = true)
        show()
        compose.onNodeWithText("Who's watching?").assertExists()
        compose.onNodeWithText("Main").assertExists()
        compose.onNodeWithText("Anna").assertExists()
        compose.onNodeWithText("Kids").assertExists()
    }

    @Test fun twoRowsAboveFourProfiles() {
        listOf("A1", "B2", "C3", "D4").forEach { make(it) }
        show()
        // Main has the focus and is drawn larger, so rows are compared on tiles that are not.
        val top = compose.onNodeWithText("A1").getUnclippedBoundsInRoot().top
        assertEquals("four share a row", top, compose.onNodeWithText("C3").getUnclippedBoundsInRoot().top)
        assertTrue("the fifth starts the next", compose.onNodeWithText("D4").getUnclippedBoundsInRoot().top > top)
    }

    @Test fun okPicksAndDpadMoves() {
        val anna = make("Anna")
        var picked = 0
        show(onPicked = { picked++ })
        compose.onNodeWithText("Main").assertIsFocused()
        compose.onNodeWithText("Main").performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithText("Anna").assertIsFocused()
        compose.onNodeWithText("Anna").performKeyInput { pressKey(Key.DirectionCenter) }
        val deadline = System.currentTimeMillis() + 10_000
        while (picked == 0 && System.currentTimeMillis() < deadline) {
            compose.waitForIdle()
            Thread.sleep(50)
        }
        assertEquals(1, picked)
        assertEquals(anna, session.activeId.value)
    }

    @Test fun confirmExitBackAppliesOnThePicker() {
        show(confirmExit = true)
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        assertTrue("first Back only warns", !compose.activity.isFinishing)
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        assertTrue(compose.activity.isFinishing)
    }
}
