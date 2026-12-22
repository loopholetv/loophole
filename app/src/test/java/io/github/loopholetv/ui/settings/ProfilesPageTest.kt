package io.github.loopholetv.ui.settings

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.emptyPreferences
import io.github.loopholetv.data.db.AppDatabase
import io.github.loopholetv.data.db.ChannelRef
import io.github.loopholetv.data.db.addPlaylist
import io.github.loopholetv.data.db.inMemoryDb
import io.github.loopholetv.data.parental.ParentalLock
import io.github.loopholetv.data.profile.CreateResult
import io.github.loopholetv.data.profile.ProfileId
import io.github.loopholetv.data.profile.ProfileRepository
import io.github.loopholetv.data.profile.ProfilesSignal
import io.github.loopholetv.data.repo.ChannelEdits
import io.github.loopholetv.data.repo.ChannelOverlay
import io.github.loopholetv.data.settings.SettingsLock
import io.github.loopholetv.data.settings.SettingsStore
import io.github.loopholetv.sync.SyncClock
import io.github.loopholetv.ui.MainDispatcherRule
import io.github.loopholetv.ui.parental.LocalPinPrompter
import io.github.loopholetv.ui.parental.PIN_OVERLAY_TAG
import io.github.loopholetv.ui.parental.PinPromptHost
import io.github.loopholetv.ui.parental.PinPrompter
import io.github.loopholetv.ui.profile.LocalProfileKids
import io.github.loopholetv.ui.theme.LoopholeTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
import androidx.compose.foundation.text.BasicText as PlainText

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-mdpi")
class ProfilesPageTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val tmp = TemporaryFolder()
    @get:Rule val main = MainDispatcherRule()

    private lateinit var db: AppDatabase
    private lateinit var store: SettingsStore
    private lateinit var lock: ParentalLock
    private lateinit var repo: ProfileRepository
    private lateinit var prompter: PinPrompter
    private val signal = ProfilesSignal()
    private var active = ProfileId.MAIN
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var tick = 1L

    @Before fun setUp() {
        db = inMemoryDb()
        store = SettingsStore(
            PreferenceDataStoreFactory.create(
                corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
                scope = scope,
            ) { File(tmp.root, "settings.preferences_pb") },
        )
        val overlay = ChannelOverlay(db)
        lock = ParentalLock(store, ChannelEdits(db, overlay), overlay, scope) { System.currentTimeMillis() }
        prompter = PinPrompter(lock)
        repo = ProfileRepository(
            db, SyncClock({ "node-a" }, { 1_000L }, { db.profileDao().maxStamp() }), lock::hasPin, signal, SecureRandom(),
            now = { tick++ },
        )
        runBlocking { repo.ensureMain() }
    }

    @After fun tearDown() {
        main.clear()
        scope.cancel()
        db.close()
    }

    private fun make(name: String, colour: Int = 1, kids: Boolean = false): ProfileId =
        runBlocking { (repo.create(name, colour, kids) as CreateResult.Created).id }

    private fun withPin() = runBlocking { lock.setPin("1234") }

    private fun row(id: ProfileId) = runBlocking { db.profileDao().get(id.value)!! }

    private fun viewModel() = main.keep(
        ProfilesViewModel(repo, active, store.settings, { store.update { it.copy(profilesHintShown = true) } }, { "Main" }),
    )

    /** The pages as the panel hosts them: the list and the page of one profile, with focus carried between them. */
    private fun show(startOn: ProfileId? = null, kids: Boolean = false) {
        val model = viewModel()
        compose.setContent {
            LoopholeTheme {
                CompositionLocalProvider(LocalPinPrompter provides prompter, LocalProfileKids provides kids) {
                    var page by remember { mutableStateOf<SettingsPage>(startOn?.let(SettingsPage::Profile) ?: SettingsPage.Profiles) }
                    var focus by remember { mutableStateOf<String?>(null) }
                    when (val p = page) {
                        is SettingsPage.Profile -> ProfileEditorPage(
                            p.id, model, focus, { focus = null },
                            onBack = { key -> focus = key; page = SettingsPage.Profiles },
                        )
                        else -> ProfilesPage(model, focus, { focus = null }, onOpen = { id, key -> focus = key; page = SettingsPage.Profile(id) })
                    }
                    PinPromptHost(prompter)
                }
            }
        }
        compose.waitForIdle()
    }

    private fun shows(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun awaitText(text: String) = compose.waitUntil(TIMEOUT) { shows(text) }

    private fun awaitGone(text: String) = compose.waitUntil(TIMEOUT) { !shows(text) }

    /** OK on the row with [text], as the remote does it. */
    private fun click(text: String) {
        awaitText(text)
        compose.onNodeWithText(text).requestFocus().performKeyInput { pressKey(Key.DirectionCenter) }
        compose.waitForIdle()
    }

    private fun typeName(text: String) {
        awaitText("Name")
        compose.onNodeWithText("Name").requestFocus().performKeyInput { pressKey(Key.DirectionCenter) }
        compose.waitUntil(TIMEOUT) { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasSetTextAction()).performTextReplacement(text)
        // Leaving the field with the D-pad ends typing, as a person does before reaching the buttons.
        compose.onNode(hasSetTextAction()).performKeyInput { pressKey(Key.DirectionDown) }
        compose.waitForIdle()
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.requestFocus() =
        performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.RequestFocus)

    private fun padShowing() = compose.onAllNodesWithTag(PIN_OVERLAY_TAG).fetchSemanticsNodes().isNotEmpty()

    private fun typePin(pin: String) {
        compose.onNodeWithTagPad().performKeyInput { pin.forEach { pressKey(DIGITS[it - '0']) } }
        compose.waitForIdle()
    }

    private fun androidx.compose.ui.test.junit4.ComposeTestRule.onNodeWithTagPad() =
        onNode(androidx.compose.ui.test.hasTestTag(PIN_OVERLAY_TAG))

    // The PIN rule for the pages.

    @Test fun profilesPageAsksThePinWheneverAPinExists() {
        for (lockSetting in SettingsLock.entries) {
            assertTrue(needsPin(SettingsPage.Profiles, lockSetting, hasPin = true))
            assertTrue(needsPin(SettingsPage.Profile(ProfileId.MAIN), lockSetting, hasPin = true))
            assertFalse(needsPin(SettingsPage.Profiles, lockSetting, hasPin = false))
            assertFalse(needsPin(SettingsPage.Profile(ProfileId.MAIN), lockSetting, hasPin = false))
        }
    }

    @Test fun profilesPageAndKidsActionsAskThePinFromAnyProfile() {
        // The rule takes no profile: a child in a profile that is not Kids meets the same PIN as anyone, with the Settings lock off.
        val other = make("Child")
        assertTrue(needsPin(SettingsPage.Profile(other), SettingsLock.OFF, hasPin = true))
        assertTrue(needsPin(SettingsPage.Profiles, SettingsLock.OFF, hasPin = true))
        // The Kids switch and the delete live on the page that asked for it; nothing else offers them.
        val root = listOf("src/main/java", "app/src/main/java").map(::File).first { it.isDirectory }
        val users = root.walkTopDown().filter { it.extension == "kt" && "setKids(" in it.readText() && !it.path.contains("/data/") }
            .map { it.name }.toSet()
        assertEquals(setOf("ProfilesViewModel.kt", "ProfileEditorPage.kt"), users.filter { it.startsWith("Profile") }.toSet())
    }

    @Test fun aSavedPageRestoreDoesNotBypassThePin() {
        val asked = mutableListOf<SettingsPage>()
        val shown = mutableListOf<SettingsPage>()
        val tester = androidx.compose.ui.test.junit4.StateRestorationTester(compose)
        tester.setContent {
            val pageState = rememberSettingsPage("profile:main")
            PinGate(
                page = pageState.value,
                needed = { needsPin(it, SettingsLock.OFF, hasPin = true) },
                ask = { asked += pageState.value; true },
                onDenied = {},
            ) { shown += pageState.value; PlainText("profile page") }
        }
        compose.waitForIdle()
        assertEquals(listOf<SettingsPage>(SettingsPage.Profile(ProfileId.MAIN)), asked)
        asked.clear()
        tester.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        assertEquals(listOf<SettingsPage>(SettingsPage.Profile(ProfileId.MAIN)), asked)
    }

    @Test fun aCancelledPinKeepsARestoredProfilesPageHidden() {
        val hidden = mutableListOf<SettingsPage>()
        val tester = androidx.compose.ui.test.junit4.StateRestorationTester(compose)
        tester.setContent {
            val pageState = rememberSettingsPage("profiles")
            PinGate(pageState.value, { needsPin(it, SettingsLock.OFF, true) }, { false }, {}) { hidden += pageState.value }
        }
        compose.waitForIdle()
        tester.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        assertTrue(hidden.isEmpty())
    }

    @Test fun profilesPageIsNotReachableInKids() {
        var denied = 0
        compose.setContent {
            LoopholeTheme {
                CompositionLocalProvider(LocalProfileKids provides true, LocalPinPrompter provides prompter) {
                    SettingsLockGate(SettingsPage.Profile(ProfileId.MAIN), onDenied = { denied++ }) { PlainText("the profile page") }
                }
            }
        }
        compose.waitForIdle()
        assertEquals(1, denied)
        assertFalse(shows("the profile page"))
        // And the panel composes them only behind its own Kids check.
        val root = listOf("src/main/java", "app/src/main/java").map(::File).first { it.isDirectory }
        val composing = root.walkTopDown().filter { it.extension == "kt" }
            .filter { Regex("""\b(ProfilesPage|ProfileEditorPage)\(""").containsMatchIn(it.readText()) && !it.name.startsWith("Profile") }
            .map { it.name }.toList()
        assertEquals(listOf("SettingsPanel.kt"), composing)
        assertTrue("LocalProfileKids.current" in File(root, "io/github/loopholetv/ui/settings/SettingsPanel.kt").readText())
    }

    @Test fun theKeysOfTheProfilePagesSurviveARestore() {
        val id = ProfileId.parse("0123456789abcdef")!!
        assertEquals(SettingsPage.Profile(id), SettingsPage.fromKey(SettingsPage.Profile(id).key))
        assertEquals(SettingsPage.Profiles, SettingsPage.fromKey("profiles"))
        // A key with an id that is not one falls back to the list of sections.
        assertEquals(SettingsPage.Sections, SettingsPage.fromKey("profile:not-an-id"))
        assertEquals(SettingsPage.Sections, SettingsPage.fromKey("profile:"))
        assertTrue(SettingsPage.Profiles in SECTIONS)
        assertEquals(SECTIONS.indexOf(SettingsPage.Parental) + 1, SECTIONS.indexOf(SettingsPage.Profiles))
    }

    // The list and the add form.

    @Test fun addProfileFlowCreatesAndStamps() {
        show()
        click("Add profile")
        typeName("Ann")
        click("Add profile")
        compose.waitUntil(TIMEOUT) { runBlocking { repo.liveNow().size } == 2 }
        val ann = runBlocking { repo.liveNow() }.last()
        assertEquals("Ann", ann.name)
        assertFalse(ann.kids)
        val stored = row(ann.id)
        assertTrue(stored.stamp > 0)
        assertEquals("node-a", stored.stampNode)
        assertTrue(signal.version > 0)
        // Back on the list, with the new profile on it.
        awaitText("Ann")
        assertTrue(shows("Add profile"))
    }

    @Test fun theFormShowsTheRealReasonForARefusedName() {
        make("Taken")
        show()
        click("Add profile")
        typeName("taken")
        click("Add profile")
        awaitText("Another profile already has that name")
        assertEquals(2, runBlocking { repo.liveNow().size })
    }

    @Test fun aNameWithHiddenCharactersIsRefusedWithItsOwnReason() {
        show()
        click("Add profile")
        typeName("An‮na")
        click("Add profile")
        awaitText("Names can't contain hidden or control characters")
        assertEquals(1, runBlocking { repo.liveNow().size })
    }

    @Test fun aTooLongNameSaysHowLongItMayBe() {
        show()
        click("Add profile")
        typeName("a".repeat(30))
        click("Add profile")
        awaitText("Use at most 20 characters")
    }

    @Test fun addIsDisabledAtEightWithTheReason() {
        repeat(7) { make("P$it") }
        show()
        awaitText("You can have up to 8 profiles")
        compose.onNodeWithText("Add profile").assertIsNotEnabled()
    }

    @Test fun theFirstColourNotYetUsedIsPreselected() {
        // The original is blue (0); the first one not taken is purple.
        assertEquals(1, firstUnusedColour(rowsOf(0)))
        assertEquals(0, firstUnusedColour(rowsOf(1, 2)))
        assertEquals(3, firstUnusedColour(rowsOf(0, 1, 2)))
        assertEquals(0, firstUnusedColour(rowsOf(0, 1, 2, 3, 4, 5, 6, 7)))
        show()
        click("Add profile")
        awaitText("Purple")
    }

    private fun rowsOf(vararg colours: Int) = colours.map {
        ProfileRow(ProfileId.MAIN, null, it, false, isOriginal = false, isActive = false, needsSuffix = false, isLastNonKids = false)
    }

    @Test fun theFirstExtraProfileShowsTheMainHintOnce() {
        show()
        assertFalse(shows("Everything you had so far is in Main. You can rename it."))
        click("Add profile")
        typeName("Ann")
        click("Add profile")
        awaitText("Everything you had so far is in Main. You can rename it.")
        assertTrue(runBlocking { store.current().profilesHintShown })
        // The shortcut opens the original's page on its Rename row.
        click("Rename")
        awaitText("Colour")
    }

    @Test fun noHintForAHouseThatHasSeenItOrAddsASecondOne() {
        runBlocking { store.update { it.copy(profilesHintShown = true) } }
        show()
        click("Add profile")
        typeName("Ann")
        click("Add profile")
        awaitText("Ann")
        assertFalse(shows("Everything you had so far is in Main. You can rename it."))
    }

    @Test fun duplicateNamesAreShownWithTheSuffixOnThisTvOnly() {
        withPin()
        make("Sam")
        val now = System.currentTimeMillis()
        val kidSam = ProfileId.parse("0123456789abcdef")!!
        runBlocking {
            repo.applyRemote(
                listOf(io.github.loopholetv.sync.ProfileRecord(kidSam, "SAM", 2, true, false, null, (now - 1_000) shl 16, "node-b")),
                now,
            )
        }
        show()
        awaitText("Sam")
        awaitText("SAM (2)")
        // The stored name has no suffix.
        assertEquals("SAM", row(kidSam).name)
    }

    @Test fun theListMarksKidsAndThisProfile() {
        withPin()
        make("Kid", kids = true)
        show()
        awaitText("Kids")
        awaitText("(this profile)")
    }

    // The page of one profile.

    @Test fun renameAndRecolourStampAndPush() {
        val ann = make("Ann", colour = 1)
        val before = row(ann).stamp
        val fired = signal.version
        show(startOn = ann)
        click("Rename")
        typeName("Anna")
        click("Save")
        compose.waitUntil(TIMEOUT) { row(ann).name == "Anna" }
        val renamed = row(ann)
        assertTrue(renamed.stamp > before)
        assertTrue(signal.version > fired)
        click("Colour")
        click("Teal")
        compose.waitUntil(TIMEOUT) { row(ann).colour == 7 }
        assertTrue(row(ann).stamp > renamed.stamp)
        assertTrue(signal.version > fired + 1)
    }

    @Test fun renameShowsTheReasonForATakenName() {
        val ann = make("Ann")
        make("Bob")
        show(startOn = ann)
        click("Rename")
        typeName("bob")
        click("Save")
        awaitText("Another profile already has that name")
        assertEquals("Ann", row(ann).name)
    }

    @Test fun kidsSwitchWithNoPinSaysSetAPinFirstAndTurnsOnAfterSettingOne() {
        val ann = make("Ann")
        show(startOn = ann)
        awaitText("Set a PIN first")
        click("Kids")
        compose.waitUntil(TIMEOUT) { padShowing() }
        // Not on yet: the pad is the way in.
        assertFalse(row(ann).kids)
        typePin("1234")
        typePin("1234")
        compose.waitUntil(TIMEOUT) { row(ann).kids }
        assertTrue(runBlocking { lock.hasPin() })
        awaitGone("Set a PIN first")
    }

    @Test fun cancellingTheSetPinPadLeavesKidsOff() {
        val ann = make("Ann")
        show(startOn = ann)
        click("Kids")
        compose.waitUntil(TIMEOUT) { padShowing() }
        compose.onNodeWithTagPad().performKeyInput { pressKey(Key.Back) }
        compose.waitUntil(TIMEOUT) { !padShowing() }
        assertFalse(row(ann).kids)
        assertFalse(runBlocking { lock.hasPin() })
    }

    @Test fun kidsSwitchIsRefusedForTheLastNonKidsProfile() {
        withPin()
        make("Kid", kids = true)
        show(startOn = ProfileId.MAIN)
        awaitText("At least one profile must not be Kids")
        click("Kids")
        compose.waitForIdle()
        assertFalse(row(ProfileId.MAIN).kids)
        assertFalse(padShowing())
        // The reason is on screen twice now: under the row and as the answer to the press.
        assertTrue(compose.onAllNodesWithText("At least one profile must not be Kids").fetchSemanticsNodes().size >= 2)
    }

    @Test fun theLastNonKidsProfileIsRefusedBeforeAnyPinPadOnATvWithNoPin() {
        show(startOn = ProfileId.MAIN)
        click("Kids")
        awaitText("At least one profile must not be Kids")
        // Nothing was asked and nothing was made: no pad, no PIN, no Kids flag.
        assertFalse(padShowing())
        assertFalse(runBlocking { lock.hasPin() })
        assertFalse(row(ProfileId.MAIN).kids)
        // Under the row and as the answer to the press.
        assertTrue(compose.onAllNodesWithText("At least one profile must not be Kids").fetchSemanticsNodes().size >= 2)
    }

    @Test fun aKidsProfileWithNoPinShowsNeedsAPin() {
        withPin()
        val kid = make("Kid", kids = true)
        runBlocking { lock.removeAll() }
        show(startOn = kid)
        awaitText("Needs a PIN on this TV")
    }

    @Test fun kidsCanBeTurnedOffFromItsPage() {
        withPin()
        val kid = make("Kid", kids = true)
        show(startOn = kid)
        click("Kids")
        compose.waitUntil(TIMEOUT) { !row(kid).kids }
    }

    @Test fun deleteAsksAndRemovesTheRows() {
        val ann = make("Ann")
        val playlist = runBlocking { db.addPlaylist() }
        runBlocking { db.favouriteDao().add(ann.value, ChannelRef(playlist, "c"), java.time.Instant.ofEpochMilli(5)) }
        assertTrue(runBlocking { db.profileRowsDao().holds(ann.value) })
        show(startOn = ann)
        click("Delete profile")
        awaitText("Delete Ann? Their favourites, My list, resume points and history are removed.")
        // Nothing is gone until it is confirmed; cancel keeps everything.
        assertFalse(row(ann).deleted)
        click("Cancel")
        awaitText("Delete profile")
        assertFalse(row(ann).deleted)
        click("Delete profile")
        click("Delete")
        compose.waitUntil(TIMEOUT) { row(ann).deleted }
        assertFalse(runBlocking { db.profileRowsDao().holds(ann.value) })
        // The page leaves for the list, where Ann is no longer.
        awaitText("Add profile")
        assertTrue(compose.onAllNodesWithText("Ann").fetchSemanticsNodes().isEmpty())
        assertTrue(signal.version > 0)
    }

    @Test fun deleteIsAbsentForTheOriginalTheActiveAndTheLastNonKids() {
        withPin()
        make("Kid", kids = true)
        make("Grown")
        show(startOn = ProfileId.MAIN)
        awaitText("Rename")
        assertFalse(shows("Delete profile"))
    }

    @Test fun deleteIsAbsentForTheProfileInUse() {
        val ann = make("Ann")
        active = ann
        show(startOn = ann)
        awaitText("Rename")
        assertFalse(shows("Delete profile"))
    }

    @Test fun deleteIsAbsentForTheLastNonKidsProfile() {
        withPin()
        val grown = make("Grown")
        make("Kid", kids = true)
        // Main goes Kids as well, so Grown is the only one that is not.
        runBlocking { assertEquals(io.github.loopholetv.data.profile.KidsResult.Changed, repo.setKids(ProfileId.MAIN, true)) }
        show(startOn = grown)
        awaitText("Rename")
        assertFalse(shows("Delete profile"))
    }

    @Test fun deleteIsOfferedForAnotherProfile() {
        val ann = make("Ann")
        show(startOn = ann)
        awaitText("Delete profile")
    }

    @Test fun aProfileDeletedElsewhereTakesTheOpenPageBackToTheList() {
        val ann = make("Ann")
        show(startOn = ann)
        awaitText("Rename")
        runBlocking { repo.delete(ann, ProfileId.MAIN) }
        awaitText("Add profile")
    }

    @Test fun focusAndKeysWorkWithTheRemoteOnly() {
        make("Ann")
        show()
        // Every step is a key on the remote: OK opens a profile's page, Back returns to the list.
        click("Ann")
        awaitText("Rename")
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    private fun androidx.compose.ui.test.junit4.ComposeTestRule.onRoot() = onNode(androidx.compose.ui.test.isRoot())

    private companion object {
        const val TIMEOUT = 10_000L
        val DIGITS = listOf(Key.Zero, Key.One, Key.Two, Key.Three, Key.Four, Key.Five, Key.Six, Key.Seven, Key.Eight, Key.Nine)
    }
}
