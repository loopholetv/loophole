package io.github.loopholetv.ui.multiview

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent as ComposeKeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import androidx.compose.runtime.collectAsState
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import io.github.loopholetv.LoopholeApp
import io.github.loopholetv.R
import io.github.loopholetv.data.db.ChannelScope
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.i18n.byContent
import io.github.loopholetv.i18n.forLayout
import io.github.loopholetv.i18n.resolve
import io.github.loopholetv.multiview.MultiviewUi
import io.github.loopholetv.multiview.TileSource
import io.github.loopholetv.ui.common.okPress
import io.github.loopholetv.ui.theme.LocalLoopholeColors
import io.github.loopholetv.ui.theme.LocalSizes
import io.github.loopholetv.ui.theme.LoopholeColors
import kotlinx.coroutines.flow.Flow

private val GroupsWidth = 260.dp
private val RowShape = RoundedCornerShape(10.dp)
private val PillShape = RoundedCornerShape(20.dp)

/**
 * A picker view model that lives as long as the picker is on screen, so each opening starts on the Channels tab with
 * a fresh list. [grid] is the grid's own state, read for what is already in it.
 */
@Composable
fun rememberPickerViewModel(scope: ChannelScope, mode: PickerMode, grid: Flow<MultiviewUi>): PickerViewModel {
    val container = (LocalContext.current.applicationContext as LoopholeApp).container
    val store = remember { ViewModelStore() }
    DisposableEffect(store) { onDispose { store.clear() } }
    return remember(store) {
        ViewModelProvider(store, PickerViewModel.factory(container, scope, mode, grid))[PickerViewModel::class.java]
    }
}

/**
 * The full-screen list that adds a picture to the grid or changes one: four tabs across the top and, below, the groups
 * (when the player was opened on all channels) and the rows. OK on a row calls [onPicked] with what it stands for; a row
 * already in the grid is greyed and does nothing. Back calls [onClose] and changes nothing; number keys do nothing.
 * Focus stays inside the picker.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun AddPicturePicker(
    vm: PickerViewModel,
    onPicked: (TileSource) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ui by vm.ui.collectAsState()
    val rows = vm.rows.collectAsLazyPagingItems()
    val colors = LocalLoopholeColors.current
    val close by rememberUpdatedState(onClose)
    val direction = LocalLayoutDirection.current
    val tabFocus = remember { PickerTab.entries.associateWith { FocusRequester() } }
    val groupsFocus = remember { FocusRequester() }
    val rowsFocus = remember { FocusRequester() }

    // The picker opens with focus on its tabs, so the first OK or Down is a clear choice.
    LaunchedEffect(Unit) { runCatching { tabFocus.getValue(PickerTab.CHANNELS).requestFocus() } }
    BackHandler { close() }

    Column(
        modifier
            .fillMaxSize()
            .background(colors.background)
            .onPreviewKeyEvent { e -> pickerKey(e, close = { close() }) }
            .focusProperties { onExit = { cancelFocusChange() } }
            .focusGroup()
            .padding(horizontal = 48.dp, vertical = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(ui.title.resolve(), style = MaterialTheme.typography.headlineSmall.byContent(), color = colors.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis)
        TabsRow(ui.tab, ui.tabs, tabFocus, colors, onSelect = vm::select)
        ui.notice?.let {
            Text(it.resolve(), style = MaterialTheme.typography.bodyMedium.byContent(), color = colors.muted)
        }
        Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            if (ui.tab == PickerTab.CHANNELS && ui.groups.isNotEmpty()) {
                GroupsList(
                    ui.groups, ui.group, groupsFocus, colors,
                    onFocused = vm::selectGroup,
                    onEnter = { runCatching { rowsFocus.requestFocus() } },
                    toward = { it.forLayout(direction) == Key.DirectionRight },
                )
            }
            RowsList(
                rows, rowsFocus, colors,
                onChoose = { row -> vm.choose(row)?.let(onPicked) },
                onLeaveToGroups = if (ui.tab == PickerTab.CHANNELS && ui.groups.isNotEmpty()) {
                    { runCatching { groupsFocus.requestFocus() } }
                } else {
                    null
                },
                toward = { it.forLayout(direction) == Key.DirectionLeft },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** Back closes the picker; number keys do nothing here. Both are taken whole, so neither reaches what is underneath. */
private fun pickerKey(e: ComposeKeyEvent, close: () -> Unit): Boolean {
    val code = e.key.nativeKeyCode
    if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE) {
        if (e.type == KeyEventType.KeyUp) close()
        return true
    }
    return code in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 || code in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9
}

private fun PickerTab.label(): Int = when (this) {
    PickerTab.CHANNELS -> R.string.common_channels
    PickerTab.FAVOURITES -> R.string.common_favourites
    PickerTab.HISTORY -> R.string.player_row_history
    PickerTab.RECORDINGS -> R.string.common_recordings
}

