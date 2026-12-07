package io.github.loopholetv.ui.multiview

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import io.github.loopholetv.R
import io.github.loopholetv.data.db.ChannelScope
import io.github.loopholetv.data.settings.TextSize
import io.github.loopholetv.i18n.resolve
import io.github.loopholetv.multiview.Cell
import io.github.loopholetv.multiview.MultiviewLayout
import io.github.loopholetv.multiview.MultiviewUi
import io.github.loopholetv.multiview.PhysicalDirection
import io.github.loopholetv.multiview.TileSource
import io.github.loopholetv.player.SleepState
import io.github.loopholetv.shouldReleaseOnStop
import io.github.loopholetv.ui.player.SleepWarningHost
import io.github.loopholetv.ui.player.PlayerScreen
import io.github.loopholetv.ui.recordings.RecordingPlayerScreen
import io.github.loopholetv.ui.theme.LocalAppearance
import io.github.loopholetv.ui.theme.OverlayTheme
import kotlin.math.roundToInt

/** The root of the grid, for tests. */
const val MULTIVIEW_ROOT_TAG = "multiview" // not UI text

/** The prefix of each cell's tag: the cell's logical index follows, the add tile after the pictures. */
const val MULTIVIEW_TILE_TAG = "multiview-tile-" // not UI text

private val Gap = 8.dp

/** Fills the cell for the add or change picker: the screen hands over the request and takes back a choice or a close. */
typealias PickerHost = @Composable (request: PickerRequest, onChosen: (TileSource) -> Unit, onClose: () -> Unit) -> Unit

/** What the picker is asked to do for a request. */
internal fun pickerModeFor(request: PickerRequest): PickerMode = when (request) {
    PickerRequest.Add -> PickerMode.Add
    is PickerRequest.Replace -> PickerMode.Change(request.index)
}

/**
 * Hosts the picker over the grid. Each request gets its own picker (the request is the key): the picker's view model
 * is not keyed on its mode, so a picker kept across requests would still be in the mode it was first opened in.
 */
fun pickerHost(
    scope: ChannelScope,
    grid: Flow<MultiviewUi>,
    show: @Composable (vm: PickerViewModel, onChosen: (TileSource) -> Unit, onClose: () -> Unit) -> Unit = { vm, onChosen, onClose ->
        AddPicturePicker(vm, onPicked = onChosen, onClose = onClose)
    },
): PickerHost = { request, onChosen, onClose ->
    androidx.compose.runtime.key(request) {
        show(rememberPickerViewModel(scope, pickerModeFor(request), grid), onChosen, onClose)
    }
}

/** Where no picker is hosted yet: it closes at once, so nothing is left waiting on it. */
private val NoPicker: PickerHost = { _, _, onClose -> LaunchedEffect(Unit) { onClose() } }

/**
 * The Multiview route: the grid, or one picture taken full screen in the player that picture needs. Both are states
 * of this one entry, so the back stack holds no second player.
 */
@Composable
fun MultiviewRoute(
    channelId: Long,
    scope: ChannelScope,
    onLeave: (channelId: Long) -> Unit,
    onExitToGuide: () -> Unit,
    onSearch: () -> Unit,
    onSettings: () -> Unit,
    picker: PickerHost = NoPicker,
) {
    val vm: MultiviewViewModel = viewModel(factory = MultiviewViewModel.factory(channelId, scope))
    LaunchedEffect(vm) { vm.start() }
    val leave by rememberUpdatedState(onLeave)
    val toGuide by rememberUpdatedState(onExitToGuide)
    LaunchedEffect(vm) {
        vm.exits.collect { exit ->
            when (exit) {
                is MultiviewExit.ToPlayer -> leave(exit.channelId)
                MultiviewExit.ToGuide -> toGuide()
            }
        }
    }
    val mode by vm.mode.collectAsState()
    val ui by vm.ui.collectAsStateWithLifecycle()
    val request by vm.picker.collectAsState()
    val menu by vm.menu.collectAsState()
    val activity = LocalContext.current.findActivity()
    // The entry stopping (the app left, the TV asleep) lets go of every picture; starting opens them again, one by one.
    LifecycleStartEffect(vm) {
        vm.entryStarted()
        onStopOrDispose {
            // A turn of the screen recreates the activity and keeps the pictures, as it keeps the player.
            if (shouldReleaseOnStop(activity?.isChangingConfigurations == true)) vm.entryStopped()
        }
    }
    when (val shown = mode) {
        GridMode.Grid -> SleepWarningOverGrid(vm.sleep, vm::consumeSleepWarning) {
            OverlayTheme {
                MultiviewScreen(
                    ui = ui,
                    onFocus = vm::onFocus,
                    onOk = vm::onOk,
                    onOptions = vm::onOptions,
                    onBack = vm::onBack,
                    keysEnabled = request == null && menu == null,
                    onPlayPause = vm::onPlayPause,
                )
                menu?.let {
                    MultiviewMenu(
                        ui = it,
                        onPick = vm::pickMenuItem,
                        onChoice = vm::chooseMenu,
                        onClosePanel = vm::closeMenuPanel,
                        onDismiss = vm::dismissMenu,
                    )
                }
            }
            request?.let { picker(it, vm::pick, vm::closePicker) }
        }
        // Its own view model store: the player's view model, and what it collects, ends with each visit.
        is GridMode.FullLive -> HostedViewModelStore {
            PlayerScreen(
                channelId = shown.channelId,
                scope = scope,
                onExit = vm::fullScreenBack,
                onSearch = onSearch,
                onSettings = onSettings,
                onExitToGuide = vm::fullScreenExitToGuide,
                // A cast started here would outlive Back to the grid, where nothing plays through the cast.
                castOffered = false,
            )
        }
        is GridMode.FullRecording -> RecordingPlayerScreen(
            id = shown.id,
            peerId = null,
            live = false,
            onExit = vm::fullScreenBack,
            onOpenLive = vm::fullScreenOpenLive,
        )
    }
}

