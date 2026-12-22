package io.github.loopholetv.ui.vod

import io.github.loopholetv.i18n.groupText
import io.github.loopholetv.i18n.episodeNameText
import io.github.loopholetv.i18n.Texts
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import io.github.loopholetv.R
import io.github.loopholetv.data.db.KeyRef
import io.github.loopholetv.data.tmdb.Genre
import io.github.loopholetv.data.vod.HiddenCategory
import io.github.loopholetv.data.vod.VodFilter
import io.github.loopholetv.i18n.rememberTexts
import io.github.loopholetv.i18n.resolve
import io.github.loopholetv.ui.common.ChannelOption
import io.github.loopholetv.ui.common.ChannelOptionsDialog
import io.github.loopholetv.ui.common.RequestFocusOnOpen
import io.github.loopholetv.ui.common.StopPlaybackOnResume
import io.github.loopholetv.ui.onboarding.PillButton
import io.github.loopholetv.ui.parental.LocalLockMarks
import io.github.loopholetv.ui.parental.LocalPinPrompter
import io.github.loopholetv.ui.parental.LockMarks
import io.github.loopholetv.ui.parental.Padlock
import io.github.loopholetv.ui.profile.LocalProfileKids
import io.github.loopholetv.ui.theme.Tokens

private const val GRID_COLUMNS = 6
private val CARD_GAP = 12.dp

/** The cards of one row, whether a fixed list or a paged one; a null card is still loading. */
private class RowCards(val count: Int, val peek: (Int) -> PosterModel?, val get: (Int) -> PosterModel?) {
    companion object {
        fun of(cards: List<PosterModel>) = RowCards(cards.size, cards::getOrNull, cards::getOrNull)
        fun of(items: LazyPagingItems<PosterModel>) = RowCards(
            items.itemCount,
            { if (it < items.itemCount) items.peek(it) else null },
            { if (it < items.itemCount) items[it] else null },
        )
    }
}

/**
 * Identifies one row by its kind as well as its title: a playlist category may be called "My list" or
 * "Continue watching" too, and must not be taken for the row of that name.
 */
internal fun rowId(row: VodRowModel): String = when (row) {
    is VodRowModel.Continue -> "fixed:continue"
    is VodRowModel.MyList -> "fixed:mylist"
    is VodRowModel.Recent -> "fixed:recent"
    is VodRowModel.Paged -> row.category?.let { "paged:$it" } ?: "paged-none"
    is VodRowModel.Grid -> "grid:${row.id}"
    VodRowModel.FilterButton -> FILTER_BUTTON_ROW
    is VodRowModel.FilterBar -> FILTER_BAR_ROW
}

private const val FILTER_BUTTON_ROW = "filter:button"
private const val FILTER_BAR_ROW = "filter:bar"

/** Identifies one card across rows (in the row [rowId]), so focus can return to it. */
internal fun cardId(rowId: String, card: PosterModel) = "$rowId\u0000${card.playlistId}\u0000${card.key}"

private fun RowCards.indexOf(rowId: String, id: String): Int =
    (0 until count).firstOrNull { i -> peek(i)?.let { cardId(rowId, it) } == id } ?: -1

/** The card a menu is open for, at [index] in [row]. */
private class MenuTarget(val row: VodRowModel, val index: Int, val card: PosterModel)

/** True once the row has shown real cards: a card still missing from it is gone, not just unloaded. */
private fun RowCards.hasLoaded(): Boolean = count > 0 && peek(0) != null

/**
 * The shared body of the Movies and Series screens: a column of rows of posters. OK on a Continue
 * watching card calls [onPlay], OK on any other card [onOpen]; a long OK opens the card's options.
 */
