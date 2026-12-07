package io.github.loopholetv.ui.multiview

import androidx.compose.runtime.Composable
import io.github.loopholetv.multiview.MultiviewUi
import io.github.loopholetv.multiview.TileSource
import io.github.loopholetv.multiview.TileStatus
import io.github.loopholetv.multiview.TileUi
import io.github.loopholetv.player.SleepState
import io.github.loopholetv.ui.player.QuickItem
import io.github.loopholetv.ui.player.QuickMenu
import io.github.loopholetv.ui.player.QuickMenuUi
import io.github.loopholetv.ui.player.QuickPanel
import io.github.loopholetv.ui.player.QuickValues
import io.github.loopholetv.ui.player.quickChoices
import io.github.loopholetv.ui.player.quickEntries

/**
 * The grid's menu for the picture [tile] (null for the add tile): full screen, change, remove, add, play or pause (a
 * recording only), the sleep timer and leaving. [canAdd] is whether another picture may be added.
 */
fun multiviewMenuItems(tile: TileUi?, canAdd: Boolean): List<QuickItem> = buildList {
    if (tile != null) {
        // A picture that is not showing has nothing to take full screen.
        if (tile.status == TileStatus.Playing || tile.status == TileStatus.Connecting) add(QuickItem.FULL_SCREEN)
        add(QuickItem.CHANGE_PICTURE)
        add(QuickItem.REMOVE_PICTURE)
    }
    if (canAdd) add(QuickItem.ADD_PICTURE)
    if (tile?.recording == true) add(QuickItem.PLAY_PAUSE)
    add(QuickItem.SLEEP)
    add(QuickItem.LEAVE)
}

/** The open grid menu: the picture it is for (null is the add tile), the focused tile and whether the sleep list is open. */
internal data class GridMenuState(val index: Int?, val focus: QuickItem, val source: TileSource?, val sleepList: Boolean = false)

/** What the menu shows now; null when the picture it was opened for is gone. */
internal fun multiviewMenuUi(state: GridMenuState, grid: MultiviewUi, sleep: SleepState): QuickMenuUi? {
    val tile = state.index?.let { grid.tiles.getOrNull(it) ?: return null }
    val items = multiviewMenuItems(tile, grid.canAdd)
    val values = QuickValues(sleep = sleep)
    val panel = if (state.sleepList) QuickPanel.Choices(QuickItem.SLEEP, quickChoices(QuickItem.SLEEP, values)) else null
    val focus = state.focus.takeIf { it in items } ?: items.first()
    return QuickMenuUi(quickEntries(items, values), focus, panel)
}

/** The grid's menu, drawn by the quick menu's own component. */
@Composable
fun MultiviewMenu(
    ui: QuickMenuUi,
    onPick: (QuickItem) -> Unit,
    onChoice: (QuickItem, String) -> Unit,
    onClosePanel: () -> Unit,
    onDismiss: () -> Unit,
) = QuickMenu(ui, onPick = onPick, onChoice = onChoice, onStep = {}, onClosePanel = onClosePanel, onDismiss = onDismiss)