/**
 * Shows the sleep timer's warning card over [content] while [sleep] warns, and takes any key meanwhile: [keepWatching]
 * is asked once per key press and, when it takes the key, neither the press nor its release reaches [content].
 */
@Composable
fun SleepWarningOverGrid(
    sleep: StateFlow<SleepState>,
    keepWatching: () -> Boolean,
    content: @Composable () -> Unit,
) {
    val latestKeep by rememberUpdatedState(keepWatching)
    // Key codes whose press was taken for the warning: their release is taken too.
    val kept = remember { mutableSetOf<Int>() }
    val warning by remember(sleep) { sleep.map { it is SleepState.Warning } }.collectAsStateWithLifecycle(false)
    Box(
        Modifier.fillMaxSize().onPreviewKeyEvent { e ->
            val code = e.key.nativeKeyCode
            when {
                e.type == KeyEventType.KeyUp && kept.remove(code) -> true
                // The repeats of a held key that was taken go on being taken until it is released.
                e.type == KeyEventType.KeyDown && code in kept -> true
                e.type == KeyEventType.KeyDown && latestKeep() -> {
                    kept += code
                    true
                }
                else -> false
            }
        },
    ) {
        content()
        if (warning) SleepWarningHost(sleep, Modifier.align(Alignment.TopCenter).padding(top = 40.dp))
    }
}

private fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

private fun physicalDirection(code: Int): PhysicalDirection? = when (code) {
    KeyEvent.KEYCODE_DPAD_UP -> PhysicalDirection.UP
    KeyEvent.KEYCODE_DPAD_DOWN -> PhysicalDirection.DOWN
    KeyEvent.KEYCODE_DPAD_LEFT -> PhysicalDirection.LEFT
    KeyEvent.KEYCODE_DPAD_RIGHT -> PhysicalDirection.RIGHT
    else -> null
}

private fun isOk(code: Int) =
    code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER

/**
 * The grid of pictures. The D-pad moves the focus by physical direction, a short OK is full screen on the focused
 * picture (the add tile and a picture without video hand OK on as they are), holding OK or Menu asks for the
 * picture's options, the play or pause key is handed on, Back leaves. With [keysEnabled] false (a picker or menu is
 * open) the grid takes no keys.
 */