@Composable
internal fun VodBrowse(
    heading: String,
    vm: VodBrowseViewModel,
    onOpen: (playlistId: Long, key: String) -> Unit,
    onPlay: (VodPlay) -> Unit,
    onBack: () -> Unit,
    onOpenReminder: (ProgrammeTarget) -> Unit = {},
) {
    val prompter = LocalPinPrompter.current
    val rows by vm.rows.collectAsStateWithLifecycle()
    val hidden by vm.hidden.collectAsStateWithLifecycle()
    StopPlaybackOnResume()
    val allHidden by vm.allHidden.collectAsStateWithLifecycle()
    val myListKeys by vm.myListKeys.collectAsStateWithLifecycle()
    val filter by vm.filter.collectAsStateWithLifecycle()
    val genres by vm.genres.collectAsStateWithLifecycle()
    VodBrowseContent(
        heading = heading, rows = rows, hidden = hidden, allHidden = allHidden,
        onHideCategory = vm::hideCategory, onShowCategory = vm::showCategory,
        onLockCategory = { title, locked -> vm.lockCategory(title, locked, prompter::ensurePinThen) },
        onOpen = onOpen, onBack = onBack,
        myListKeys = myListKeys, onPlay = onPlay,
        onSetInMyList = vm::setInMyList, onDismissContinue = vm::dismissContinue,
        onOpenReminder = onOpenReminder, onCancelReminder = vm::cancelReminder,
        filter = filter, genres = genres, offersRuntime = vm.offersRuntime,
        onSetFilter = vm::setFilter, onClearFilter = vm::clearFilter,
    )
}

/**
 * What the screen shows, with its edits as callbacks (the part the screen tests drive). With no rows
 * and [allHidden], a note and a button to show the hidden categories take their place. [myListKeys]
 * says which cards' menus offer to remove them from My list rather than add them.
 */
