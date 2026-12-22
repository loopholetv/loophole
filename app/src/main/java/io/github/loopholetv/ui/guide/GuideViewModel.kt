package io.github.loopholetv.ui.guide

import io.github.loopholetv.i18n.groupText
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.PagingSource
import androidx.paging.cachedIn
import io.github.loopholetv.LoopholeApp
import io.github.loopholetv.R
import io.github.loopholetv.cast.CastControls
import io.github.loopholetv.cast.CastState
import io.github.loopholetv.cast.NoCast
import io.github.loopholetv.data.db.ChannelEntity
import io.github.loopholetv.data.db.ChannelRef
import io.github.loopholetv.data.db.ChannelScope
import io.github.loopholetv.data.db.GroupRow
import io.github.loopholetv.data.db.GroupSort
import io.github.loopholetv.data.db.MAX_WINDOW_IDS
import io.github.loopholetv.data.db.ProgrammeEntity
import io.github.loopholetv.data.db.channelScopeFromArg
import io.github.loopholetv.data.db.failClosed
import io.github.loopholetv.data.db.isChannelLocked
import io.github.loopholetv.data.db.displayName
import io.github.loopholetv.data.db.label
import io.github.loopholetv.data.db.ref
import io.github.loopholetv.data.db.toArg
import io.github.loopholetv.data.profile.Profile
import io.github.loopholetv.data.profile.ProfileId
import io.github.loopholetv.data.repo.GuideKey
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.record.BookResult
import io.github.loopholetv.record.Mark
import io.github.loopholetv.record.MarkKey
import io.github.loopholetv.record.bookedChannelIds
import io.github.loopholetv.data.repo.channelListChanges
import io.github.loopholetv.data.repo.guideKey
import io.github.loopholetv.player.Playback
import io.github.loopholetv.player.PlaybackState
import io.github.loopholetv.player.PreviewHold
import io.github.loopholetv.player.catchup.ArchiveRequest
import io.github.loopholetv.data.catchup.catchup
import io.github.loopholetv.data.settings.GuideAction
import io.github.loopholetv.data.settings.KeyBindings
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.receiveAsFlow
import io.github.loopholetv.ui.common.numberedName
import io.github.loopholetv.ui.manage.EditActions
import io.github.loopholetv.ui.manage.asEditActions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import io.github.loopholetv.data.parental.LockState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/**
 * A row of the groups column: Favourites, All channels, then each playlist's groups. [playlistName]
 * and [sortMode] are set for playlist groups only (headings and group options).
 */
data class GroupItem(
    val scope: ChannelScope,
    val label: UiText,
    val count: Int,
    val playlistName: String = "",
    val sortMode: GroupSort = GroupSort.PLAYLIST,
)

/** A line of the groups column: a playlist heading (display only) or a group. */
sealed interface GroupEntry {
    /** Precedes [playlistId]'s groups when the groups come from two or more playlists. */
    data class Heading(val playlistId: Long, val name: String) : GroupEntry

    data class Item(val group: GroupItem) : GroupEntry
}

private val GroupItem.playlistId: Long? get() = (scope as? ChannelScope.Group)?.playlistId

/**
 * The groups column's lines: [groups] as given, with a heading before each playlist's groups when
 * they come from two or more playlists. Follows the list order, never `GroupRow.order`. Each
 * playlist gets one heading at most, before its first group (the list keys headings by playlist,
 * so a list that interleaved playlists must not repeat one).
 */
fun withHeadings(groups: List<GroupItem>): List<GroupEntry> {
    val playlists = groups.mapNotNullTo(HashSet()) { it.playlistId }
    if (playlists.size < 2) return groups.map(GroupEntry::Item)
    val out = ArrayList<GroupEntry>(groups.size + playlists.size)
    val headed = HashSet<Long>()
    for (g in groups) {
        val id = g.playlistId
        if (id != null && headed.add(id)) out += GroupEntry.Heading(id, g.playlistName)
        out += GroupEntry.Item(g)
    }
    return out
}

/** [channel] when it is shown in the guide (not hidden, group not hidden, playlist on), else null. */
fun visibleOnly(channel: ChannelEntity?): ChannelEntity? = channel?.takeIf { it.visible }

/** A hide or move that couldn't be saved. */
private val EDIT_FAILED = UiText.Res(R.string.guide_notice_edit_failed)

/** Only a playlist's groups have options (Favourites and All channels don't). */
fun hasGroupOptions(group: GroupItem): Boolean = group.scope is ChannelScope.Group

/** What Move mode reorders: favourites, a channel within its group, or a group. */
enum class MoveKind { FAVOURITE, GROUP_CHANNEL, GROUP }

/** "guide number  display name" (just the name when [showNumber] is off): how the preview and the info area name a channel. */
fun channelLabel(channel: ChannelEntity, showNumber: Boolean): String =
    numberedName(channel.guideNumber, channel.displayName, showNumber)

/**
 * The grid area's message for an empty list, or null: no playlist at all (setup was skipped),
 * playlists that are all turned off, or an empty Favourites group.
 */
fun emptyHintFor(
    allPlaylistsOff: Boolean,
    scope: ChannelScope,
    listEmpty: Boolean,
    noPlaylists: Boolean = false,
    kids: Boolean = false,
): UiText? = when {
    // A Kids profile cannot add a playlist or copy a setup, so its hint names neither.
    noPlaylists && kids -> UiText.Res(R.string.kids_no_playlist_hint)
    noPlaylists -> UiText.Res(R.string.guide_no_playlist_hint)
    allPlaylistsOff -> UiText.Res(R.string.guide_playlists_off_hint)
    scope == ChannelScope.Favourites && listEmpty -> UiText.Res(R.string.guide_favourites_empty_hint)
    else -> null
}

/** One scope's channel list ([flow] is cached for as long as [scope] stays selected). */
class ScopePages(val scope: ChannelScope, val flow: Flow<PagingData<ChannelEntity>>)

/** What OK on a guide slot does. */
sealed interface OkAction {
    data object Previewed : OkAction
    data class OpenPlayer(val channelId: Long) : OkAction
    data class ShowDetails(val programme: ProgrammeEntity) : OkAction

    /** A finished programme from the channel's archive: playing from [from], to open full screen. */
    data class PlayArchive(val channelId: Long, val from: Instant) : OkAction
}

/** What a guide button asks the screen to do (see [GuideViewModel.onGuideKey]). */
sealed interface GuideEvent {
    /** Scroll the channel list by [rows] (negative: up), focus moving with it. */
    data class PageRows(val rows: Int) : GuideEvent

    data object OpenSearch : GuideEvent
    data object OpenSettings : GuideEvent

    /** A catch-up OK the stream budget let through later: open it full screen as [OkAction.PlayArchive] does. */
    data class OpenArchive(val action: OkAction.PlayArchive) : GuideEvent
}

