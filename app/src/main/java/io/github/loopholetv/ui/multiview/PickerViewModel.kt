package io.github.loopholetv.ui.multiview

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.LoadState
import androidx.paging.LoadStates
import androidx.paging.PagingData
import androidx.paging.PagingSource
import androidx.paging.cachedIn
import androidx.paging.map
import io.github.loopholetv.AppContainer
import io.github.loopholetv.R
import io.github.loopholetv.data.db.AppDatabase
import io.github.loopholetv.data.db.ChannelEntity
import io.github.loopholetv.data.db.ChannelScope
import io.github.loopholetv.data.db.GroupRow
import io.github.loopholetv.data.db.RecordingEntity
import io.github.loopholetv.data.db.RecordingState
import io.github.loopholetv.data.db.displayName
import io.github.loopholetv.data.db.failClosed
import io.github.loopholetv.data.db.isChannelLocked
import io.github.loopholetv.data.parental.LockState
import io.github.loopholetv.data.profile.ProfileId
import io.github.loopholetv.data.repo.HistoryRepository
import io.github.loopholetv.data.repo.ScopedChannels
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.multiview.MultiviewUi
import io.github.loopholetv.multiview.TileSource
import io.github.loopholetv.record.playable
import io.github.loopholetv.ui.recordings.whenText
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** The four lists the picker offers. */
enum class PickerTab { CHANNELS, FAVOURITES, HISTORY, RECORDINGS }

/** Whether the picker adds a picture or replaces one (the picture at [Change.index]). */
sealed interface PickerMode {
    data object Add : PickerMode

    data class Change(val index: Int) : PickerMode
}

/**
 * One line of a list. [key] is a channel id, or a recording id when [recording]; [playlistId] belongs to a channel.
 * [title] and [subtitle] come from the provider or the user, so [toString] shows neither.
 */
data class PickerRow(
    val key: Long,
    val title: String,
    val subtitle: UiText?,
    /** The picture is already in the grid: the row is greyed and cannot be chosen. */
    val inGrid: Boolean,
    val recording: Boolean,
    /** A recording that is still being written. */
    val inProgress: Boolean,
    val playlistId: Long = 0,
) {
    override fun toString(): String = "PickerRow(recording=$recording, inGrid=$inGrid, inProgress=$inProgress)"

    /** What choosing this row puts in the grid. */
    internal fun source(): TileSource = if (recording) TileSource.Recording(key) else TileSource.Live(key, playlistId)
}

/** One entry of the groups list: All channels, or a group. [playlistName] is set only when several playlists carry groups. */
data class PickerGroup(
    val scope: ChannelScope,
    val label: UiText,
    val playlistName: String?,
    val count: Int?,
) {
    override fun toString(): String = "PickerGroup(count=$count)"
}

data class PickerUi(
    val tab: PickerTab,
    val title: UiText,
    /** The groups of the Channels tab; empty unless the player was opened on all channels. */
    val groups: List<PickerGroup>,
    /** The scope the Channels tab lists now. */
    val group: ChannelScope,
    /** The tabs offered, in order: every tab but Recordings in a Kids profile. */
    val tabs: List<PickerTab>,
    /** Whether a row can be chosen: false when the grid is full or the device's picture cap is reached. */
    val addOffered: Boolean,
    /** Why nothing can be added, when the device's cap (not the count) is the reason. */
    val notice: UiText?,
) {
    override fun toString(): String = "PickerUi(tab=$tab, groups=${groups.size}, addOffered=$addOffered)"
}

/** What the picker reads: the player's own lists, and this TV's recordings. */
interface PickerSource {
    /** A scope that can be listed now (a legacy group named only by title is looked up). */
    suspend fun resolve(scope: ChannelScope): ChannelScope

    /** The visible channels of [scope] in the player's order; locked ones are absent while the PIN is not entered. */
    fun channels(scope: ChannelScope): PagingSource<Int, ChannelEntity>

    /** The groups with visible channels. */
    fun groups(): Flow<List<GroupRow>>

    /** Recently watched channels, newest first. */
    fun history(): Flow<List<ChannelEntity>>

    /** Every recording row, newest first as the table keeps them; the picker keeps the playable ones. */
    fun recordings(): Flow<List<RecordingEntity>>
}

/** [PickerSource] over the same repositories the player's lists read. */
class DaoPickerSource(
    private val db: AppDatabase,
    private val scoped: ScopedChannels,
    private val history: HistoryRepository,
    /** Whose Favourites and history the picker lists. */
    private val profile: ProfileId,
) : PickerSource {
    override suspend fun resolve(scope: ChannelScope): ChannelScope = scoped.resolve(scope)

    override fun channels(scope: ChannelScope): PagingSource<Int, ChannelEntity> = scoped.pages(profile, scope)

    override fun groups(): Flow<List<GroupRow>> = db.channelDao().groups()

    override fun history(): Flow<List<ChannelEntity>> = history.recent(profile)

    override fun recordings(): Flow<List<RecordingEntity>> = db.recordDao().observeRecordings()
}

