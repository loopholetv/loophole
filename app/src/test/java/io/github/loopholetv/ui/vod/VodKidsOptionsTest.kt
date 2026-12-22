package io.github.loopholetv.ui.vod

import io.github.loopholetv.i18n.EnglishTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The film, show and category menus of a Kids profile. */
class VodKidsOptionsTest {
    private val calls = mutableListOf<String>()

    private val card = PosterModel(playlistId = 1, key = "k", title = "Film", logo = null, subtitle = null)

    private fun choices(
        row: VodRowModel,
        kids: Boolean,
        inMyList: Boolean = false,
        hasHidden: Boolean = true,
        lockAvailable: Boolean = true,
        card: PosterModel = this.card,
    ) = cardMenuChoices(
        texts = EnglishTexts, row = row, card = card, inMyList = inMyList, hasHidden = hasHidden, lockAvailable = lockAvailable,
        categoryLocked = { false }, kids = kids,
        onCancelReminder = { calls += "cancelReminder" }, onDismissContinue = { calls += "dismiss" }, onOpenPage = { calls += "open" },
        onSetInMyList = { calls += "myList($it)" }, onHideCategory = { calls += "hide($it)" }, onLockCategory = { c, l -> calls += "lock($c,$l)" },
        onShowHidden = { calls += "showHidden" },
    ).map { it.label }

    private val category = VodRowModel.Paged(title = io.github.loopholetv.i18n.UiText.Raw("Drama"), category = "Drama", items = kotlinx.coroutines.flow.emptyFlow())

    @Test fun kidsEditOptionsAreOnlyFavouriteAndMyList() {
        // A film, a show and a category card: the only row is My list.
        assertEquals(listOf("Add to My list"), choices(category, kids = true))
        assertEquals(listOf("Remove from My list"), choices(category, kids = true, inMyList = true))
        assertEquals(listOf("Add to My list"), choices(VodRowModel.Recent(io.github.loopholetv.i18n.UiText.Raw("Rows"), emptyList()), kids = true))
    }

    @Test fun aContinueCardKeepsItsOwnTwoEntriesAndAReminderCardItsCancel() {
        val continueRow = VodRowModel.Continue(io.github.loopholetv.i18n.UiText.Raw("Continue"), emptyList())
        assertEquals(
            listOf("Remove from Continue watching", "Open page", "Add to My list"),
            choices(continueRow, kids = true),
        )
        assertEquals(choices(continueRow, kids = false, hasHidden = false), choices(continueRow, kids = true))
        val reminder = card.copy(programme = ProgrammeTarget(1, 1, "k", 0L, io.github.loopholetv.i18n.UiText.Raw("20:00")))
        assertEquals(listOf("Cancel reminder"), choices(category, kids = true, card = reminder))
    }

    @Test fun aNonKidsCategoryMenuIsUnchanged() {
        assertEquals(
            listOf("Add to My list", "Hide category", "Lock category", "Show hidden categories"),
            choices(category, kids = false),
        )
        assertEquals(
            listOf("Add to My list"),
            choices(category, kids = false, hasHidden = false, lockAvailable = false).filter { "My list" in it },
        )
    }

    @Test fun aKidsMenuCannotHideLockOrShowACategory() {
        val labels = choices(category, kids = true)
        assertFalse(labels.any { "ide" in it || "ock" in it || "hidden" in it })
    }

    @Test fun theLockPillIsNotOfferedInKids() {
        assertTrue(lockPillOffered(unlocked = true, kids = false))
        assertFalse(lockPillOffered(unlocked = true, kids = true))
        assertFalse(lockPillOffered(unlocked = false, kids = false))
        assertFalse(lockPillOffered(unlocked = false, kids = true))
    }
}