@Composable
fun MultiviewScreen(
    ui: MultiviewUi,
    onFocus: (Int?) -> Unit,
    onOk: (Int?) -> Unit,
    onOptions: (Int?) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    keysEnabled: Boolean = true,
    onPlayPause: () -> Unit = {},
) {
    val count = ui.tiles.size
    val addTile = MultiviewLayout.showsAddTile(count)
    val total = count + if (addTile) 1 else 0
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    var focusIndex by rememberSaveable { mutableIntStateOf(ui.focus ?: 0) }
    // The grid may move the focus on its own (a picture re-opened after full screen, a replaced cell).
    LaunchedEffect(ui.focus) { ui.focus?.let { focusIndex = it } }
    val shown = focusIndex.coerceIn(0, (total - 1).coerceAtLeast(0))
    val latestFocus by rememberUpdatedState(onFocus)
    LaunchedEffect(shown, focusIndex, total) {
        if (total > 0 && shown != focusIndex) {
            focusIndex = shown
            latestFocus(if (shown < count) shown else null)
        }
    }
    val root = remember { FocusRequester() }
    LaunchedEffect(keysEnabled) { if (keysEnabled) runCatching { root.requestFocus() } }
    val latestOk by rememberUpdatedState(onOk)
    val latestOptions by rememberUpdatedState(onOptions)
    val latestBack by rememberUpdatedState(onBack)
    val latestPlayPause by rememberUpdatedState(onPlayPause)
    fun asPicture(cell: Int): Int? = if (cell < count) cell else null

    // Key codes whose key-down was taken, so the key-up is taken too and acts once.
    val taken = remember { mutableSetOf<Int>() }
    val held = remember { booleanArrayOf(false) }
    BackHandler(enabled = keysEnabled) { latestBack() }

    // The cells are placed by absolute offsets from the left edge, so the box that holds them lays out left to right in
    // every language; each cell and the texts over them go back to the language's own direction.
    val direction = LocalLayoutDirection.current
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        BoxWithConstraints(
            modifier
                .fillMaxSize()
                .background(Color.Black)
                .testTag(MULTIVIEW_ROOT_TAG)
                .onPreviewKeyEvent { e ->
                    if (!keysEnabled) return@onPreviewKeyEvent false
                    val code = e.key.nativeKeyCode
                    val down = e.type == KeyEventType.KeyDown
                    val up = e.type == KeyEventType.KeyUp
                    when {
                        physicalDirection(code) != null -> {
                            if (down) {
                                val to = MultiviewLayout.neighbour(shown, physicalDirection(code)!!, count, addTile, rtl)
                                if (to != null && to != shown) {
                                    focusIndex = to
                                    latestFocus(asPicture(to))
                                }
                            }
                            true
                        }
                        isOk(code) -> {
                            if (down && e.nativeKeyEvent.repeatCount == 0) {
                                taken += code
                                held[0] = false
                            } else if (down && e.nativeKeyEvent.repeatCount == 1 && taken.contains(code) && !held[0]) {
                                held[0] = true
                                latestOptions(asPicture(shown))
                            } else if (up && taken.remove(code) && !held[0]) {
                                latestOk(asPicture(shown))
                            }
                            true
                        }
                        code == KeyEvent.KEYCODE_MENU -> {
                            if (down) latestOptions(asPicture(shown))
                            true
                        }
                        code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || code == KeyEvent.KEYCODE_MEDIA_PLAY ||
                            code == KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                            if (down && e.nativeKeyEvent.repeatCount == 0) latestPlayPause()
                            true
                        }
                        code == KeyEvent.KEYCODE_BACK -> {
                            if (down) taken += code else if (up && taken.remove(code)) latestBack()
                            true
                        }
                        else -> false
                    }
                }
                .focusRequester(root)
                .focusable(),
        ) {
            CompositionLocalProvider(LocalLayoutDirection provides direction) {
                val widthPx = constraints.maxWidth
                val heightPx = constraints.maxHeight
                val density = LocalDensity.current
                val rects = MultiviewLayout.place(MultiviewLayout.cells(count, addTile), widthPx, heightPx, rtl, with(density) { Gap.toPx() })
                MultiviewLayout.cells(count, addTile).forEachIndexed { index, cell ->
                    val r = rects[index]
                    val cellModifier = Modifier
                        .absoluteOffset { IntOffset(r.left.roundToInt(), r.top.roundToInt()) }
                        .size(with(density) { r.width.toDp() }, with(density) { r.height.toDp() })
                        .testTag(MULTIVIEW_TILE_TAG + index) // not UI text
                    when (cell) {
                        is Cell.Picture -> {
                            val tile = ui.tiles[cell.index]
                            androidx.compose.runtime.key(tile.id) { PictureCell(tile, cell.index + 1, count, index == shown, cellModifier) }
                        }
                        Cell.Add -> AddCell(ui.addNotice, index == shown, cellModifier)
                    }
                }
                // The hint fits the free band under two pictures; it gives way at larger text.
                val size = LocalAppearance.current.textSize
                if (count == 2 && !addTile && (size == TextSize.SMALL || size == TextSize.NORMAL)) {
                    Text(
                        stringResource(R.string.multiview_hint),
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = with(density) { (heightPx * 0.05f).toDp() }),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White,
                        maxLines = 1,
                    )
                }
                ui.notice?.let {
                    Text(
                        it.resolve(),
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = with(density) { (heightPx * 0.02f).toDp() }),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