private const val PAGE_SIZE = 40

/** Focus moves faster than this pick nothing: only the one it rests on loads a list. */
private const val SETTLE_MS = 200L

/** The first value at once, every later one only after [ms] without a newer one. */
private fun <T> Flow<T>.settleAfterFirst(ms: Long): Flow<T> {
    var first = true
    return transformLatest { v ->
        if (!first) delay(ms)
        first = false
        emit(v)
    }
}

private val SETTLED = LoadState.NotLoading(endOfPaginationReached = true).let { LoadStates(it, it, it) }

/** A list that is all there is: its load states say so, so an empty one is known to be empty. */
private fun <T : Any> settled(list: List<T>): PagingData<T> = PagingData.from(list, SETTLED)

/**
 * The picker that adds a picture to the grid, or replaces one. The Channels tab lists the scope the player was opened
 * with, in its order; Favourites and History follow the player's lists; Recordings lists what the Recordings screen can
 * play. It opens no stream: [choose] only names a [TileSource] and the grid does the rest.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PickerViewModel(
    private val scope: ChannelScope,
    private val source: PickerSource,
    grid: Flow<MultiviewUi>,
    val mode: PickerMode = PickerMode.Add,
    /** True while the PIN is not entered: recordings of locked channels stay out of the list. */
    private val lockedNow: Flow<Boolean> = flowOf(false),
    /** Whether a channel is locked (its own lock or its group's); a failed lookup must say true. */
    private val channelLocked: suspend (playlistId: Long, key: String) -> Boolean = { _, _ -> false },
    private val clock: () -> Instant = Instant::now,
    private val zone: ZoneId = ZoneId.systemDefault(),
    /** Whether the profile in use is a Kids profile: no Recordings tab and no recording rows. */
    private val isKids: StateFlow<Boolean> = MutableStateFlow(false),
) : ViewModel() {
    private val tab = MutableStateFlow(PickerTab.CHANNELS)
    private val narrowed = MutableStateFlow<ChannelScope?>(null)
    private val resolved = MutableStateFlow<ChannelScope?>(null)
    private val gridUi: StateFlow<MultiviewUi> = grid.stateIn(viewModelScope, SharingStarted.Eagerly, MultiviewUi.EMPTY)
    private val inGrid: Flow<Set<TileSource>> = gridUi.map { g -> g.tiles.mapTo(HashSet()) { it.source } }.distinctUntilChanged()

    init {
        // Kids turning on while the Recordings tab is open moves the picker to the first tab left.
        viewModelScope.launch {
            isKids.collect { kids -> if (kids && tab.value == PickerTab.RECORDINGS) tab.value = PickerTab.CHANNELS }
        }
        viewModelScope.launch {
            // A lookup that fails leaves the scope as given; the list then shows its own empty or error state.
            resolved.value = try {
                source.resolve(scope)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                scope
            }
        }
    }

    private val shown: Flow<ChannelScope> = combine(resolved.filterNotNull(), narrowed) { base, pick -> pick ?: base }

    private val groupEntries: Flow<List<PickerGroup>> = resolved.filterNotNull().flatMapLatest { base ->
        if (base != ChannelScope.All) flowOf(emptyList()) else source.groups().map(::groupEntries)
    }

    val ui: StateFlow<PickerUi> = combine(tab, shown, groupEntries, gridUi, ::uiOf)
        .stateIn(viewModelScope, SharingStarted.Eagerly, uiOf(PickerTab.CHANNELS, scope, emptyList(), MultiviewUi.EMPTY))

    /** The rows of the tab and group shown now. */
    val rows: Flow<PagingData<PickerRow>> = combine(tab, shown, ::Pair)
        .distinctUntilChanged()
        .settleAfterFirst(SETTLE_MS)
        .flatMapLatest { (t, s) -> rowsOf(t, s) }
        .cachedIn(viewModelScope)

    fun select(tab: PickerTab) {
        if (tab == PickerTab.RECORDINGS && isKids.value) return
        this.tab.value = tab
    }

    /** Narrows the Channels tab to [scope], one of [PickerUi.groups]. */
    fun selectGroup(scope: ChannelScope) {
        narrowed.value = scope
    }

    /**
     * The picture [row] stands for, or null when it cannot be added: it is already in the grid, or the grid is full or
     * at the device's cap.
     */
    fun choose(row: PickerRow): TileSource? {
        if (!ui.value.addOffered) return null
        val picked = row.source()
        return picked.takeIf { it !in sourcesNow() }
    }

    private fun sourcesNow(): Set<TileSource> = gridUi.value.tiles.mapTo(HashSet()) { it.source }

    private fun uiOf(tab: PickerTab, group: ChannelScope, groups: List<PickerGroup>, grid: MultiviewUi): PickerUi {
        val offered = mode is PickerMode.Change || grid.canAdd
        return PickerUi(
            tab = tab,
            title = UiText.Res(if (mode is PickerMode.Add) R.string.multiview_add_title else R.string.multiview_change_picture_action),
            groups = groups,
            group = group,
            tabs = if (isKids.value) PickerTab.entries - PickerTab.RECORDINGS else PickerTab.entries,
            addOffered = offered,
            notice = if (offered) null else grid.addNotice,
        )
    }

    private fun groupEntries(rows: List<GroupRow>): List<PickerGroup> {
        val several = rows.map { it.playlistId }.distinct().size > 1
        val groups = rows.map { PickerGroup(ChannelScope.Group(it.playlistId, it.title), UiText.Raw(it.label), it.playlistName.takeIf { several }, it.count) }
        return listOf(PickerGroup(ChannelScope.All, UiText.Res(R.string.common_all_channels), null, null)) + groups
    }

    private fun rowsOf(tab: PickerTab, scope: ChannelScope): Flow<PagingData<PickerRow>> = when (tab) {
        PickerTab.CHANNELS -> pagedRows(scope)
        PickerTab.FAVOURITES -> pagedRows(ChannelScope.Favourites)
        PickerTab.HISTORY -> combine(source.history(), inGrid) { list, grid -> settled(list.map { channelRow(it, grid) }) }
        PickerTab.RECORDINGS -> combine(source.recordings(), lockedNow, inGrid, isKids) { all, locked, grid, kids ->
            // A Kids profile lists no recording, whatever tab was asked for.
            settled(if (kids) emptyList() else recordingRows(all, locked, grid))
        }
    }

    private fun pagedRows(scope: ChannelScope): Flow<PagingData<PickerRow>> =
        combine(Pager(PagingConfig(PAGE_SIZE, enablePlaceholders = false)) { source.channels(scope) }.flow, inGrid) { data, grid ->
            data.map { channelRow(it, grid) }
        }

    private fun channelRow(c: ChannelEntity, grid: Set<TileSource>) = PickerRow(
        key = c.id, title = c.displayName, subtitle = null, inGrid = TileSource.Live(c.id, c.playlistId) in grid,
        recording = false, inProgress = false, playlistId = c.playlistId,
    )

    private suspend fun recordingRows(all: List<RecordingEntity>, locked: Boolean, grid: Set<TileSource>): List<PickerRow> {
        val now = clock()
        val rows = ArrayList<PickerRow>()
        for (r in all.filter(::playable).sortedWith(compareByDescending<RecordingEntity> { it.start }.thenByDescending { it.id })) {
            if (locked && channelLocked(r.playlistId, r.channelKey)) continue
            rows += PickerRow(
                key = r.id, title = r.title, subtitle = recordingDetail(r, now), inGrid = TileSource.Recording(r.id) in grid,
                recording = true, inProgress = r.state == RecordingState.RECORDING, playlistId = r.playlistId,
            )
        }
        return rows
    }

    /** "Channel · Today, 20:00 · 45 min": the length is left out while the recording is being written. */
    private fun recordingDetail(r: RecordingEntity, now: Instant): UiText {
        val parts = listOfNotNull(UiText.Raw(r.channelName), whenText(r.start, now, zone), lengthOf(r))
        return parts.reduce { a, b -> UiText.Res(R.string.common_dot_join, listOf(a, b)) }
    }

    private fun lengthOf(r: RecordingEntity): UiText? {
        val from = r.startedAt ?: return null
        val to = r.endedAt ?: return null
        val minutes = ((to.toEpochMilli() - from.toEpochMilli()) / 60_000L).toInt()
        if (minutes < 1) return null
        val hours = minutes / 60
        val rest = minutes % 60
        return when {
            hours == 0 -> UiText.Res(R.string.vod_runtime_minutes_value, listOf(rest))
            rest == 0 -> UiText.Res(R.string.vod_runtime_hours_value, listOf(hours))
            else -> UiText.Res(R.string.vod_runtime_hours_minutes_value, listOf(hours, rest))
        }
    }

    companion object {
        /** Builds the view model from the app container; [grid] is the grid's own state, read for what is already in it. */
        fun factory(container: AppContainer, scope: ChannelScope, mode: PickerMode, grid: Flow<MultiviewUi>): ViewModelProvider.Factory =
            viewModelFactory {
                initializer {
                    val db = container.db
                    val profile = container.currentProfile()
                    PickerViewModel(
                        scope = scope,
                        source = DaoPickerSource(db, container.scopedChannels, container.history, profile),
                        grid = grid,
                        mode = mode,
                        lockedNow = container.parentalLock.state.map { it !is LockState.Unlocked },
                        channelLocked = { playlistId, key -> failClosed { db.lockDao().isChannelLocked(playlistId, key) } },
                        isKids = container.profiles.isKids,
                    )
                }
            }
    }
}