/** Guide actions that go on while their button is held. */
private val REPEATABLE = setOf(GuideAction.PAGE_UP, GuideAction.PAGE_DOWN, GuideAction.DAY_BACK, GuideAction.DAY_FORWARD)

/** Half-hour steps in a day: Rewind and Fast-forward move the window this far. */
private const val DAY_STEPS = 48

/** What the info area describes; [programme] null means no guide data for that slot. */
data class FocusedProgramme(val channel: ChannelEntity, val programme: ProgrammeEntity?)

/**
 * Programmes loaded for [keys] (the rows around the visible ones) over [range]; each key's list is
 * at its shown (time-shifted) times.
 */
data class ProgrammeSlice(
    val keys: Set<GuideKey>,
    val range: TimeWindow?,
    val byKey: Map<GuideKey, List<ProgrammeEntity>>,
) {
    companion object {
        val EMPTY = ProgrammeSlice(emptySet(), null, emptyMap())
    }
}

const val GROUP_FOCUS_DEBOUNCE_MS = 250L

/** Channel-table commits within this long of each other reload the guide's list once. */
const val CHANNEL_RELOAD_DEBOUNCE_MS = 300L

/** How long the start waits for the groups list before giving up on the remembered group. */
private const val GROUPS_WAIT_MS = 2_000L

/** The preview's notice while a recording holds the stream: the channel's name, or none for a locked channel. */
private fun previewText(channel: String): UiText =
    if (channel.isEmpty()) UiText.Res(R.string.guide_preview_recording_hidden) else UiText.Res(R.string.guide_preview_recording, listOf(channel))

/** The booking's caveats as one line, or null when it has none. */
internal fun BookResult.Booked.warning(): UiText? = listOfNotNull<UiText>(
    clash?.let { UiText.Res(R.string.guide_booking_clash, listOf(it.title)) },
    fallback?.let { UiText.Res(R.string.guide_booking_fallback, listOf(it.name)) },
    UiText.Res(R.string.guide_booking_may_not_fit).takeIf { mayNotFit },
).reduceOrNull { line, next -> UiText.Res(R.string.guide_booking_join, listOf(line, next)) }

/** The channel loading or playing; null when idle or failed. */
private fun PlaybackState.playingChannelId(): Long? = when (this) {
    is PlaybackState.Buffering -> channelId
    is PlaybackState.Playing -> channelId
    else -> null
}

private fun PlaybackState.channelIdOrNull(): Long? = when (this) {
    is PlaybackState.Buffering -> channelId
    is PlaybackState.Playing -> channelId
    is PlaybackState.Error -> channelId
    PlaybackState.Idle -> null
}

