package io.github.loopholetv.ui.multiview

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.loopholetv.LoopholeApp
import io.github.loopholetv.data.db.ChannelEntity
import io.github.loopholetv.data.db.ChannelScope
import io.github.loopholetv.multiview.MultiviewController
import io.github.loopholetv.multiview.MultiviewLayout
import io.github.loopholetv.multiview.MultiviewUi
import io.github.loopholetv.multiview.TileSource
import io.github.loopholetv.multiview.TileStatus
import io.github.loopholetv.player.PreviewHold
import io.github.loopholetv.player.SleepState
import io.github.loopholetv.player.SleepTimer
import io.github.loopholetv.ui.player.QuickItem
import io.github.loopholetv.ui.player.QuickMenuUi
import io.github.loopholetv.ui.player.applySleepChoice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/** What the grid's route shows: the grid itself, or one picture taken full screen (a state of the same entry). */
sealed interface GridMode {
    data object Grid : GridMode

    /** A live picture in the normal player. */
    data class FullLive(val channelId: Long) : GridMode

    /** A recording picture in the recording player, from the position saved for it. */
    data class FullRecording(val id: Long) : GridMode
}

/** What the picker is open for. */
sealed interface PickerRequest {
    /** A new picture. */
    data object Add : PickerRequest

    /** A different picture in the cell at [index]. */
    data class Replace(val index: Int) : PickerRequest
}

/** Where leaving Multiview goes. */
sealed interface MultiviewExit {
    /** The live player, on [channelId], in the scope the grid was entered from. */
    data class ToPlayer(val channelId: Long) : MultiviewExit

    /** The guide, with nothing of Multiview left. */
    data object ToGuide : MultiviewExit
}

/**
 * The grid screen's state: what is shown (the grid, or one picture full screen), the picker, and where leaving goes.
 * The pictures themselves belong to [grid], which outlives this screen only while a full-screen player covers it.
 */
