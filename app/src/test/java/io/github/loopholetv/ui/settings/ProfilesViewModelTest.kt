package io.github.loopholetv.ui.settings

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.loopholetv.R
import io.github.loopholetv.data.parental.KidsKit
import io.github.loopholetv.data.profile.ProfileId
import io.github.loopholetv.data.profile.ProfileRepository
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.sync.ProfileRecord
import io.github.loopholetv.ui.MainDispatcherRule
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ProfilesViewModelTest {
    @get:Rule val tmp = TemporaryFolder()
    @get:Rule val main = MainDispatcherRule()

    private lateinit var kit: KidsKit

    @Before fun setUp() {
        kit = KidsKit(tmp.newFolder())
    }

    @After fun tearDown() {
        main.clear()
        kit.close()
    }

    private fun vm(label: String = "Main", active: ProfileId = ProfileId.MAIN): ProfilesViewModel = main.keep(
        ProfilesViewModel(
            repo = kit.repo,
            active = active,
            settings = kit.store.settings,
            markHintShown = { kit.store.update { it.copy(profilesHintShown = true) } },
            originalLabel = { label },
        ),
    ).also { model -> runBlocking { withTimeout(10_000) { model.state.first { it.loaded } } } }

    private fun res(id: Int, vararg args: Any) = UiText.Res(id, args.toList())

    private fun hint(model: ProfilesViewModel, expected: Boolean) = runBlocking { withTimeout(10_000) { model.state.first { it.hint == expected } }.hint }

    private fun settle(model: ProfilesViewModel, rows: Int) = runBlocking { withTimeout(10_000) { model.state.first { it.rows.size == rows } } }

    @Test fun aFreshHouseListsTheOriginalOnly() {
        val ui = vm().state.value
        assertEquals(1, ui.rows.size)
        val main = ui.rows.single()
        assertTrue(main.isOriginal && main.isActive)
        assertNull(main.name)
        assertFalse(main.canDelete)
        assertFalse(ui.atLimit)
    }

    @Test fun addingCreatesTheProfileAndItShowsAtOnce() = runBlocking {
        val model = vm()
        assertNull(model.create("  Ann ", 3, false))
        val ui = settle(model, 2)
        assertEquals(listOf(null, "Ann"), ui.rows.map { it.name })
        assertEquals(3, ui.rows[1].colour)
        assertTrue(ui.rows[1].canDelete)
    }

    @Test fun refusedNamesSayTheirOwnReason() = runBlocking {
        val model = vm()
        assertEquals(res(R.string.profile_name_empty_value), model.create("   ", 0, false))
        assertEquals(UiText.Plural(R.plurals.backup_password_max, 20), model.create("a".repeat(21), 0, false))
        assertEquals(UiText.Plural(R.plurals.backup_password_max, 20), model.create("a".repeat(70), 0, false))
        assertEquals(res(R.string.profile_name_characters_value), model.create("An\u202Ena", 0, false))
        assertEquals(res(R.string.profile_name_characters_value), model.create("An\u200Bna", 0, false))
        assertEquals(res(R.string.profile_name_characters_value), model.create("An\tna", 0, false))
        assertEquals(1, kit.repo.liveNow().size)
        assertNull(model.create("Ann", 0, false))
        assertEquals(res(R.string.profile_name_taken_value), model.create("ann", 1, false))
        // The unrenamed original answers to its shown name.
        assertEquals(res(R.string.profile_name_taken_value), model.create("Main", 1, false))
    }

    @Test fun renameSaysItsReasonsToo() = runBlocking {
        val model = vm()
        model.create("Ann", 0, false)
        val ann = kit.repo.liveNow().last().id
        assertEquals(res(R.string.profile_name_taken_value), model.rename(ann, " MAIN "))
        assertEquals(res(R.string.profile_name_characters_value), model.rename(ann, "Zero​width"))
        assertEquals(res(R.string.profile_name_empty_value), model.rename(ann, ""))
        assertNull(model.rename(ann, "Anna"))
        assertEquals("Anna", kit.repo.liveNow().last().name)
        // Renaming the original gives it a name of its own.
        assertNull(model.rename(ProfileId.MAIN, "Dad"))
        assertEquals("Dad", kit.repo.liveNow().first().name)
    }

    @Test fun anEmojiFamilyIsAcceptedAsAName() = runBlocking {
        val model = vm()
        val family = "👨‍👩‍👧"
        assertNull(model.create(family, 0, false))
        assertEquals(family, kit.repo.liveNow().last().name)
    }

    @Test fun addingStopsAtEightWithTheReason() = runBlocking {
        val model = vm()
        repeat(ProfileRepository.MAX_CREATED - 1) { assertNull(model.create("P$it", it, false)) }
        val ui = settle(model, ProfileRepository.MAX_CREATED)
        assertTrue(ui.atLimit)
        assertEquals(UiText.Plural(R.plurals.profile_add_limit_value, ProfileRepository.MAX_CREATED), model.create("One more", 0, false))
        assertEquals(ProfileRepository.MAX_CREATED, kit.repo.liveNow().size)
    }

    @Test fun kidsWithNoPinSaysSetAPinFirstAndChangesNothing() = runBlocking {
        val model = vm()
        model.create("Ann", 0, false)
        val ann = kit.repo.liveNow().last().id
        assertEquals(res(R.string.profile_kids_set_pin_first_value), model.setKids(ann, true))
        assertFalse(kit.repo.liveNow().last().kids)
        assertEquals(res(R.string.profile_kids_set_pin_first_value), model.create("Kid", 2, true))
        assertEquals(2, kit.repo.liveNow().size)
        // Once a PIN exists the same request goes through.
        kit.lock.setPin(KidsKit.PIN)
        assertNull(model.setKids(ann, true))
        assertTrue(kit.repo.liveNow().last().kids)
        assertNull(model.create("Kid", 2, true))
    }

    @Test fun theLastNonKidsProfileCannotBeMadeKidsOrDeleted() = runBlocking {
        kit.lock.setPin(KidsKit.PIN)
        val model = vm()
        assertTrue(model.state.value.rows.single().isLastNonKids)
        assertEquals(res(R.string.profile_kids_last_nonkids_value), model.setKids(ProfileId.MAIN, true))
        model.create("Kid", 2, true)
        val ui = settle(model, 2)
        assertTrue(ui.rows[0].isLastNonKids)
        assertFalse(ui.rows[1].isLastNonKids)
        // A second grown-up profile frees the first.
        model.create("Grown", 4, false)
        val three = settle(model, 3)
        assertFalse(three.rows[0].isLastNonKids)
        assertNull(model.setKids(ProfileId.MAIN, true))
    }

    @Test fun deleteIsOfferedOnlyForTheOthers() = runBlocking {
        kit.lock.setPin(KidsKit.PIN)
        val model = vm()
        model.create("Kid", 2, true)
        model.create("Grown", 4, false)
        val ui = settle(model, 3)
        // The original, never; the kid, yes; the second grown-up, yes while the original is not Kids either.
        assertEquals(listOf(false, true, true), ui.rows.map { it.canDelete })
        // With the second grown-up in use, that one is not offered either.
        val other = vm(active = ui.rows[2].id)
        val moved = withTimeout(10_000) { other.state.first { it.rows.size == 3 } }
        assertEquals(listOf(false, true, false), moved.rows.map { it.canDelete })
        assertEquals(listOf(false, false, true), moved.rows.map { it.isActive })
    }

    @Test fun deleteRemovesTheRowsAndTheProfile() = runBlocking {
        val model = vm()
        model.create("Ann", 0, false)
        val ann = kit.repo.liveNow().last().id
        assertNull(model.delete(ann))
        assertEquals(1, settle(model, 1).rows.size)
        // The original cannot be deleted whatever is asked.
        assertEquals(res(R.string.profile_delete_unavailable_value), model.delete(ProfileId.MAIN))
        assertEquals(1, kit.repo.liveNow().size)
    }

    @Test fun twoProfilesWithOneNameShowTheSuffixOnTheLaterOne() = runBlocking {
        kit.lock.setPin(KidsKit.PIN)
        val model = vm()
        // Same name, different Kids flags: they never merge and one shows " (2)" on this TV. Typing the second here is
        // refused as taken; it can only come from a linked TV.
        model.create("Sam", 0, false)
        assertEquals(res(R.string.profile_name_taken_value), model.create("sam", 1, true))
        val now = System.currentTimeMillis()
        val kid = ProfileRecord(ProfileId.parse("0123456789abcdef")!!, "sam", 1, true, false, null, (now - 1_000) shl 16, "node-b")
        kit.repo.applyRemote(listOf(kid), now)
        val ui = settle(model, 3)
        assertEquals(listOf(false, false, true), ui.rows.map { it.needsSuffix })
    }

    @Test fun theNoteAboutMainShowsOnceAtTheFirstExtraProfile() = runBlocking {
        val model = vm()
        assertFalse(model.state.value.hint)
        model.create("Ann", 0, false)
        assertTrue(hint(model, true))
        assertTrue(kit.store.current().profilesHintShown)
        model.dismissHint()
        assertFalse(hint(model, false))
        // A second profile, and a new page later, show nothing more.
        model.create("Bob", 1, false)
        settle(model, 3)
        assertFalse(model.state.value.hint)
        val later = vm()
        assertFalse(later.state.value.hint)
        later.create("Cy", 2, false)
        settle(later, 4)
        assertFalse(later.state.value.hint)
    }

    @Test fun theNoteNeverShowsWhenTheHouseAlreadyHadMoreThanOneProfile() = runBlocking {
        kit.repo.create("Ann", 0, false)
        val model = vm()
        model.create("Bob", 1, false)
        assertFalse(model.state.value.hint)
    }

    @Test fun theStateNeverSpellsAName() = runBlocking {
        val model = vm()
        model.create("SecretName", 0, false)
        val ui = settle(model, 2)
        assertFalse("SecretName" in ui.toString())
        assertFalse("SecretName" in ui.rows.toString())
    }

    @Test fun nothingInThePagesOrTheViewModelLogsOrThrowsAName() {
        val root = listOf("src/main/java", "app/src/main/java").map(::File).first { it.isDirectory }
        for (name in listOf("ProfilesViewModel", "ProfilesPage", "ProfileEditorPage")) {
            val text = File(root, "io/github/loopholetv/ui/settings/$name.kt").readText()
            assertFalse("$name logs", Regex("""\bLog\.|println\(|Timber|logcat""").containsMatchIn(text))
            assertFalse("$name throws a name", Regex("""\b(error|require|throw)\b[^\n]*\$\{?name\b""").containsMatchIn(text))
        }
    }

    @Test fun deletingTheOriginalOrTheActiveProfileSaysItCannot() = runBlocking {
        val model = vm()
        assertEquals(res(R.string.profile_delete_unavailable_value), model.delete(ProfileId.MAIN))
        val ann = (kit.repo.create("Ann", 0, false) as io.github.loopholetv.data.profile.CreateResult.Created).id
        val inUse = vm(active = ann)
        assertEquals(res(R.string.profile_delete_unavailable_value), inUse.delete(ann))
        assertFalse(kit.repo.liveNow().none { it.id == ann })
    }

    @Test fun aNameOfBlanksOnlyIsRefusedAsHidden() = runBlocking {
        val model = vm()
        for (blank in listOf("\u3164", "\u115F\u1160", "\uFFA0", "\u2800\u2800", "\u2003\u2800", "\u200B")) {
            assertEquals(blank, res(R.string.profile_name_characters_value), model.create(blank, 0, false))
        }
        assertEquals(1, kit.repo.liveNow().size)
    }

    @Test fun theTypedCapNeverSplitsASurrogatePair() {
        val text = "a".repeat(127) + "\uD83D\uDC68"
        val cut = cutAtCodePoint(text, 128)
        assertEquals(127, cut.length)
        assertEquals(text, cutAtCodePoint(text, 129))
        assertEquals("abc", cutAtCodePoint("abc", 128))
    }

    @Test fun aProfileThatIsMissingAnswersNothingWentWrong() = runBlocking {
        val model = vm()
        val ghost = ProfileId.parse("0123456789abcdef")!!
        assertNull(model.rename(ghost, "Ann"))
        assertNull(model.setKids(ghost, true))
        assertNull(model.delete(ghost))
        assertNotNull(model.state.value)
    }
}