@OptIn(ExperimentalCoroutinesApi::class)
class GuideViewModel(
    groupRows: Flow<List<GroupRow>>,
    private val channelPages: (scope: ChannelScope) -> PagingSource<Int, ChannelEntity>,
    /** Programmes per guide key over a shown window, time-shifted (`ShiftedProgrammes.inWindow`). */
    private val programmes: (keys: Collection<GuideKey>, from: Instant, to: Instant) -> Flow<Map<GuideKey, List<ProgrammeEntity>>>,
    /** One-shot read of the end of the last guide programme (a full-table scan: never observe it). */
    private val latestStop: suspend () -> Instant?,
    private val playback: Playback,
    private val clock: () -> Instant = Instant::now,
    private val zone: ZoneId = ZoneId.systemDefault(),
    /** The programme airing now on [channel] at its time shift (DB lookup), for when it is outside the loaded slice. */
    private val nowFor: suspend (channel: ChannelEntity) -> ProgrammeEntity? = { null },
    /** A visible channel by id (null when gone, hidden or its playlist is off). */
    private val channelById: suspend (id: Long) -> ChannelEntity? = { null },
    /** Favourites whose channel is present (the Favourites row's count). */
    favouriteCount: Flow<Int> = flowOf(0),
    /** Every stored favourite (the ★ marker and the options' Add/Remove). */
    favouriteRefs: Flow<Set<ChannelRef>> = emptyFlow(),
    /** Adds or removes a favourite; returns whether it is one now. */
    toggleFavourite: suspend (ChannelEntity) -> Boolean = { false },
    /** Moves a favourite one place (direction < 0: earlier); false at either end. */
    moveFavourite: suspend (ChannelEntity, Int) -> Boolean = { _, _ -> false },
    /** The group chosen last time. */
    private val initialScope: suspend () -> ChannelScope = { ChannelScope.All },
    /** Remembers the chosen group for the next start. */
    private val saveScope: suspend (ChannelScope) -> Unit = {},
    /** Hide and move edits; the options' other edits go through ChannelEditHost / GroupEditHost. */
    private val edits: EditActions = NoEdits,
    /** How many playlists are turned on. */
    playlistsOn: Flow<Int> = flowOf(1),
    /** Whether any playlist exists at all. */
    playlistsExist: Flow<Boolean> = flowOf(true),
    /** Whether any film / show is available to browse (the rail's Movies / Series). */
    hasFilms: Flow<Boolean> = flowOf(false),
    hasShows: Flow<Boolean> = flowOf(false),
    /** Whether a PIN exists: only then does the side menu list its lock item. */
    hasPin: Flow<Boolean> = flowOf(false),
    /** The live profiles: the side menu lists the profile switch only with two or more. */
    profiles: Flow<List<Profile>> = flowOf(emptyList()),
    /** The profile in use when the guide opened, shown by the profile item; none known shows the item's own icon. */
    activeProfile: ProfileId? = null,
    /** Whether the profile in use is a Kids profile: no bookings, no house-level edits, a shorter side menu. */
    private val isKids: StateFlow<Boolean> = MutableStateFlow(false),
    /** Set when the player stopped on purpose (external player, sleep timer): come back idle. */
    private val previewHold: PreviewHold = PreviewHold(),
    /** Fires when the sleep timer has stopped playback. */
    sleepExpired: Flow<Unit> = emptyFlow(),
    /** Remote button bindings; the guide's table decides what a non-arrow button does here. */
    keyBindings: Flow<KeyBindings> = flowOf(KeyBindings.DEFAULT),
    /** This TV's cast, if one runs: the info area offers to stop it. */
    private val cast: CastControls = NoCast,
    /** Fires after every committed change to the channel list's tables (channels, favourites). */
    private val channelChanges: Flow<Unit> = emptyFlow(),
    /** Told whether the guide (and so its preview) is on screen. */
    private val previewVisible: (Boolean) -> Unit = {},
    /**
     * Asked before the preview opens a channel, live or (live false) from its archive; false when a
     * recording keeps the provider's stream (it may ask the viewer first).
     */
    private val beforePlay: suspend (channel: ChannelEntity, live: Boolean) -> Boolean = { _, _ -> true },
    /** What is booked on each guide cell (the reminder and recording markers). */
    marks: Flow<Map<MarkKey, Mark>> = flowOf(emptyMap()),
    /** Books and cancels reminders and recordings. */
    private val schedule: ScheduleActions = NoSchedule,
    /** The name of the channel whose recording holds the stream the preview would use; null otherwise. */
    previewTaken: StateFlow<String?> = MutableStateFlow(null),
    /** Channels with a recording running now (their options offer "Stop recording"). */
    recordingChannelIds: Flow<Set<Long>> = flowOf(emptySet()),
    /** A channel by playlist and key, for opening a showing from another screen. */
    private val channelByKey: suspend (playlistId: Long, key: String) -> ChannelEntity? = { _, _ -> null },
    /** The programmes on [channel] from shown time `at` on (time-shifted), the one airing then first. */
    private val programmesFrom: suspend (channel: ChannelEntity, at: Instant) -> List<ProgrammeEntity> = { _, _ -> emptyList() },
    /** What the PIN currently allows; going back to Locked clears a preview of a locked channel. */
    lockState: Flow<LockState> = emptyFlow(),
    /** Whether channel [channelId] is locked and the PIN is not entered (its own lock or its group's). */
    private val isLocked: suspend (channelId: Long) -> Boolean = { false },
    /** Whether the full-screen live player is on screen: it owns the stream, and a relock leaves it playing. */
    private val playerShowing: () -> Boolean = { false },
) : ViewModel() {

    /** The details of the showing [at] names, or null when its channel is gone or hidden, or the guide no longer lists it. */
    suspend fun detailsAt(at: GuideAt): DetailsTarget? {
        val channel = visibleOnly(channelByKey(at.playlistId, at.channelKey)) ?: return null
        val programme = programmeAt(programmesFrom(channel, Instant.ofEpochMilli(at.startMs)), at.startMs) ?: return null
        return DetailsTarget(channel, programme)
    }

    /** True while this TV casts to the other TVs (the "Casting" banner shows). */
    val casting: StateFlow<Boolean> = cast.state.map { it is CastState.Casting }.distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, cast.state.value is CastState.Casting)

    /** The banner's Stop casting. */
    fun stopCasting() = cast.stopCasting()

    private val bindings: StateFlow<KeyBindings> = keyBindings
        .catch { emit(KeyBindings.DEFAULT) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, KeyBindings.DEFAULT)

    private val _events = Channel<GuideEvent>(Channel.BUFFERED)

    /** One-shot requests from the guide buttons (page scroll, Search, Settings). */
    val events: Flow<GuideEvent> = _events.receiveAsFlow()

    // Not properties named like the public functions below (a call would resolve to the function).
    private val toggleFavouriteOp = toggleFavourite
    private val moveFavouriteOp = moveFavourite

    val groups: StateFlow<List<GroupItem>> = combine(groupRows, favouriteCount) { rows, favourites ->
        listOf(
            GroupItem(ChannelScope.Favourites, ChannelScope.Favourites.label(), favourites),
            GroupItem(ChannelScope.All, ChannelScope.All.label(), rows.sumOf { it.count }),
        ) + rows.map {
            GroupItem(ChannelScope.Group(it.playlistId, it.title), groupText(it.label), it.count, it.playlistName, it.sortMode)
        }
    }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** [groups] with the playlist headings. */
    val groupEntries: StateFlow<List<GroupEntry>> = groups.map(::withHeadings)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** The side rail's entries: Movies and Series only while there are films / shows, Locked channels only with a PIN. */
    val railItems: StateFlow<List<RailItem>> =
        combine(hasFilms, hasShows, hasPin, profiles.map { it.size >= 2 }.distinctUntilChanged(), isKids, ::railItemsFor)
            .distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.Eagerly, railItemsFor(films = false, shows = false, pin = false))

    /** The profile in use, for the avatar of the profile item; null until the profiles are known. */
    val railProfile: StateFlow<Profile?> = profiles.map { all -> all.firstOrNull { it.id == activeProfile } }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Playlists exist but every one is turned off: the grid says so. */
    val allPlaylistsOff: StateFlow<Boolean> = combine(playlistsExist, playlistsOn) { exist, on -> exist && on == 0 }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** There is no playlist at all: the grid says how to add one. */
    val noPlaylists: StateFlow<Boolean> = playlistsExist.map { !it }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    private val _selectedScope = MutableStateFlow<ChannelScope>(ChannelScope.All)
    val selectedScope: StateFlow<ChannelScope> = _selectedScope.asStateFlow()

    /** Keeps the current scope's paging cache alive; cancelled when the scope changes. */
    private var pagesJob: Job? = null

    @OptIn(FlowPreview::class)
    private fun pagesFor(scope: ChannelScope): ScopePages {
        pagesJob?.cancel()
        val job = SupervisorJob(viewModelScope.coroutineContext[Job])
        pagesJob = job
        val pagesScope = CoroutineScope(viewModelScope.coroutineContext + job)
        // The source being shown. Room's paging source ignores a change notice that arrives while
        // its first load is still running, so a change committed right after another (a playlist
        // import, then the guide linking its channels) could leave the list on the earlier rows
        // until the app restarts. So once a burst of commits settles, the current source is
        // invalidated here too, but only when no new source was made since the burst's last
        // change: a source made after it has read that change already.
        val current = java.util.concurrent.atomic.AtomicReference<PagingSource<Int, ChannelEntity>?>(null)
        val made = java.util.concurrent.atomic.AtomicInteger(0)
        val flow = Pager(PAGING) { channelPages(scope).also { current.set(it); made.incrementAndGet() } }.flow
            .cachedIn(pagesScope)
        pagesScope.launch {
            val madeAtLastChange = java.util.concurrent.atomic.AtomicInteger(0)
            channelChanges.onEach { madeAtLastChange.set(made.get()) }.debounce(CHANNEL_RELOAD_DEBOUNCE_MS).collect {
                if (made.get() == madeAtLastChange.get()) current.get()?.takeUnless { it.invalid }?.invalidate()
            }
        }
        return ScopePages(scope, flow)
    }

    private val _pages = MutableStateFlow<ScopePages?>(null)

    /**
     * The selected scope's channel list: a new [ScopePages.flow] for every scope, so a list the
     * screen collects never presents another scope's rows (no stale rows to land focus on, and an
     * empty list is really this scope's). The screen takes the scope from here, not [selectedScope].
     * Null at start until the remembered group is known, so no list is loaded only to be replaced.
     */
    val pages: StateFlow<ScopePages?> = _pages.asStateFlow()

    private fun setScope(scope: ChannelScope) {
        if (scope == _selectedScope.value && _pages.value != null) return
        if (_moveKind.value != MoveKind.GROUP) endMove()
        _pages.value = pagesFor(scope)
        _selectedScope.value = scope
    }

    val favourites: StateFlow<Set<ChannelRef>> = favouriteRefs
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    /** Reminders and recordings by guide cell (guide channel id and start), for the markers. */
    val marks: StateFlow<Map<MarkKey, Mark>> = marks
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    /** [marks] by guide channel, then programme start: a row looks its cells up without building keys. */
    val marksByChannel: StateFlow<Map<String, Map<Instant, Mark>>> = this.marks
        .map { all ->
            val byChannel = HashMap<String, HashMap<Instant, Mark>>()
            for ((k, mark) in all) byChannel.getOrPut(k.epgChannelId) { HashMap() }[Instant.ofEpochMilli(k.startMs)] = mark
            byChannel as Map<String, Map<Instant, Mark>>
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    private val _bookingsChanged = MutableStateFlow(0)

    /** Counts finished bookings and cancellations: a change under a stronger booking leaves [marks] equal, so lookups key on this too. */
    val bookingsChanged: StateFlow<Int> = _bookingsChanged.asStateFlow()

    suspend fun bookingsOf(c: ChannelEntity, p: ProgrammeEntity): CellBookings = schedule.bookingsFor(c, p)

    /** Channels recording now. */
    val recordingChannelIds: StateFlow<Set<Long>> = recordingChannelIds
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    /** Shown over the preview while a recording holds the stream. */
    val previewNotice: StateFlow<UiText?> = previewTaken
        .map { channel -> channel?.let(::previewText) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, previewTaken.value?.let(::previewText))

    private val _bookingWarning = MutableStateFlow<UiText?>(null)

    /** What a booking could not avoid ("Clashes with <title>", "from <playlist>", "May not fit"), under the buttons. */
    val bookingWarning: StateFlow<UiText?> = _bookingWarning.asStateFlow()

    fun clearBookingWarning() {
        _bookingWarning.value = null
    }

    fun remind(c: ChannelEntity, p: ProgrammeEntity) = book { schedule.remind(c, p) }

    fun remindSeries(c: ChannelEntity, p: ProgrammeEntity) = book { schedule.remindSeries(c, p) }

    fun record(c: ChannelEntity, p: ProgrammeEntity) = book(clearWarning = false) { warn(schedule.record(c, p)) }

    fun recordSeries(c: ChannelEntity, p: ProgrammeEntity) = book { schedule.recordSeries(c, p) }

    fun recordNow(c: ChannelEntity) = book(clearWarning = false) { warn(schedule.recordNow(c)) }

    fun stopRecording(c: ChannelEntity) = book { schedule.stopRecording(c) }

    fun cancel(c: ChannelEntity, p: ProgrammeEntity, mark: Mark) = book { schedule.cancelFor(c, p, mark) }

    /** Bookings run one at a time, in the order pressed (a second press never overtakes the first). */
    private val bookings = Mutex()

    /** A repeated Record press answers "already booked" and must not wipe the first one's warning, so those two keep it. */
    private fun book(clearWarning: Boolean = true, block: suspend () -> Unit) {
        // A Kids profile books and cancels nothing; what is booked already keeps running.
        if (isKids.value) return
        viewModelScope.launch {
            if (clearWarning) _bookingWarning.value = null
            runCatching { bookings.withLock { block() } }.onFailure { if (it is CancellationException) throw it }
            _bookingsChanged.value++
        }
    }

    private fun warn(result: BookResult) {
        if (result is BookResult.Booked) _bookingWarning.value = result.warning()
    }

    private val _notice = MutableStateFlow<UiText?>(null)

    /** A one-shot message for a toast ("Added to favourites"); see [consumeNotice]. */
    val notice: StateFlow<UiText?> = _notice.asStateFlow()

    fun consumeNotice() {
        _notice.value = null
    }

    private val _moving = MutableStateFlow<ChannelEntity?>(null)

    /** The channel being reordered (Move mode: a favourite, or a channel within its group), or null. */
    val moving: StateFlow<ChannelEntity?> = _moving.asStateFlow()

    private val _movingGroup = MutableStateFlow<GroupItem?>(null)

    /** The group being reordered (group Move mode), or null. */
    val movingGroup: StateFlow<GroupItem?> = _movingGroup.asStateFlow()

    private val _moveKind = MutableStateFlow<MoveKind?>(null)

    /** What Move mode reorders; null when not moving. */
    val moveKind: StateFlow<MoveKind?> = _moveKind.asStateFlow()

    /** Keeps toggles and moves in press order. */
    private val favouriteOps = Mutex()

    /** Adds [c] to the favourites (at the end) or removes it; the result shows as [notice]. */
    fun toggleFavourite(c: ChannelEntity) {
        viewModelScope.launch {
            val added = runCatching { favouriteOps.withLock { toggleFavouriteOp(c) } }.getOrElse {
                _notice.value = UiText.Res(R.string.common_favourites_failed)
                return@launch
            }
            if (!added && _moveKind.value == MoveKind.FAVOURITE && _moving.value?.id == c.id) endMove()
            _notice.value = UiText.Res(if (added) R.string.common_favourite_added else R.string.common_favourite_removed)
        }
    }

    /** Whether [c] can be moved within the shown list: the list is one group and [c] is in it. */
    fun canMoveInGroup(c: ChannelEntity): Boolean {
        val scope = _pages.value?.scope as? ChannelScope.Group ?: return false
        return c.playlistId == scope.playlistId && c.groupTitle == scope.title
    }

    /**
     * Move mode for [c]: in the Favourites list on a favourite, or in a group's list on one of
     * its channels; anywhere else nothing happens.
     */
    fun startMove(c: ChannelEntity) {
        val kind = when {
            _pages.value?.scope == ChannelScope.Favourites && c.ref in favourites.value -> MoveKind.FAVOURITE
            canMoveInGroup(c) && !isKids.value -> MoveKind.GROUP_CHANNEL
            else -> return
        }
        _movingGroup.value = null
        _moving.value = c
        _moveKind.value = kind
    }

    /** Group Move mode for [group] (a playlist's group only). */
    fun startGroupMove(group: GroupItem) {
        if (isKids.value || !hasGroupOptions(group)) return
        pendingGroup?.cancel()
        pendingGroup = null
        _moving.value = null
        _movingGroup.value = group
        _moveKind.value = MoveKind.GROUP
    }

    /** Moves whatever is in Move mode one place up (direction < 0) or down. */
    fun moveBy(direction: Int) {
        val kind = _moveKind.value ?: return
        val channel = _moving.value
        val group = _movingGroup.value?.scope as? ChannelScope.Group
        // A press while the previous move is still running is dropped, not queued: queued moves
        // would carry on after the key is released on a slow device.
        if (moveJob?.isActive == true) return
        moveJob = viewModelScope.launch {
            try {
                when (kind) {
                    MoveKind.FAVOURITE -> if (channel != null) favouriteOps.withLock { moveFavouriteOp(channel, direction) }
                    MoveKind.GROUP_CHANNEL -> if (channel != null) edits.move(channel, direction)
                    MoveKind.GROUP -> if (group != null) edits.moveGroup(group.playlistId, group.title, direction)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // A failed favourites move is silent; a group or channel move shows a notice.
                if (kind != MoveKind.FAVOURITE) _notice.value = EDIT_FAILED
            }
        }
    }

    private var moveJob: Job? = null

    fun endMove() {
        _moving.value = null
        _movingGroup.value = null
        _moveKind.value = null
    }

    /**
     * Hides [c]. A previewing [c] stops first, so its stream never plays on under an empty
     * preview, and a Move of it ends. The screen moves focus off its row before calling this.
     */
    fun hideChannel(c: ChannelEntity) {
        if (_previewing.value?.id == c.id) stopPreview()
        if (_moving.value?.id == c.id) endMove()
        if (_focused.value?.channel?.id == c.id) _focused.value = null
        // Its group's last channel: the group leaves the column with it, so unless the screen is
        // already on its way to another group, the list goes to All channels.
        if (isLastOfShownGroup(c) && pendingGroup == null) setScope(ChannelScope.All)
        edit { edits.setHidden(c.ref, true) }
    }

    /** Whether [c] is the only channel of the group whose list is shown (hiding it removes the group). */
    fun isLastOfShownGroup(c: ChannelEntity): Boolean {
        if (!canMoveInGroup(c)) return false
        val scope = _pages.value?.scope ?: return false
        return (groups.value.firstOrNull { it.scope == scope }?.count ?: 0) <= 1
    }

    /** Runs a hide or move; a failure shows [EDIT_FAILED] (the row stays as it was). */
    private fun edit(block: suspend () -> Unit) {
        // The channel and group edits are shared by every profile and every linked TV: not from a Kids profile.
        if (isKids.value) return
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _notice.value = EDIT_FAILED
            }
        }
    }

    /**
     * Hides [group], so every channel of it. A preview from it stops; when it is the shown list
     * and no other group is about to be shown, the list goes to All channels.
     */
    fun hideGroup(group: GroupItem) {
        val scope = group.scope as? ChannelScope.Group ?: return
        val previewing = _previewing.value
        if (previewing != null && previewing.playlistId == scope.playlistId && previewing.groupTitle == scope.title) {
            stopPreview()
        }
        val focusedChannel = _focused.value?.channel
        if (focusedChannel != null && focusedChannel.playlistId == scope.playlistId && focusedChannel.groupTitle == scope.title) {
            _focused.value = null
        }
        if (_movingGroup.value?.scope == scope) endMove()
        if (_selectedScope.value == scope && pendingGroup == null) setScope(ChannelScope.All)
        edit { edits.setGroupHidden(scope.playlistId, scope.title, true) }
    }

    /**
     * Channel [id] was edited (rename, logo, TV guide, time shift): the info area and the preview
     * show its new values. The preview is not replayed (same channel, same stream).
     */
    fun onChannelEdited(id: Long) {
        val before = _focused.value
        viewModelScope.launch {
            val fresh = channelById(id) ?: return@launch
            // A focus change meanwhile (the grid refocusing the edited row) already carries the
            // fresh row and its block: never overwrite it with an older snapshot.
            _focused.value?.takeIf { it === before }?.let { f ->
                // A changed time shift moves the programmes: show what airs now instead.
                if (f.channel.id == id) {
                    val keep = f.channel.epgShiftMinutes == fresh.epgShiftMinutes && f.channel.guideEpgId == fresh.guideEpgId
                    _focused.value = FocusedProgramme(fresh, if (keep) f.programme else null)
                }
            }
            if (_previewing.value?.id == id) _previewing.value = fresh
        }
    }

    private fun stopPreview() {
        newRequest()
        _previewing.value = null
        playback.stop()
    }

    private var pendingGroup: Job? = null
    private var pendingScope: ChannelScope = ChannelScope.All

    /**
     * Focusing a group switches the channel list to it after [GROUP_FOCUS_DEBOUNCE_MS], so scrolling
     * quickly through the groups column doesn't restart paging for every group passed.
     */
    fun onGroupFocused(scope: ChannelScope) {
        // Group Move mode: focus follows the moved group; the channel list stays.
        if (_moveKind.value == MoveKind.GROUP) return
        pendingGroup?.cancel()
        pendingGroup = null
        if (scope == _selectedScope.value) return
        pendingScope = scope
        pendingGroup = viewModelScope.launch {
            delay(GROUP_FOCUS_DEBOUNCE_MS)
            pendingGroup = null
            setScope(scope)
        }
    }

    /**
     * Focus left the groups column (grid, channels, rail): switch to the pending group now, so the
     * list never changes later under a focused cell.
     */
    fun commitPendingGroup() {
        val job = pendingGroup ?: return
        job.cancel()
        pendingGroup = null
        setScope(pendingScope)
    }

    /** Immediate switch (OK on a group). */
    fun selectGroup(scope: ChannelScope) {
        pendingGroup?.cancel()
        pendingGroup = null
        setScope(scope)
    }

    /** Last read of [latestStop]; refreshed at start, on screen start and when a forward shift is blocked. */
    private var latestEnd: Instant? = null
    private var latestEndJob: Job? = null

    private fun refreshLatestEnd() {
        latestEndJob?.cancel()
        latestEndJob = viewModelScope.launch { latestEnd = latestStop() }
    }

    init {
        refreshLatestEnd()
    }

    /** The guide's current time (the injected clock). */
    fun now(): Instant = clock()

    private val _window = MutableStateFlow(initialWindow(clock(), zone))
    val window: StateFlow<TimeWindow> = _window.asStateFlow()

    private val _windowShifted = MutableStateFlow(false)

    /** Whether the window was moved away from now (past or future); if not, it follows the clock. */
    val windowShifted: StateFlow<Boolean> = _windowShifted.asStateFlow()

    private val _pastWindow = MutableStateFlow(false)

    /** Whether the window starts before the "now" window (looking back on a catch-up channel). */
    val pastWindow: StateFlow<Boolean> = _pastWindow.asStateFlow()

    /**
     * How far back the archive reached (now − its limit) on the row whose limit the past window
     * last moved within, so the window can follow that limit as the clock moves it on.
     */
    private var archiveSpan: Duration? = null

    /**
     * Moves the window by [steps] half hours (Right/Left at a strip's edge); returns false when it
     * is already at the limit: the guide's end, or the focused row's [earliest] (its archive
     * limit; null: "now", the row has no past).
     */
    fun shiftWindow(steps: Int, earliest: Instant? = null): Boolean {
        val now = clock()
        val next = shiftWindow(_window.value, steps, now, zone, latestEnd, earliest)
        if (next == _window.value) {
            if (steps > 0) requeryLimitFor(steps)
            return false
        }
        applyWindow(next, now)
        // Only a row whose archive holds the new window sets the limit the window follows: a row
        // with a shorter archive (moving within a window reached on another row) never pulls the
        // window forward on the next tick.
        if (earliest != null && _pastWindow.value && next.start >= floorToHalfHour(earliest, zone)) {
            archiveSpan = Duration.between(earliest, now)
        }
        return true
    }

    private fun applyWindow(next: TimeWindow, now: Instant) {
        val nowStart = initialWindow(now, zone).start
        _window.value = next
        _windowShifted.value = next.start != nowStart
        _pastWindow.value = next.start < nowStart
        if (!_pastWindow.value) archiveSpan = null
    }

    private var blockedSteps = 0

    /**
     * A forward shift hit the clamp: the guide may have grown since the last read, so re-read the
     * limit (one query in flight at a time; presses meanwhile are folded into it) and apply the
     * shift if the new limit allows it.
     */
    private fun requeryLimitFor(steps: Int) {
        blockedSteps += steps
        if (latestEndJob?.isActive == true) return
        latestEndJob = viewModelScope.launch {
            latestEnd = latestStop()
            val pending = blockedSteps
            blockedSteps = 0
            val now = clock()
            val next = shiftWindow(_window.value, pending, now, zone, latestEnd)
            if (next != _window.value) applyWindow(next, now)
        }
    }

    /** Snaps the window back to "now" (Back while shifted); false when it already was there. */
    fun resetWindow(): Boolean {
        val now = clock()
        val nowWindow = initialWindow(now, zone)
        val changed = _window.value != nowWindow
        applyWindow(nowWindow, now)
        return changed
    }

    /**
     * Called by the screen's clock tick: an unshifted window follows the current half hour, and a
     * future one the clock has caught up with becomes the "now" window again. A past window stays
     * where it is, until the archive limit of the row that moved it passes its start: then it
     * moves on with that limit.
     */
    fun onTick() {
        val now = clock()
        val nowWindow = initialWindow(now, zone)
        val current = _window.value
        when {
            !_windowShifted.value -> applyWindow(nowWindow, now)
            _pastWindow.value -> {
                val bound = archiveSpan?.let { floorToHalfHour(now - it, zone) } ?: return
                if (current.start < bound) applyWindow(TimeWindow(bound, bound + WINDOW_LENGTH), now)
            }
            current.start <= nowWindow.start -> applyWindow(nowWindow, now)
        }
    }

    private val visibleKeys = MutableStateFlow<List<GuideKey>>(emptyList())

    /** The guide keys of the rows on screen (plus a small buffer); never the whole playlist. */
    fun setVisibleKeys(keys: Collection<GuideKey>) {
        visibleKeys.value = keys.distinct().take(MAX_WINDOW_IDS)
    }

    val slice: StateFlow<ProgrammeSlice> = combine(
        visibleKeys,
        _window.map { queryRange(it) }.distinctUntilChanged(),
    ) { keys, range -> keys to range }
        .distinctUntilChanged()
        .flatMapLatest { (keys, range) ->
            if (keys.isEmpty()) {
                flowOf(ProgrammeSlice.EMPTY)
            } else {
                programmes(keys, range.start, range.end).map { ProgrammeSlice(keys.toSet(), range, it) }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ProgrammeSlice.EMPTY)

    private val _focused = MutableStateFlow<FocusedProgramme?>(null)

    /**
     * The focused slot. An empty strip (programme null) shows the programme airing now: from the
     * loaded rows when present, else from the database.
     */
    val focused: StateFlow<FocusedProgramme?> = combine(_focused, slice) { f, s -> f to s }
        .mapLatest { (f, s) ->
            if (f == null || f.programme != null) return@mapLatest f
            val key = f.channel.guideKey ?: return@mapLatest f
            val now = clock()
            // Shown (shifted) times on both paths.
            val airing = s.byKey[key]?.firstOrNull { it.start <= now && it.stop > now }
                // Outside the loaded slice (window in the past or far ahead): ask the database.
                ?: nowFor(f.channel)
            f.copy(programme = airing)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _previewing = MutableStateFlow<ChannelEntity?>(null)

    /** The channel in the preview (null until the first OK). Focus never changes it. */
    val previewing: StateFlow<ChannelEntity?> = _previewing.asStateFlow()

    /** Moving focus only updates the info area; the preview changes on OK ([onOk]). */
    fun onFocus(channel: ChannelEntity, programme: ProgrammeEntity?) {
        commitPendingGroup()
        _focused.value = FocusedProgramme(channel, programme)
    }

    /**
     * OK on a programme block, or an empty strip (programme null), list style:
     * - a row whose channel is not previewing → preview it (no navigation);
     * - the previewing channel's "No information" block or programme airing now → full screen
     *   (same player, no reconnect) while it is loading or playing; after an error, retry instead;
     * - a past or future programme of the previewing channel → its details.
     * Before all that, a finished programme the channel's archive still holds plays from its start
     * at once, previewing or not, to open full screen. It always plays in this app's player, even
     * on a channel set to an external player (that hand-off is for live streams only).
     */
    fun onOk(channel: ChannelEntity, programme: ProgrammeEntity?): OkAction {
        val at = clock()
        if (programme != null && programme.stop <= at &&
            playableRange(channel.catchup(), at)?.contains(programme.start) == true
        ) {
            // While full screen is already opening for an earlier OK, a quick second one doesn't
            // release and reopen the stream (one connection at a time).
            val action = OkAction.PlayArchive(channel.id, programme.start)
            if (!archivePending) {
                val request = ArchiveRequest(programme.start, programme.stop)
                // Nothing opens full screen until the gate answers; an answer that comes later opens it then.
                val now = playChecked(channel, live = false, key = action, later = { _events.trySend(GuideEvent.OpenArchive(action)) }) {
                    playback.playArchive(channel, request)
                }
                if (!now) return OkAction.Previewed
            }
            return action
        }
        if (_previewing.value?.id != channel.id) {
            playChecked(channel, live = true, key = channel.id) { playback.play(channel) }
            return OkAction.Previewed
        }
        val now = clock()
        if (programme != null && !(programme.start <= now && programme.stop > now)) {
            return OkAction.ShowDetails(programme)
        }
        // Full screen only while the preview is actually loading or playing; after an error (or a
        // stop) the second OK retries in place.
        return when (val state = playback.state.value) {
            is PlaybackState.Buffering, is PlaybackState.Playing ->
                if (state.channelIdOrNull() == channel.id) OkAction.OpenPlayer(channel.id) else retry(channel)
            else -> retry(channel)
        }
    }

    /**
     * OK on the focused preview: full screen on the previewing channel (same path as the second OK,
     * no reconnect; a failed preview retries in place). Null when nothing is previewing: no-op.
     */
    fun onPreviewOk(): OkAction? {
        val channel = _previewing.value ?: return null
        return onOk(channel, null)
    }

    /** An OpenPlayer was passed on and the guide hasn't been on screen again since. */
    private var playerPending = false

    /**
     * The channel to open full screen for [action], once: further OpenPlayers are ignored until the
     * guide is on screen again ([onScreenStarted]), so a quick second OK can't navigate twice.
     */
    fun claimPlayer(action: OkAction?): Long? {
        val open = action as? OkAction.OpenPlayer ?: return null
        if (playerPending) return null
        playerPending = true
        return open.channelId
    }

    /** An archive PlayArchive was passed on and the guide hasn't been on screen again since. */
    private var archivePending = false

    /** [action] when it is a PlayArchive to open full screen, once (as [claimPlayer]). */
    fun claimArchive(action: OkAction?): OkAction.PlayArchive? {
        val open = action as? OkAction.PlayArchive ?: return null
        if (archivePending) return null
        archivePending = true
        return open
    }

    /**
     * A remote button pressed in the guide, looked up in the guide's bindings; [focusedRow] is the
     * channel it acts on (its archive limit, its favourite). Returns whether it was used: an
     * unbound button, or one set to Nothing, is not. Rewind and Fast-forward move the window a
     * whole day, no further back than the row's archive limit (a row without catch-up goes no
     * further back than now). While the button is held ([repeat]), only page and day moves go on;
     * the one-shot actions (favourite, back to now, Search, Settings) act once per press.
     */
    fun onGuideKey(code: Int, focusedRow: ChannelEntity?, repeat: Boolean = false): Boolean {
        val action = bindings.value.guide(code)
        if (action == null || action == GuideAction.NONE) return false
        if (repeat && action !in REPEATABLE) return true
        when (action) {
            GuideAction.NONE -> Unit
            GuideAction.PAGE_UP -> _events.trySend(GuideEvent.PageRows(-GUIDE_ROWS))
            GuideAction.PAGE_DOWN -> _events.trySend(GuideEvent.PageRows(GUIDE_ROWS))
            GuideAction.NOW -> resetWindow()
            GuideAction.DAY_BACK -> shiftWindow(-DAY_STEPS, focusedRow?.let { rowEarliest(it, clock()) })
            GuideAction.DAY_FORWARD -> shiftWindow(DAY_STEPS, focusedRow?.let { rowEarliest(it, clock()) })
            GuideAction.FAVOURITE -> focusedRow?.let { toggleFavourite(it) }
            GuideAction.SEARCH -> _events.trySend(GuideEvent.OpenSearch)
            GuideAction.SETTINGS -> if (!isKids.value) _events.trySend(GuideEvent.OpenSettings)
        }
        return true
    }

    /**
     * Replays the previewing [channel] in place, after a visible-only re-check (it may have been
     * hidden, or its playlist turned off, from Settings over the guide): when it is gone the preview
     * clears and nothing plays.
     */
    private fun retry(channel: ChannelEntity): OkAction {
        viewModelScope.launch {
            val fresh = channelById(channel.id)
            if (fresh == null) {
                if (_previewing.value?.id == channel.id) _previewing.value = null
            } else if (_previewing.value?.id == channel.id) {
                val request = newRequest()
                // Still the wanted preview once the gate answers (the viewer may have moved on meanwhile).
                if (beforePlay(fresh, true) && request == previewRequest && _previewing.value?.id == channel.id) {
                    playback.play(fresh)
                }
            }
        }
        return OkAction.Previewed
    }

    /** The player's channel when it differs from the previewing one (zapped in full screen), else null. */
    fun returnChannelId(): Long? {
        val id = playback.state.value.channelIdOrNull() ?: return null
        return id.takeIf { _previewing.value != null && it != _previewing.value?.id }
    }

    private val _refocus = MutableStateFlow<Long?>(null)

    /** A channel the grid should move focus to (set when coming back from the player); see [consumeRefocus]. */
    val refocus: StateFlow<Long?> = _refocus.asStateFlow()

    fun consumeRefocus() {
        _refocus.value = null
    }

    /**
     * The guide is on screen again. If the player switched channel meanwhile (channel up/down in
     * full screen), the preview and the focused row follow it; if playback was stopped (app in the
     * background), the previewing channel resumes, unless the stop was held ([PreviewHold]): then
     * the preview clears and nothing plays. With nothing previewing but a channel loading
     * or playing (full screen opened from Search, or at start), that channel becomes the preview,
     * so audio never plays under an idle preview pane.
     */
    fun onScreenStarted() {
        previewVisible(true)
        playerPending = false
        archivePending = false
        refreshLatestEnd()
        // Always taken, so a hold left while something still plays can't blank a later return.
        val held = previewHold.consume()
        when (val state = playback.state.value) {
            // Stopped on purpose (another player may hold the one connection, or the sleep timer
            // ran out): nothing replays and the pane asks for OK.
            is PlaybackState.Idle -> if (held) {
                _previewing.value = null
            } else {
                resumePreview()
            }
            else -> {
                val adopted = if (_previewing.value == null) state.playingChannelId() else null
                adopt(adopted ?: returnChannelId() ?: return)
            }
        }
    }

    /** The guide left the screen (full screen, another screen, or the app went to the background). */
    fun onScreenStopped() {
        previewVisible(false)
        // A play still waiting for the gate must not start (or open full screen) once the guide has gone.
        newRequest()
    }

    /** Counts preview requests, so a play allowed only after a question opens only if nothing newer was asked for. */
    private var previewRequest = 0L

    /** A newer preview request: any older one still waiting for the gate is dropped when it is answered. */
    private fun newRequest(): Long {
        waitingKey = null
        return ++previewRequest
    }

    /** The [key] of a gated preview still waiting for its answer; the same OK again meanwhile is ignored. */
    private var waitingKey: Any? = null

    /**
     * Previews [channel] with [play] once [beforePlay] allows it and it is still the latest request: only then
     * does it become [previewing]. True when it played at once, without waiting; when it plays only after
     * waiting, [later] runs too. A request with the [key] of one still waiting adds nothing.
     */
    private fun playChecked(
        channel: ChannelEntity,
        live: Boolean,
        key: Any,
        later: () -> Unit = {},
        play: () -> Unit,
    ): Boolean {
        if (waitingKey == key) return false
        val request = newRequest()
        var waiting = false
        var playedNow = false
        val gated = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            val allowed = try {
                beforePlay(channel, live)
            } finally {
                if (waitingKey == key && request == previewRequest) waitingKey = null
            }
            if (!allowed || request != previewRequest) return@launch
            _previewing.value = channel
            play()
            if (waiting) later() else playedNow = true
        }
        // Still running here: the gate is waiting (a lookup, or a question to the viewer).
        if (gated.isActive) {
            waiting = true
            waitingKey = key
        }
        return playedNow
    }

    /** Replays the previewing channel after a stop (app in the background). */
    private fun resumePreview() {
        val previous = _previewing.value ?: return
        viewModelScope.launch {
            // The channel may be gone, hidden or turned off meanwhile: don't replay a ghost.
            val channel = channelById(previous.id)
            if (channel == null) {
                _previewing.value = null
            } else {
                val request = newRequest()
                if (beforePlay(channel, true) && request == previewRequest && _previewing.value?.id == previous.id) {
                    playback.play(channel)
                }
            }
        }
    }

    /** The preview and the focused row follow channel [id] (the player's channel). */
    private fun adopt(id: Long) {
        newRequest()
        _refocus.value = id
        viewModelScope.launch {
            val channel = channelById(id)
            if (channel == null) {
                // A locked channel can't be shown, so it must not play on under an empty pane.
                if (failClosed { isLocked(id) }) playback.stop()
                return@launch
            }
            _previewing.value = channel
            _focused.value = FocusedProgramme(channel, null)
        }
    }

    // Last in the class: on Dispatchers.Main.immediate this may run inline, so every property it
    // touches must be initialised already.
    init {
        // The sleep timer stopped playback (on any screen): the guide comes back with nothing previewing.
        viewModelScope.launch { sleepExpired.collect { _previewing.value = null } }
        // Locking again takes a locked channel out of the preview. An unlocked channel keeps playing.
        viewModelScope.launch {
            lockState.map { it is LockState.Locked }.distinctUntilChanged().collect { locked ->
                val previewed = _previewing.value
                if (!locked || previewed == null || !failClosed { isLocked(previewed.id) }) return@collect
                // Opening full screen hands the stream to the player, which a relock leaves alone (the
                // guide stops it on return if it is still locked). Any other screen over the guide, such
                // as Settings, leaves the preview playing, so it stops here.
                // The stream must still be the preview's: a film, recording or other channel playing full screen
                // (opened from Movies, Recordings or Search) is not touched.
                val stillPreview = playback.state.value.channelIdOrNull() == previewed.id
                if (playerPending || archivePending || playerShowing() || !stillPreview) {
                    newRequest()
                    _previewing.value = null
                } else {
                    stopPreview()
                }
            }
        }
        viewModelScope.launch {
            val remembered = runCatching { initialScope() }.getOrDefault(ChannelScope.All)
            // A choice made meanwhile (OK on a group) wins, and is a change to remember.
            val chosenMeanwhile = _pages.value != null
            if (!chosenMeanwhile) {
                val listed = withTimeoutOrNull(GROUPS_WAIT_MS) { groups.first { it.isNotEmpty() } }.orEmpty()
                val item = listed.firstOrNull { it.scope == remembered }
                // A group that is gone, or Favourites left empty, starts on All channels.
                val start = if (item == null || (item.scope == ChannelScope.Favourites && item.count == 0)) {
                    ChannelScope.All
                } else {
                    remembered
                }
                if (_pages.value == null) setScope(start)
            }
            // Every committed change from here on (OK on a group, the focus debounce, leaving the
            // groups column) is remembered; the start scope itself is not a new choice.
            _selectedScope.drop(if (chosenMeanwhile) 0 else 1).distinctUntilChanged().collect { scope ->
                runCatching { saveScope(scope) }
            }
        }
    }

    companion object {

        /** When no edits are given (tests that don't edit): every edit does nothing. */
        private object NoEdits : EditActions {
            override suspend fun setHidden(ref: ChannelRef, hidden: Boolean) = Unit
            override suspend fun rename(ref: ChannelRef, name: String?) = Unit
            override suspend fun setLogo(ref: ChannelRef, url: String?) = Unit
            override suspend fun setEpgOverride(ref: ChannelRef, epgId: String?) = Unit
            override suspend fun setShift(ref: ChannelRef, minutes: Int) = Unit
            override suspend fun move(channel: ChannelEntity, direction: Int) = false
            override suspend fun setGroupHidden(playlistId: Long, title: String, hidden: Boolean) = Unit
            override suspend fun renameGroup(playlistId: Long, title: String, name: String?) = Unit
            override suspend fun moveGroup(playlistId: Long, title: String, direction: Int) = false
            override suspend fun setGroupSort(playlistId: Long, title: String, sort: GroupSort) = Unit
        }

        private val PAGING = PagingConfig(pageSize = 60, prefetchDistance = 60, initialLoadSize = 120)

        val Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                val app = extras[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as LoopholeApp
                val c = app.container
                val channelDao = c.db.channelDao()
                val programmeDao = c.db.programmeDao()
                val playlists = c.db.playlistDao().all()
                val profile = c.currentProfile()
                return GuideViewModel(
                    groupRows = channelDao.groups(),
                    channelPages = { c.scopedChannels.pages(profile, it) },
                    programmes = c.shiftedProgrammes::inWindow,
                    latestStop = { programmeDao.latestStop() },
                    playback = c.playback,
                    nowFor = { channel ->
                        val now = Instant.now()
                        c.shiftedProgrammes.nowAndNext(channel, now).firstOrNull { it.start <= now }
                    },
                    // Visible only: a hidden or turned-off channel is never resumed or adopted.
                    channelById = { id -> visibleOnly(channelDao.byId(id)) },
                    favouriteCount = c.favourites.count(profile),
                    favouriteRefs = c.favourites.refs(profile),
                    toggleFavourite = { c.favourites.toggle(profile, it) },
                    moveFavourite = { channel, direction -> c.favourites.move(profile, channel, direction) },
                    initialScope = {
                        c.scopedChannels.resolve(channelScopeFromArg(c.settingsStore.current().lastGuideScope))
                    },
                    saveScope = { scope -> c.settingsStore.update { it.copy(lastGuideScope = scope.toArg()) } },
                    edits = c.channelEdits.asEditActions(),
                    playlistsOn = playlists.map { list -> list.count { it.enabled } },
                    playlistsExist = playlists.map { it.isNotEmpty() },
                    hasFilms = c.vod.hasFilms,
                    hasShows = c.vod.hasShows,
                    hasPin = c.parentalLock.state.map { it !is LockState.NoPin }.distinctUntilChanged(),
                    profiles = c.profiles.profiles,
                    activeProfile = profile,
                    isKids = c.profiles.isKids,
                    lockState = c.parentalLock.state,
                    playerShowing = { c.pipGate.playerShowing },
                    isLocked = { id ->
                        !c.parentalLock.isUnlocked &&
                            (channelDao.byId(id)?.let { c.db.lockDao().isChannelLocked(it.playlistId, it.key) } ?: false)
                    },
                    previewHold = c.previewHold,
                    sleepExpired = c.sleepTimer.expired,
                    keyBindings = c.settingsStore.settings.map { it.remote.bindings }.distinctUntilChanged(),
                    cast = c.castController,
                    channelChanges = c.db.channelListChanges(),
                    previewVisible = c.streamUses::setPreviewVisible,
                    beforePlay = { ch, live -> c.recordingCoordinator.beforeUserPlay(ch, live) },
                    // Collected per guide screen, so its reminder cut-off is fresh each time.
                    marks = c.scheduleRepository.marks(),
                    schedule = c.scheduleActions,
                    previewTaken = c.recordingCoordinator.previewTaken,
                    recordingChannelIds = c.recordingRunner.active.map { it.bookedChannelIds() },
                    channelByKey = { playlistId, key -> channelDao.byKey(playlistId, key) },
                    programmesFrom = { channel, at -> c.shiftedProgrammes.nowAndNext(channel, at) },
                ) as T
            }
        }
    }
}