class MultiviewViewModel(
    private val grid: MultiviewController,
    private val channelOf: suspend (Long) -> ChannelEntity?,
    val enteringChannelId: Long,
    val scope: ChannelScope,
    viewScope: CoroutineScope,
    private val sleepTimer: SleepTimer? = null,
    /** Armed when the sleep timer ends the grid, so the guide does not restart its preview. */
    private val previewHold: PreviewHold? = null,
) : ViewModel(viewScope) {
    val ui: StateFlow<MultiviewUi> get() = grid.ui

    private val _mode = MutableStateFlow<GridMode>(GridMode.Grid)
    val mode: StateFlow<GridMode> = _mode.asStateFlow()

    private val _picker = MutableStateFlow<PickerRequest?>(null)
    val picker: StateFlow<PickerRequest?> = _picker.asStateFlow()

    private val _menu = MutableStateFlow<GridMenuState?>(null)

    /** The sleep timer's state; the warning card shows on the grid while it is a warning. */
    val sleep: StateFlow<SleepState> = sleepTimer?.state ?: MutableStateFlow(SleepState.Off)

    /** The grid's own quick menu; null while it is closed. */
    val menu: StateFlow<QuickMenuUi?> =
        combine(_menu, grid.ui, sleep) { state, ui, timer -> state?.let { multiviewMenuUi(it, ui, timer) } }
            .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val exitChannel = Channel<MultiviewExit>(Channel.BUFFERED)

    /** Where the screen goes next, once each. */
    val exits: Flow<MultiviewExit> = exitChannel.receiveAsFlow()

    private var started = false
    private var hadPictures = false
    private var left = false
    private var gridGeneration: Int? = null

    /** True while pictures are being let go of for a full-screen player: an empty grid then is not a leave. */
    private var changing = false

    /** What the full-screen picture is in the grid, so Back can focus it again. */
    private var fullSource: TileSource? = null

    /** The picture that last had the sound, for the channel Back returns to. */
    private var lastSound: TileSource? = null

    /** The picture that had the focus when the entry stopped, so it has it again when the entry starts. */
    private var focusAtStop: TileSource? = null

    init {
        // The menu is a window of its own that the warning card's key handling can't reach: it closes when the warning starts.
        viewModelScope.launch {
            sleep.map { it is SleepState.Warning }.distinctUntilChanged().collect { warning ->
                if (warning) _menu.value = null
            }
        }
        viewModelScope.launch {
            grid.ui.collect { state ->
                // The picture the menu was opened for went away (it failed, was removed): the menu goes with it.
                _menu.value?.let { m -> if (m.index != null && state.tiles.getOrNull(m.index)?.source != m.source) _menu.value = null }
                state.soundTile?.let { lastSound = state.tiles.getOrNull(it)?.source }
                // A picture that is gone can not be the one to return to.
                if (started && !left && !changing && state.tiles.none { it.source == lastSound }) lastSound = null
                if (!started || left) return@collect
                // The sleep timer ran out: the pictures are already let go of; the guide shows, its preview held off.
                if (state.ended) {
                    previewHold?.hold()
                    finish(MultiviewExit.ToGuide)
                    return@collect
                }
                if (state.tiles.isNotEmpty()) hadPictures = true
                // A grid that had pictures and has none left (the last one removed, locks closed them) is done.
                // A grid let go of for the app being left (resting) comes back; one with nothing left does not.
                if (hadPictures && state.tiles.isEmpty() && !state.resting && !changing && _mode.value == GridMode.Grid) leave()
            }
        }
    }

    /** Enters the grid with the channel it was opened from; a second call (a recreated screen) does nothing. */
    fun start() {
        if (started) return
        started = true
        viewModelScope.launch {
            val entering = channelOf(enteringChannelId)
            if (entering == null) {
                finish(MultiviewExit.ToGuide)
                return@launch
            }
            gridGeneration = grid.open(entering)
            // The entering picture was put in the grid: an empty grid from here on is one that ended.
            hadPictures = true
        }
    }

    fun onFocus(index: Int?) = grid.focus(index)

    /**
     * The grid's entry stopped (the app was left, or something covers the entry): every picture is let go of and the
     * set is kept. A full-screen picture has already let go of the pictures, and its own player handles its stop.
     */
    fun entryStopped() {
        if (!started || left || _mode.value != GridMode.Grid) return
        val state = grid.ui.value
        state.focus?.let { focusAtStop = state.tiles.getOrNull(it)?.source }
        viewModelScope.launch { grid.releaseAll() }
    }

    /** The grid's entry started again: the pictures open one after another, locks looked at again first. */
    fun entryStarted() {
        if (!started || left || changing || _mode.value != GridMode.Grid) return
        val focus = focusAtStop
        viewModelScope.launch { grid.reopenAll(focus) }
    }

    /**
     * During the sleep timer's last minute any key keeps watching and does nothing else. True when the key was taken
     * for that.
     */
    fun consumeSleepWarning(): Boolean {
        if (sleep.value !is SleepState.Warning) return false
        sleepTimer?.keepWatching()
        return true
    }

    /** OK on the picture at [index]; null is the add tile. */
    fun onOk(index: Int?) {
        if (changing || left || _mode.value != GridMode.Grid || _picker.value != null || _menu.value != null) return
        val state = grid.ui.value
        val tile = index?.let { state.tiles.getOrNull(it) }
        if (tile == null) {
            if (state.canAdd) _picker.value = PickerRequest.Add
            return
        }
        when (val status = tile.status) {
            is TileStatus.Message -> if (status.offersPicker) openReplace(index) else grid.remove(index)
            is TileStatus.Closed -> openReplace(index)
            is TileStatus.Ended -> grid.remove(index)
            TileStatus.Connecting, TileStatus.Playing -> goFullScreen(index, tile.source)
        }
    }

    private fun openReplace(index: Int) {
        _picker.value = PickerRequest.Replace(index)
    }

    /** Lets go of every picture, and only then shows [source] full screen: no tile and the player never overlap. */
    private fun goFullScreen(index: Int, source: TileSource) {
        changing = true
        fullSource = source
        viewModelScope.launch {
            try {
                // A recording's position is saved on its row first: the recording player starts there.
                if (source is TileSource.Recording) grid.positionForFullScreen(index)
                grid.releaseAll()
                _mode.value = when (source) {
                    is TileSource.Live -> GridMode.FullLive(source.channelId)
                    is TileSource.Recording -> GridMode.FullRecording(source.id)
                }
            } finally {
                changing = false
            }
        }
    }

    /** Back from a full-screen picture: the grid shows again and its pictures open one after another. */
    fun fullScreenBack() {
        if (_mode.value == GridMode.Grid || left) return
        _mode.value = GridMode.Grid
        val focus = fullSource
        viewModelScope.launch { grid.reopenAll(focus) }
    }

    /** The player's own way back to the guide, taken from a full-screen picture: Multiview ends with it. */
    fun fullScreenExitToGuide() {
        if (_mode.value == GridMode.Grid) return
        finish(MultiviewExit.ToGuide)
    }

    /** The recording player offered its live channel: Multiview ends and that channel plays in the player. */
    fun fullScreenOpenLive(channelId: Long) {
        if (_mode.value == GridMode.Grid) return
        finish(MultiviewExit.ToPlayer(channelId))
    }

    /** Hold OK or Menu on the picture at [index] (null is the add tile): the grid's own quick menu. */
    fun onOptions(index: Int?) {
        if (changing || left || _mode.value != GridMode.Grid || _picker.value != null || _menu.value != null) return
        val state = grid.ui.value
        val tile = index?.let { state.tiles.getOrNull(it) ?: return }
        // The add tile has a menu only while it is shown.
        if (index == null && !MultiviewLayout.showsAddTile(state.tiles.size)) return
        _menu.value = GridMenuState(index, multiviewMenuItems(tile, state.canAdd).first(), tile?.source)
    }

    /** A tile of the grid's menu was chosen. */
    fun pickMenuItem(item: QuickItem) {
        val open = _menu.value ?: return
        val state = grid.ui.value
        val index = open.index
        when (item) {
            QuickItem.SLEEP -> _menu.value = open.copy(focus = item, sleepList = true)
            QuickItem.FULL_SCREEN -> {
                _menu.value = null
                val tile = index?.let { state.tiles.getOrNull(it) } ?: return
                goFullScreen(index, tile.source)
            }
            QuickItem.CHANGE_PICTURE -> {
                _menu.value = null
                if (index != null) openReplace(index)
            }
            QuickItem.REMOVE_PICTURE -> {
                _menu.value = null
                if (index != null) grid.remove(index)
            }
            QuickItem.ADD_PICTURE -> {
                _menu.value = null
                if (state.canAdd) _picker.value = PickerRequest.Add
            }
            QuickItem.PLAY_PAUSE -> {
                _menu.value = null
                if (index != null) grid.focus(index)
                grid.togglePlayPause()
            }
            QuickItem.LEAVE -> {
                _menu.value = null
                leave()
            }
            else -> Unit
        }
    }

    /** A row of the menu's list was chosen: the sleep timer is started or cancelled. */
    fun chooseMenu(item: QuickItem, key: String) {
        val open = _menu.value ?: return
        if (item != QuickItem.SLEEP || !open.sleepList) return
        applySleepChoice(sleepTimer, key)
        _menu.value = open.copy(sleepList = false)
    }

    /** Back from the list: the tiles again. */
    fun closeMenuPanel() {
        _menu.value = _menu.value?.copy(sleepList = false)
    }

    fun dismissMenu() {
        _menu.value = null
    }

    /** The play or pause key: pauses or resumes the focused picture when it is a recording; a live one is left alone. */
    fun onPlayPause() {
        if (changing || left || _mode.value != GridMode.Grid || _picker.value != null || _menu.value != null) return
        grid.togglePlayPause()
    }

    /** Back on the grid: the menu or the picker closes first; otherwise Multiview is left. */
    fun onBack() {
        if (_menu.value != null) {
            _menu.value = null
            return
        }
        if (_picker.value != null) {
            _picker.value = null
            return
        }
        if (_mode.value != GridMode.Grid) return
        leave()
    }

    /** Leaves Multiview for the live player on the channel that had the sound, else the one entered from. */
    fun leave() {
        val sound = (lastSound as? TileSource.Live)?.channelId
        finish(MultiviewExit.ToPlayer(sound ?: enteringChannelId))
    }

    fun remove(index: Int) = grid.remove(index)

    /** The picker chose [source]: it is added, or it replaces the picture the picker was opened for. */
    fun pick(source: TileSource) {
        when (val request = _picker.value) {
            PickerRequest.Add -> grid.add(source)
            is PickerRequest.Replace -> grid.replace(request.index, source)
            null -> Unit
        }
        _picker.value = null
    }

    fun closePicker() {
        _picker.value = null
    }

    private fun finish(exit: MultiviewExit) {
        if (left) return
        left = true
        _menu.value = null
        _picker.value = null
        grid.forget()
        exitChannel.trySend(exit)
    }

    /** The screen is gone for good (popped, not just covered): nothing of the grid is kept. */
    fun screenClosed() {
        // Leaving by Back or the menu already forgot the grid; a newer grid must not be forgotten by this late call.
        if (left) return
        left = true
        grid.forget(gridGeneration)
    }

    override fun onCleared() {
        screenClosed()
    }

    companion object {
        fun factory(channelId: Long, scope: ChannelScope): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as LoopholeApp
                val c = app.container
                MultiviewViewModel(
                    grid = c.multiview,
                    channelOf = { id -> c.db.channelDao().byId(id) },
                    enteringChannelId = channelId,
                    scope = scope,
                    viewScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
                    sleepTimer = c.sleepTimer,
                    previewHold = c.previewHold,
                )
            }
        }
    }
}