@Composable
internal fun VodBrowseContent(
    heading: String,
    rows: List<VodRowModel>,
    hidden: List<HiddenCategory>,
    allHidden: Boolean = false,
    onHideCategory: (String) -> Unit,
    onShowCategory: (HiddenCategory) -> Unit,
    onOpen: (playlistId: Long, key: String) -> Unit,
    onBack: () -> Unit,
    /** Locks (true) or unlocks a category's titles; offered while locks are available. */
    onLockCategory: (title: String, locked: Boolean) -> Unit = { _, _ -> },
    lastOpenedSeed: String? = null,
    lastOpenedSlotSeed: Int = -1,
    myListKeys: Set<KeyRef> = emptySet(),
    onPlay: (VodPlay) -> Unit = {},
    onSetInMyList: (PosterModel, Boolean) -> Unit = { _, _ -> },
    onDismissContinue: (PosterModel) -> Unit = {},
    onOpenReminder: (ProgrammeTarget) -> Unit = {},
    onCancelReminder: (PosterModel) -> Unit = {},
    /** The Sort & filter choice the panel shows (the rows follow it a moment later). */
    filter: VodFilter = VodFilter(),
    genres: List<Genre> = emptyList(),
    offersRuntime: Boolean = true,
    onSetFilter: (VodFilter) -> Unit = {},
    onClearFilter: () -> Unit = {},
) {
    var lastOpened by rememberSaveable { mutableStateOf(lastOpenedSeed) }
    // The last opened card's place in its row: a Continue watching card may be gone on return.
    var lastSlot by rememberSaveable { mutableIntStateOf(lastOpenedSlotSeed) }
    // Where focus goes back to when the screen is entered again; spent once it has landed or is found gone.
    var restore by remember { mutableStateOf(lastOpened) }
    // The first row takes focus on a fresh entry, and again when the card to restore is gone.
    var wantsEntry by remember { mutableStateOf(lastOpened == null) }
    // The row a hidden category was in: when it has gone, the row now at its place takes focus.
    var hiddenFrom by remember { mutableStateOf<Pair<String, Int>?>(null) }
    var options by remember { mutableStateOf<MenuTarget?>(null) }
    val marks = LocalLockMarks.current
    val kids = LocalProfileKids.current
    var listingHidden by remember { mutableStateOf(false) }
    var panelOpen by rememberSaveable { mutableStateOf(false) }
    // The filter row ([FILTER_BUTTON_ROW] or [FILTER_BAR_ROW]) whose Sort & filter button takes focus once it is first.
    var filterFocus by remember { mutableStateOf<String?>(null) }
    val showNote = allHidden && rows.all { it is VodRowModel.FilterButton }
    val column = rememberLazyListState()
    val gridRow = rows.filterIsInstance<VodRowModel.Grid>().firstOrNull()
    val gridItems = gridRow?.items?.collectAsLazyPagingItems()
    val gridCards = gridItems?.let(RowCards::of)
    val gridRequesters = remember { HashMap<String, FocusRequester>() }

    BackHandler(onBack = onBack)

    val noteOpened: (VodRowModel, Int, PosterModel) -> Unit = { row, index, card ->
        lastOpened = cardId(rowId(row), card)
        lastSlot = index
    }
    val openPage: (VodRowModel, Int, PosterModel) -> Unit = { row, index, card ->
        noteOpened(row, index, card)
        onOpen(card.playlistId, card.key)
    }
    val open: (VodRowModel, Int, PosterModel) -> Unit = { row, index, card ->
        val play = card.play
        val programme = card.programme
        if (programme != null) {
            onOpenReminder(programme)
        } else if (row is VodRowModel.Continue && play != null) {
            noteOpened(row, index, card)
            onPlay(play)
        } else {
            openPage(row, index, card)
        }
    }
    val longClick: (VodRowModel, Int, PosterModel) -> Unit = { row, index, card -> options = MenuTarget(row, index, card) }
    val restoreFailed = { restore = null; wantsEntry = true }

    // The row that should take focus now, if any.
    val firstId = rows.firstOrNull()?.let(::rowId)
    val firstIsFilter = firstId == FILTER_BUTTON_ROW || firstId == FILTER_BAR_ROW
    val claimId: String? = when {
        // After Clear or the panel, the filter row expected next; the old one may still be showing.
        filterFocus != null && firstIsFilter -> firstId.takeIf { it == filterFocus }
        restore != null -> null
        // The note takes focus itself.
        showNote -> null
        hiddenFrom != null ->
            if (rows.any { rowId(it) == hiddenFrom?.first }) null
            else (rows.getOrNull(hiddenFrom!!.second) ?: rows.lastOrNull())?.let(::rowId)
        wantsEntry -> rows.firstOrNull()?.let(::rowId)
        else -> null
    }
    val claimed = { wantsEntry = false; hiddenFrom = null; filterFocus = null }
    val openPanel = { panelOpen = true }
    val clearFilter = {
        // Without the button (no key, no details) the first row takes focus instead.
        filterFocus = FILTER_BUTTON_ROW
        wantsEntry = true
        onClearFilter()
    }

    // Back from a film or show: scroll to the row that was open, as the row itself then finds the card.
    LaunchedEffect(rows.isNotEmpty(), gridCards?.count) {
        val id = restore ?: return@LaunchedEffect
        if (rows.isEmpty()) return@LaunchedEffect
        val key = id.substringBefore('\u0000')
        val at = rows.indexOfFirst { rowId(it) == key }
        if (at < 0) restoreFailed() else column.scrollToItem(lazyIndexOf(rows, at, gridCards))
    }
    // A card in the grid: its line scrolls into view, then it takes focus.
    LaunchedEffect(restore, gridCards?.count) {
        val id = restore ?: return@LaunchedEffect
        val grid = gridRow ?: return@LaunchedEffect
        val cards = gridCards ?: return@LaunchedEffect
        val gridId = rowId(grid)
        val index = cards.indexOf(gridId, id)
        if (index < 0) {
            if (cards.hasLoaded() && id.startsWith(gridId + '\u0000')) restoreFailed()
            return@LaunchedEffect
        }
        column.scrollToItem(lazyIndexOf(rows, rows.indexOf(grid), cards) + 1 + index / GRID_COLUMNS)
        withFrameNanos { }
        if (gridRequesters[id]?.tryFocus() == true) restore = null
    }
    // The row claiming focus is brought into view; a grid's first card then takes it.
    LaunchedEffect(claimId, gridCards?.count) {
        val id = claimId ?: return@LaunchedEffect
        column.scrollToItem(lazyIndexOf(rows, rows.indexOfFirst { rowId(it) == id }, gridCards))
        val grid = gridRow
        val first = gridCards?.peek(0)
        if (grid != null && rowId(grid) == id && first != null) {
            withFrameNanos { }
            if (gridRequesters[cardId(id, first)]?.tryFocus() == true) claimed()
        }
    }

    Column(Modifier.fillMaxSize().background(Tokens.Background).padding(horizontal = 48.dp, vertical = 27.dp)) {
        Text(heading, style = MaterialTheme.typography.headlineMedium, color = Tokens.OnBackground)
        if (showNote) {
            // Whatever row held focus is gone; once a category is shown again the first row takes it.
            AllHiddenNote(onShowHidden = { if (!kids) listingHidden = true }, onFocused = { hiddenFrom = null; wantsEntry = true })
        }
        LazyColumn(
            state = column,
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.padding(top = 12.dp),
        ) {
            rows.forEach { row ->
                val id = rowId(row)
                val inRow = { cardKey: String? -> cardKey?.takeIf { it.startsWith(id + '\u0000') } }
                @Composable
                fun cardRow(cards: RowCards) = CardRow(
                    title = row.title.resolve(), rowId = id, cards = cards,
                    claim = claimId == id, onClaimed = claimed,
                    restore = inRow(restore),
                    // Only a Continue watching card may be gone on return: the card now in its place takes focus.
                    restoreSlot = lastSlot.takeIf { row is VodRowModel.Continue && it >= 0 },
                    onRestored = { restore = null }, onRestoreMissing = restoreFailed,
                    onOpen = { i, card -> open(row, i, card) }, onLongClick = { i, card -> longClick(row, i, card) },
                )
                when (row) {
                    VodRowModel.FilterButton -> item(key = "row:$id") {
                        FilterButtonRow(claim = claimId == id, onClaimed = claimed, onOpen = openPanel)
                    }
                    is VodRowModel.FilterBar -> item(key = "row:$id") {
                        FilterBarRow(row, claim = claimId == id, onClaimed = claimed, onOpen = openPanel, onClear = clearFilter)
                    }
                    is VodRowModel.Fixed -> item(key = "row:$id") { cardRow(RowCards.of(row.cards)) }
                    is VodRowModel.Paged -> item(key = "row:$id") { cardRow(RowCards.of(row.items.collectAsLazyPagingItems())) }
                    is VodRowModel.Grid -> {
                        // The filtered grid's bar above says what it holds.
                        item(key = "row:$id") { if (row.id != FILTERED_GRID_ID) RowTitle(row.title.resolve()) }
                        val cards = gridCards
                        if (cards != null) {
                            items(chunkCount(cards.count), key = { "grid:$it" }) { chunk ->
                                Row(horizontalArrangement = Arrangement.spacedBy(CARD_GAP)) {
                                    for (i in chunk * GRID_COLUMNS until minOf(cards.count, (chunk + 1) * GRID_COLUMNS)) {
                                        val card = cards.get(i)
                                        if (card == null) {
                                            Box(Modifier.width(POSTER_WIDTH).aspectRatio(2f / 3f))
                                        } else {
                                            PosterCard(
                                                title = card.title, logo = card.logo, subtitle = card.subtitleText(rememberTexts()), fraction = card.fraction, badge = card.badge,
                                                locked = LocalLockMarks.current.titleLocked(card),
                                                onClick = { open(row, i, card) }, onLongClick = { longClick(row, i, card) },
                                                modifier = Modifier.focusRequester(gridRequesters.requesterFor(cardId(id, card))),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    options?.let { t ->
        val row = t.row
        val card = t.card
        val inMyList = row is VodRowModel.MyList || KeyRef(card.playlistId, card.key) in myListKeys
        val choices = cardMenuChoices(
            texts = rememberTexts(), row = row, card = card, inMyList = inMyList, hasHidden = hidden.isNotEmpty(),
            lockAvailable = marks.lockAvailable, categoryLocked = marks::categoryTitle, kids = kids,
            onCancelReminder = { options = null; onCancelReminder(card) },
            onDismissContinue = { options = null; onDismissContinue(card) },
            onOpenPage = { options = null; openPage(row, t.index, card) },
            onSetInMyList = { add -> options = null; onSetInMyList(card, add) },
            onHideCategory = { category ->
                hiddenFrom = rowId(row) to rows.indexOf(row)
                onHideCategory(category)
                options = null
            },
            onLockCategory = { category, locked -> options = null; onLockCategory(category, locked) },
            onShowHidden = { options = null; listingHidden = true },
        )
        ChannelOptionsDialog(card.title, choices) { options = null }
    }
    if (panelOpen) {
        FilterPanel(filter, genres, offersRuntime, onChange = onSetFilter) {
            panelOpen = false
            filterFocus = if (filter.isDefault) FILTER_BUTTON_ROW else FILTER_BAR_ROW
        }
    }
    if (listingHidden) {
        ChannelOptionsDialog(
            title = stringResource(R.string.vod_show_hidden_action),
            options = hidden.map { c -> ChannelOption(groupText(c.title).resolve(rememberTexts())) { onShowCategory(c); listingHidden = false } },
        ) { listingHidden = false }
    }
}

/**
 * The choices of a card's menu. A [kids] profile gets only My list (and a Continue watching card's own two entries,
 * and a reminder card's Cancel): hiding, showing and locking categories are writes that every profile and every
 * linked TV would see.
 */
internal fun cardMenuChoices(
    texts: Texts,
    row: VodRowModel,
    card: PosterModel,
    inMyList: Boolean,
    hasHidden: Boolean,
    lockAvailable: Boolean,
    categoryLocked: (String) -> Boolean,
    kids: Boolean,
    onCancelReminder: () -> Unit,
    onDismissContinue: () -> Unit,
    onOpenPage: () -> Unit,
    onSetInMyList: (Boolean) -> Unit,
    onHideCategory: (String) -> Unit,
    onLockCategory: (String, Boolean) -> Unit,
    onShowHidden: () -> Unit,
): List<ChannelOption> {
    if (card.programme != null) return listOf(ChannelOption(texts.get(R.string.common_cancel_reminder_action), onCancelReminder))
    return buildList {
        if (row is VodRowModel.Continue) {
            add(ChannelOption(texts.get(R.string.vod_remove_continue_action), onDismissContinue))
            add(ChannelOption(texts.get(R.string.vod_open_page_action), onOpenPage))
        }
        if (inMyList) {
            add(ChannelOption(texts.get(R.string.vod_remove_my_list_action)) { onSetInMyList(false) })
        } else {
            add(ChannelOption(texts.get(R.string.vod_add_my_list_action)) { onSetInMyList(true) })
        }
        if (kids) return@buildList
        val category = (row as? VodRowModel.Paged)?.category
        if (category != null) {
            add(ChannelOption(texts.get(R.string.vod_hide_category_action)) { onHideCategory(category) })
            if (lockAvailable) {
                val locked = categoryLocked(category)
                add(ChannelOption(texts.get(if (locked) R.string.vod_unlock_category_action else R.string.vod_lock_category_action)) {
                    onLockCategory(category, !locked)
                })
            }
        }
        if (hasHidden) add(ChannelOption(texts.get(R.string.vod_show_hidden_action), onShowHidden))
    }
}

/** Whether a film or show page offers its lock pill: a PIN is entered, and the profile is not a Kids profile. */
internal fun lockPillOffered(unlocked: Boolean, kids: Boolean): Boolean = unlocked && !kids

/** The Sort & filter button above the rows; [claim] focuses it. */
@Composable
private fun FilterButtonRow(claim: Boolean, onClaimed: () -> Unit, onOpen: () -> Unit) {
    val requester = remember { FocusRequester() }
    ClaimFocus(claim, requester, onClaimed)
    PillButton(label = stringResource(R.string.vod_sort_filter_action), selected = false, onClick = onOpen, modifier = Modifier.focusRequester(requester))
}

/** The line over the filtered grid: what it holds and how many, Sort & filter (focused on [claim]) and Clear. */
@Composable
private fun FilterBarRow(bar: VodRowModel.FilterBar, claim: Boolean, onClaimed: () -> Unit, onOpen: () -> Unit, onClear: () -> Unit) {
    val requester = remember { FocusRequester() }
    ClaimFocus(claim, requester, onClaimed)
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            listOf(filterSummary(rememberTexts(), bar.filter, bar.genreNames), "(${bar.count})").filter { it.isNotEmpty() }.joinToString(" "),
            style = MaterialTheme.typography.titleMedium,
            color = Tokens.OnBackground,
        )
        PillButton(label = stringResource(R.string.vod_sort_filter_action), selected = false, onClick = onOpen, modifier = Modifier.focusRequester(requester))
        PillButton(label = stringResource(R.string.vod_clear_action), selected = false, onClick = onClear)
    }
}

/** Focuses [requester] once [claim] is set; [onClaimed] ends the claim, also when focus could not be taken. */
@Composable
internal fun ClaimFocus(claim: Boolean, requester: FocusRequester, onClaimed: () -> Unit) {
    LaunchedEffect(claim) {
        if (!claim) return@LaunchedEffect
        // A frame or a few: the row may only just have been composed.
        repeat(10) {
            withFrameNanos { }
            if (requester.tryFocus()) {
                onClaimed()
                return@LaunchedEffect
            }
        }
        // Given up: other focus claims must not wait on this one.
        onClaimed()
    }
}

/** Every category is hidden: says so, with the way back focused. */
@Composable
private fun AllHiddenNote(onShowHidden: () -> Unit, onFocused: () -> Unit) {
    val requester = remember { FocusRequester() }
    RequestFocusOnOpen(requester)
    Column(Modifier.padding(top = 24.dp)) {
        Text(stringResource(R.string.vod_all_hidden_note), style = MaterialTheme.typography.titleMedium, color = Tokens.Muted)
        PillButton(
            label = stringResource(R.string.vod_show_hidden_action),
            selected = true,
            onFocus = onFocused,
            onClick = onShowHidden,
            modifier = Modifier.padding(top = 16.dp).focusRequester(requester),
        )
    }
}

private fun chunkCount(cards: Int) = (cards + GRID_COLUMNS - 1) / GRID_COLUMNS

/** Position in the screen's list of the row at [rowIndex]: a grid takes one entry per line of cards. */
private fun lazyIndexOf(rows: List<VodRowModel>, rowIndex: Int, gridCards: RowCards?): Int =
    rows.take(rowIndex).sumOf { if (it is VodRowModel.Grid) 1 + chunkCount(gridCards?.count ?: 0) else 1 }

@Composable
private fun RowTitle(title: String, locked: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 8.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = Tokens.OnBackground)
        if (locked) Padlock(Modifier.padding(start = 8.dp))
    }
}

/** A card of a film or show with its own lock. */
private fun LockMarks.titleLocked(card: PosterModel): Boolean =
    channel(card.playlistId, card.key) || show(card.playlistId, card.key)

/**
 * One scrolling row, [rowId] among the screen's rows. Its scroll position is kept per row. [restore] (a card
 * id) scrolls to that card and focuses it; when the row has loaded without it, the card at [restoreSlot]
 * (or the last card) takes focus instead if a slot is given, else [onRestoreMissing] is called. [claim]
 * focuses the first card.
 */
@Composable
private fun CardRow(
    title: String,
    rowId: String,
    cards: RowCards,
    claim: Boolean,
    onClaimed: () -> Unit,
    restore: String?,
    restoreSlot: Int?,
    onRestored: () -> Unit,
    onRestoreMissing: () -> Unit,
    onOpen: (Int, PosterModel) -> Unit,
    onLongClick: (Int, PosterModel) -> Unit,
) {
    val state = rememberLazyListState()
    val requesters = remember { HashMap<String, FocusRequester>() }
    val first = cards.peek(0)
    val marks = LocalLockMarks.current

    suspend fun focusAt(index: Int): Boolean {
        state.scrollToItem(index)
        withFrameNanos { }
        val card = cards.peek(index) ?: return false
        return requesters[cardId(rowId, card)]?.tryFocus() == true
    }

    LaunchedEffect(restore, cards.count, first) {
        val id = restore ?: return@LaunchedEffect
        val index = cards.indexOf(rowId, id)
        val target = when {
            index >= 0 -> index
            !cards.hasLoaded() -> return@LaunchedEffect
            restoreSlot != null -> minOf(restoreSlot, cards.count - 1)
            else -> { onRestoreMissing(); return@LaunchedEffect }
        }
        if (focusAt(target)) onRestored()
    }
    LaunchedEffect(claim, first) {
        if (!claim || first == null) return@LaunchedEffect
        // The row may have been scrolled sideways: bring its first card back so it is composed.
        state.scrollToItem(0)
        withFrameNanos { }
        if (requesters[cardId(rowId, first)]?.tryFocus() == true) onClaimed()
    }

    Column {
        RowTitle(title, locked = marks.categoryTitle(title))
        LazyRow(
            state = state,
            horizontalArrangement = Arrangement.spacedBy(CARD_GAP),
            modifier = Modifier.focusGroup(),
        ) {
            items(cards.count, key = { i -> cards.peek(i)?.let { cardId(rowId, it) } ?: "placeholder:$i" }) { i ->
                val card = cards.get(i)
                if (card == null) {
                    Box(Modifier.width(POSTER_WIDTH).aspectRatio(2f / 3f))
                } else if (card.programme != null) {
                    ProgrammeCard(
                        channelLogo = card.logo, title = card.title, timeText = card.programme.timeText.resolve(),
                        onClick = { onOpen(i, card) }, onLongClick = { onLongClick(i, card) },
                        modifier = Modifier.focusRequester(requesters.requesterFor(cardId(rowId, card))),
                    )
                } else {
                    PosterCard(
                        title = card.title, logo = card.logo, subtitle = card.subtitleText(rememberTexts()), fraction = card.fraction, badge = card.badge,
                        locked = marks.titleLocked(card),
                        onClick = { onOpen(i, card) }, onLongClick = { onLongClick(i, card) },
                        modifier = Modifier.focusRequester(requesters.requesterFor(cardId(rowId, card))),
                    )
                }
            }
        }
    }
}

/** The requester kept for [key], made on first use (not composable, so it is not a remember-in-composition call). */
internal fun MutableMap<String, FocusRequester>.requesterFor(key: String): FocusRequester = getOrPut(key) { FocusRequester() }

/** A card's second line; on a Continue card it is the episode, whose stored default name is shown in the chosen language. */
private fun PosterModel.subtitleText(t: Texts): String? = subtitle?.let { if (play != null) episodeNameText(it).resolve(t) else it }