@Composable
private fun TabsRow(
    selected: PickerTab,
    tabs: List<PickerTab>,
    requesters: Map<PickerTab, FocusRequester>,
    colors: LoopholeColors,
    onSelect: (PickerTab) -> Unit,
) {
    Row(Modifier.focusRestorer(requesters.getValue(selected)).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        for (tab in tabs) {
            val interaction = remember { MutableInteractionSource() }
            val focused by interaction.collectIsFocusedAsState()
            Text(
                text = stringResource(tab.label()),
                style = MaterialTheme.typography.titleMedium.byContent(),
                color = when {
                    focused -> colors.onFocus
                    tab == selected -> colors.accent
                    else -> colors.onBackground
                },
                maxLines = 1,
                modifier = Modifier
                    .focusRequester(requesters.getValue(tab))
                    // Focus picks the tab, so the list follows the D-pad; OK picks it too.
                    .onFocusChanged { if (it.isFocused) onSelect(tab) }
                    .okPress(onClick = { onSelect(tab) }, onLongClick = null)
                    .focusable(interactionSource = interaction)
                    .background(if (focused) colors.focusFill else Color.Transparent, PillShape)
                    .padding(horizontal = 18.dp, vertical = 8.dp),
            )
        }
    }
}

@Composable
private fun GroupsList(
    groups: List<PickerGroup>,
    selected: ChannelScope,
    requester: FocusRequester,
    colors: LoopholeColors,
    onFocused: (ChannelScope) -> Unit,
    onEnter: () -> Unit,
    toward: (Key) -> Boolean,
) {
    val sizes = LocalSizes.current
    LazyColumn(
        Modifier
            .width(sizes.text(GroupsWidth))
            .focusRequester(requester)
            .onPreviewKeyEvent { e ->
                if (!toward(e.key)) return@onPreviewKeyEvent false
                if (e.type == KeyEventType.KeyDown) onEnter()
                true
            }
            .focusRestorer(),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        itemsIndexed(groups, key = { _, g -> groupKey(g.scope) }) { _, g ->
            val interaction = remember { MutableInteractionSource() }
            val focused by interaction.collectIsFocusedAsState()
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = sizes.text(40.dp))
                    .onFocusChanged { if (it.isFocused) onFocused(g.scope) }
                    .semantics(mergeDescendants = true) {}
                    .okPress(onClick = { onFocused(g.scope); onEnter() }, onLongClick = null)
                    .focusable(interactionSource = interaction)
                    .background(if (focused) colors.focusFill else Color.Transparent, RowShape)
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        g.label.resolve(),
                        style = MaterialTheme.typography.bodyMedium.byContent(),
                        color = if (focused) colors.onFocus else if (g.scope == selected) colors.accent else colors.onBackground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    g.playlistName?.let {
                        Text(it, style = MaterialTheme.typography.labelSmall.byContent(), color = if (focused) colors.onFocus else colors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                g.count?.let {
                    Text(UiText.Number(it).resolve(), style = MaterialTheme.typography.labelSmall, color = if (focused) colors.onFocus else colors.muted, modifier = Modifier.padding(start = 6.dp))
                }
            }
        }
    }
}

@Composable
private fun RowsList(
    rows: LazyPagingItems<PickerRow>,
    requester: FocusRequester,
    colors: LoopholeColors,
    onChoose: (PickerRow) -> Unit,
    onLeaveToGroups: (() -> Unit)?,
    toward: (Key) -> Boolean,
    modifier: Modifier = Modifier,
) {
    val empty = rows.itemCount == 0 && rows.loadState.refresh !is LoadState.Loading
    if (empty) {
        Text(stringResource(R.string.multiview_picker_empty), style = MaterialTheme.typography.bodyLarge.byContent(), color = colors.muted, modifier = modifier.padding(14.dp))
        return
    }
    LazyColumn(
        modifier
            .focusRequester(requester)
            .onPreviewKeyEvent { e ->
                if (onLeaveToGroups == null || !toward(e.key)) return@onPreviewKeyEvent false
                if (e.type == KeyEventType.KeyDown) onLeaveToGroups()
                true
            }
            .focusRestorer(),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        items(
            count = rows.itemCount,
            key = rows.itemKey { (if (it.recording) "r" else "c") + it.key },
        ) { index ->
            val row = rows[index] ?: return@items
            PickerRowItem(row, colors) { onChoose(row) }
        }
    }
}

@Composable
private fun PickerRowItem(row: PickerRow, colors: LoopholeColors, onChoose: () -> Unit) {
    val sizes = LocalSizes.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val text = if (focused) colors.onFocus else colors.onBackground
    val muted = if (focused) colors.onFocus else colors.muted
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = sizes.text(48.dp))
            .alpha(if (row.inGrid) 0.5f else 1f)
            // A row already in the grid stays reachable, so the D-pad passes it, but OK does nothing.
            .semantics(mergeDescendants = true) {}
            .okPress(onClick = { if (!row.inGrid) onChoose() }, onLongClick = null)
            .focusable(interactionSource = interaction)
            .background(if (focused) colors.focusFill else Color.Transparent, RowShape)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (row.inProgress) {
            Text(stringResource(R.string.multiview_rec_marker_value), style = MaterialTheme.typography.labelSmall, color = if (focused) colors.onFocus else colors.error, maxLines = 1)
        }
        Column(Modifier.weight(1f)) {
            Text(row.title, style = MaterialTheme.typography.bodyLarge.byContent(), color = text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            row.subtitle?.let {
                Text(it.resolve(), style = MaterialTheme.typography.labelSmall.byContent(), color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (row.inGrid) {
            Text(stringResource(R.string.multiview_already_in), style = MaterialTheme.typography.labelSmall, color = muted, maxLines = 1)
        }
    }
}

/** A group's key in the list: its playlist and original title, never a hash. */
private fun groupKey(scope: ChannelScope): String = when (scope) {
    ChannelScope.All -> "all"
    ChannelScope.Favourites -> "fav"
    is ChannelScope.Group -> "${scope.playlistId}:${scope.title}"
}
