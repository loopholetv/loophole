package io.github.loopholetv.ui.player

import io.github.loopholetv.R
import io.github.loopholetv.data.settings.AUDIO_DELAY_STEP_MS
import io.github.loopholetv.data.settings.AspectMode
import io.github.loopholetv.data.settings.PlaybackSettings
import io.github.loopholetv.data.settings.audioDelayUiText
import io.github.loopholetv.data.settings.normaliseAudioDelay
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.player.Handoff
import io.github.loopholetv.player.Playback
import io.github.loopholetv.player.PlayerTracks
import io.github.loopholetv.player.SLEEP_PRESETS_MIN
import io.github.loopholetv.player.SleepState
import io.github.loopholetv.player.SleepTimer
import io.github.loopholetv.player.TrackChoice
import io.github.loopholetv.player.TrackId
import io.github.loopholetv.player.TrackOption
import io.github.loopholetv.player.TrackType
import io.github.loopholetv.record.EXTEND_STEP_MIN
import io.github.loopholetv.player.sleepPresetText
import io.github.loopholetv.player.sleepRemainingText
import androidx.annotation.StringRes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.sign

/** A stepped audio delay is saved to the settings once no step has come for this long. */
const val AUDIO_DELAY_WRITE_MS = 500L

/** The quick menu's tiles, in display order. */
enum class QuickItem(@StringRes val labelRes: Int) {
    SEARCH(R.string.common_search),

    /** Labelled "Stop casting" while this TV casts. */
    CAST(R.string.player_quick_cast),
    CHANNELS(R.string.common_channels),

    /** Opens the grid of several pictures; says "Stop casting first" while this TV casts. */
    MULTIVIEW(R.string.multiview_quick_tile),
    PREVIOUS(R.string.player_quick_previous),

    /** Pauses a channel kept on disk; says so when this one is not kept. Offered while Pause live TV is on. */
    PAUSE(R.string.pause_quick_tile),
    START_OVER(R.string.player_quick_start_over),
    VIDEO(R.string.player_video),
    AUDIO(R.string.player_audio),
    AUDIO_DELAY(R.string.player_quick_audio_delay),
    SUBTITLES(R.string.player_quick_subtitles),
    ASPECT(R.string.player_quick_aspect),
    SLEEP(R.string.player_quick_sleep),

    /** Labelled "Remove from favourites" while the channel is a favourite. */
    FAVOURITE(R.string.common_add_favourite_action),

    /** Labelled "Recording" while this channel records; its list stops or extends the recording. */
    RECORD(R.string.common_record_now_action),
    OPTIONS(R.string.player_quick_options),
    PIP(R.string.player_quick_pip),

    /** Shows the decoded stream's details over the video. */
    STREAM_INFO(R.string.player_quick_stream_info),
    SETTINGS(R.string.common_settings),

    // The grid's own menu (never in the player's list, see [GRID_ITEMS]).
    FULL_SCREEN(R.string.multiview_full_screen_action),
    CHANGE_PICTURE(R.string.multiview_change_picture_action),
    REMOVE_PICTURE(R.string.multiview_remove_picture_action),
    ADD_PICTURE(R.string.multiview_add_picture_action),
    PLAY_PAUSE(R.string.player_transport_play_pause_action),
    LEAVE(R.string.multiview_leave_action),
}

/** The tiles that belong to the grid's menu only. */
val GRID_ITEMS: Set<QuickItem> = setOf(
    QuickItem.FULL_SCREEN, QuickItem.CHANGE_PICTURE, QuickItem.REMOVE_PICTURE,
    QuickItem.ADD_PICTURE, QuickItem.PLAY_PAUSE, QuickItem.LEAVE,
)

/** The Multiview tile shows in the live player only: not for a replayed archive, not in picture-in-picture. */
fun multiviewTileOffered(offered: Boolean, inPip: Boolean, replaying: Boolean): Boolean = offered && !inPip && !replaying

/** The small label over the video while this TV casts to [followers] other TVs. */
fun castingLabel(followers: Int): UiText =
    if (followers <= 0) UiText.Res(R.string.common_casting) else UiText.Plural(R.plurals.player_casting_to, followers)

/** The audio delay as the tile and the stepper show it: "Off" for none, else a signed number of milliseconds. */
fun audioDelayValue(ms: Int): UiText = audioDelayUiText(ms)

/**
 * The tiles shown; picture-in-picture only where the device supports it, Watch from start only
 * while a channel with catch-up plays live ([startOver]), Previous channel only once there is
 * one to go back to ([previous]), Pause only while Pause live TV is on ([pause]), Multiview only
 * where the live player offers it ([multiview]), Cast only where a cast can be started ([cast]). A [kids] profile
 * has no Record and no Settings.
 */
fun quickItems(
    pipSupported: Boolean,
    startOver: Boolean = false,
    previous: Boolean = false,
    pause: Boolean = false,
    multiview: Boolean = false,
    cast: Boolean = true,
    kids: Boolean = false,
): List<QuickItem> =
    QuickItem.entries.filter {
        when (it) {
            in GRID_ITEMS -> false
            QuickItem.RECORD, QuickItem.SETTINGS -> !kids
            QuickItem.MULTIVIEW -> multiview
            QuickItem.CAST -> cast
            QuickItem.PAUSE -> pause
            QuickItem.PIP -> pipSupported
            QuickItem.START_OVER -> startOver
            QuickItem.PREVIOUS -> previous
            else -> true
        }
    }

/** One tile: its name and the current value shown under it (null for actions). */
data class QuickEntry(val item: QuickItem, val label: UiText, val value: UiText?)

/** The list opened above a tile. */
sealed interface QuickPanel {
    data class Choices(val item: QuickItem, val options: List<QuickChoice>) : QuickPanel
    data class Delay(val ms: Int) : QuickPanel
}

data class QuickChoice(val key: String, val label: UiText, val selected: Boolean)

/** The open quick menu: its tiles, the tile to focus, and the list above it, if any. */
data class QuickMenuUi(val entries: List<QuickEntry>, val focus: QuickItem, val panel: QuickPanel?)

/** One-off actions the player screen carries out (they need the activity or navigation). */
sealed interface PlayerEvent {
    data class LaunchExternal(val choice: String, val handoff: Handoff, val title: String) : PlayerEvent
    data object EnterPip : PlayerEvent
    data object OpenSearch : PlayerEvent
    data object OpenSettings : PlayerEvent

    /** Open the Multiview grid, starting from [channelId]. */
    data class OpenMultiview(val channelId: Long) : PlayerEvent
}

/** What the tiles and lists show. */
data class QuickValues(
    val tracks: PlayerTracks = PlayerTracks.NONE,
    val delayMs: Int = 0,
    val aspect: AspectMode = AspectMode.FIT,
    val sleep: SleepState = SleepState.Off,
    val favourite: Boolean = false,
    /** This TV is casting (the cast tile offers to stop). */
    val casting: Boolean = false,
    /** The channel playing is being recorded. */
    val recording: Boolean = false,
    /** The channel playing is kept on disk, so it can be paused and rewound. */
    val pauseAvailable: Boolean = false,
    /** The buffer stopped (disk full or gone): the channel plays live without pause for now. */
    val pauseOffForNow: Boolean = false,
)

private const val KEY_AUTO = "auto"
internal const val KEY_OFF = "off"
private const val KEY_DEFAULT = "default"
private const val KEY_STOP = "stop"
private const val KEY_EXTEND = "extend"

/** Track choices are keyed by their group id and index; never logged (ids can hold URL text). */
private fun keyOf(id: TrackId) = "t:${id.groupId}#${id.trackIndex}"

/**
 * Repeated labels (two "English, Stereo" tracks) get a running number from the second one on,
 * so every row of a list reads differently.
 */
internal fun distinctLabels(options: List<TrackOption>): List<TrackOption> {
    val seen = HashMap<String, Int>()
    return options.map { o ->
        val n = (seen[o.label] ?: 0) + 1
        seen[o.label] = n
        if (n == 1) o else o.copy(label = "${o.label} ($n)")
    }
}

private fun PlayerTracks.subtitlesOff() = textOff || text.none { it.selected }

fun quickEntries(items: List<QuickItem>, v: QuickValues): List<QuickEntry> = items.map { item ->
    when (item) {
        QuickItem.FAVOURITE ->
            QuickEntry(item, UiText.Res(if (v.favourite) R.string.common_remove_favourite_action else R.string.common_add_favourite_action), null)
        QuickItem.CAST -> QuickEntry(item, UiText.Res(if (v.casting) R.string.player_cast_stop_action else item.labelRes), null)
        QuickItem.RECORD -> QuickEntry(item, UiText.Res(if (v.recording) R.string.player_recording else item.labelRes), null)
        QuickItem.MULTIVIEW -> QuickEntry(item, UiText.Res(item.labelRes), if (v.casting) UiText.Res(R.string.multiview_stop_casting_value) else null)
        QuickItem.PAUSE -> QuickEntry(item, UiText.Res(item.labelRes), when {
            v.pauseAvailable -> null
            v.pauseOffForNow -> UiText.Res(R.string.pause_off_value)
            else -> UiText.Res(R.string.pause_unavailable_value)
        })
        else -> QuickEntry(item, UiText.Res(item.labelRes), quickValue(item, v))
    }
}

private fun trackText(option: TrackOption) = UiText.Raw(option.label)

private fun quickValue(item: QuickItem, v: QuickValues): UiText? = when (item) {
    QuickItem.VIDEO ->
        if (v.tracks.videoAuto) AUTO else v.tracks.video.firstOrNull { it.selected }?.let(::trackText) ?: AUTO
    QuickItem.AUDIO -> distinctLabels(v.tracks.audio).firstOrNull { it.selected }?.let(::trackText) ?: DEFAULT
    QuickItem.AUDIO_DELAY -> audioDelayValue(v.delayMs)
    QuickItem.SUBTITLES ->
        if (v.tracks.subtitlesOff()) OFF else distinctLabels(v.tracks.text).firstOrNull { it.selected }?.let(::trackText) ?: OFF
    QuickItem.ASPECT -> UiText.Res(v.aspect.labelRes)
    QuickItem.SLEEP -> when (val s = v.sleep) {
        SleepState.Off -> OFF
        is SleepState.Running -> sleepRemainingText(s.remainingMs)
        is SleepState.Warning -> sleepRemainingText(s.secondsLeft * 1_000L)
    }
    else -> null
}

private val AUTO = UiText.Res(R.string.common_auto_value)
private val OFF = UiText.Res(R.string.common_off_value)
private val DEFAULT = UiText.Res(R.string.common_default_value)

private fun SleepState.minutes(): Int? = when (this) {
    SleepState.Off -> null
    is SleepState.Running -> minutes
    is SleepState.Warning -> minutes
}

/** The list above [item]. Subtitles offer Off and the stream's languages (no Auto). */
fun quickChoices(item: QuickItem, v: QuickValues): List<QuickChoice> = when (item) {
    QuickItem.VIDEO -> listOf(QuickChoice(KEY_AUTO, AUTO, v.tracks.videoAuto)) +
        v.tracks.video.map { QuickChoice(keyOf(it.id), trackText(it), !v.tracks.videoAuto && it.selected) }
    QuickItem.AUDIO -> distinctLabels(v.tracks.audio).map { QuickChoice(keyOf(it.id), trackText(it), it.selected) }
        .ifEmpty { listOf(QuickChoice(KEY_DEFAULT, DEFAULT, true)) }
    QuickItem.SUBTITLES -> {
        val off = v.tracks.subtitlesOff()
        listOf(QuickChoice(KEY_OFF, OFF, off)) +
            distinctLabels(v.tracks.text).map { QuickChoice(keyOf(it.id), trackText(it), !off && it.selected) }
    }
    QuickItem.ASPECT -> AspectMode.entries.map { QuickChoice(it.name, UiText.Res(it.labelRes), it == v.aspect) }
    QuickItem.SLEEP -> listOf(QuickChoice(KEY_OFF, OFF, v.sleep == SleepState.Off)) +
        SLEEP_PRESETS_MIN.map { QuickChoice(it.toString(), sleepPresetText(it), v.sleep.minutes() == it) }
    QuickItem.RECORD -> listOf(
        QuickChoice(KEY_STOP, UiText.Res(R.string.common_stop_recording_action), false),
        QuickChoice(KEY_EXTEND, UiText.Res(R.string.player_extend_recording_action, listOf(EXTEND_STEP_MIN)), false),
    )
    else -> emptyList()
}

/** Applies a row of the sleep list: Off cancels the timer, a preset starts it; anything else does nothing. */
fun applySleepChoice(timer: SleepTimer?, key: String) {
    if (key == KEY_OFF) {
        timer?.cancel()
    } else {
        key.toIntOrNull()?.takeIf { it in SLEEP_PRESETS_MIN }?.let { timer?.start(it) }
    }
}

/** The track selection a list row stands for; null when it no longer matches a track. */
private fun trackChoice(item: QuickItem, key: String, tracks: PlayerTracks): Pair<TrackType, TrackChoice>? {
    fun pick(type: TrackType, options: List<TrackOption>) =
        options.firstOrNull { keyOf(it.id) == key }?.let { type to TrackChoice.Pick(it.id) }
    return when (item) {
        QuickItem.VIDEO -> if (key == KEY_AUTO) TrackType.VIDEO to TrackChoice.Auto else pick(TrackType.VIDEO, tracks.video)
        QuickItem.AUDIO -> pick(TrackType.AUDIO, tracks.audio)
        QuickItem.SUBTITLES -> if (key == KEY_OFF) TrackType.TEXT to TrackChoice.Off else pick(TrackType.TEXT, tracks.text)
        else -> null
    }
}

/** True once an exit to the guide was asked for and the screen is resumed (it can pop then). */
fun shouldExit(exitRequested: Boolean, resumed: Boolean): Boolean = exitRequested && resumed

/** What the quick menu needs from the player screen's state. */
internal interface QuickMenuHost {
    /** Current values; the menu fills in the audio delay itself. */
    fun values(): QuickValues
    fun showChannels()

    /** Goes back to the channel watched before this one. */
    fun previousChannel()
    fun watchFromStart()
    fun toggleFavourite()

    /** Starts casting to the other TVs, or stops the cast running. */
    fun toggleCasting()

    /** Books the channel from now (its programme to the end, or an hour without guide data). */
    fun recordNow()

    /** Ends the recording running on the channel. */
    fun stopRecording()

    /** Runs the channel's recording [EXTEND_STEP_MIN] minutes longer. */
    fun extendRecording()
    fun openOptions()

    /** Pauses the picture of the channel kept on disk (or says it is not kept) and shows the bar. */
    fun pauseLive() {}

    /** Opens the Multiview grid on the channel playing. */
    fun startMultiview() {}

    /** Multiview was chosen while this TV casts: say to stop casting first. */
    fun multiviewBlockedByCast() {}

    /** Shows the stream info card over the video. */
    fun showStreamInfo()
    fun saveAspect(mode: AspectMode)
    fun send(event: PlayerEvent)

    /** Any use of the menu counts as the viewer still watching (sleep timer warning). */
    fun stayAwake()
}

/**
 * The quick menu's state: open or not, the focused tile, the list above it and the audio delay
 * being stepped. [refresh] rebuilds [ui] from the host's current values (call it when they change).
 */
internal class QuickMenuController(
    private val scope: CoroutineScope,
    private val playback: Playback,
    /** The tiles to show, read each time the menu is built (some depend on what plays). */
    private val itemsNow: () -> List<QuickItem>,
    private val sleepTimer: SleepTimer?,
    private val updatePlayback: suspend ((PlaybackSettings) -> PlaybackSettings) -> Unit,
    private val host: QuickMenuHost,
) {
    private data class Open(val focus: QuickItem, val panel: QuickItem?)

    private var open: Open? = null

    /** The last tile used, focused when the menu opens again. */
    private var last: QuickItem? = null
    private var storedDelay = 0

    /** A stepped delay not yet saved; null when the stored value applies. */
    private var steppedDelay: Int? = null
    private var writeJob: Job? = null

    private val _ui = MutableStateFlow<QuickMenuUi?>(null)
    val ui: StateFlow<QuickMenuUi?> = _ui.asStateFlow()

    val isOpen: Boolean get() = open != null

    private val delayMs: Int get() = steppedDelay ?: storedDelay

    fun onStoredDelay(ms: Int) {
        storedDelay = ms
        refresh()
    }

    fun open() {
        host.stayAwake()
        if (open != null) return
        val items = itemsNow()
        open = Open(last?.takeIf { it in items } ?: items.first(), null)
        refresh()
    }

    /** Opens the menu straight on [item]'s list (a remote button bound to it). */
    fun openPanel(item: QuickItem) {
        host.stayAwake()
        if (open == null) open()
        if (open?.panel == item) return
        pick(item)
    }

    fun dismiss() {
        if (open == null) return
        open = null
        refresh()
    }

    fun pick(item: QuickItem) {
        host.stayAwake()
        val o = open ?: return
        last = item
        when (item) {
            QuickItem.SEARCH -> close { host.send(PlayerEvent.OpenSearch) }
            QuickItem.SETTINGS -> close { host.send(PlayerEvent.OpenSettings) }
            QuickItem.PIP -> close { host.send(PlayerEvent.EnterPip) }
            QuickItem.CHANNELS -> close(host::showChannels)
            // While casting, the tile only says so; the menu stays on its tiles.
            QuickItem.MULTIVIEW -> if (host.values().casting) {
                open = o.copy(focus = item, panel = null)
                host.multiviewBlockedByCast()
                refresh()
            } else {
                close(host::startMultiview)
            }
            QuickItem.PREVIOUS -> close(host::previousChannel)
            QuickItem.START_OVER -> close(host::watchFromStart)
            QuickItem.PAUSE -> close(host::pauseLive)
            QuickItem.OPTIONS -> close(host::openOptions)
            QuickItem.STREAM_INFO -> close(host::showStreamInfo)
            // Books at once while idle; while recording it opens the Stop / Extend list.
            QuickItem.RECORD -> if (host.values().recording) {
                open = Open(item, item)
                refresh()
            } else {
                close(host::recordNow)
            }
            QuickItem.FAVOURITE -> {
                open = o.copy(focus = item, panel = null)
                host.toggleFavourite()
                refresh()
            }
            // Stays open: the tile's label follows the cast as it starts or stops.
            QuickItem.CAST -> {
                open = o.copy(focus = item, panel = null)
                host.toggleCasting()
                refresh()
            }
            else -> {
                open = Open(item, item)
                refresh()
            }
        }
    }

    private inline fun close(then: () -> Unit) {
        dismiss()
        then()
    }

    fun choose(item: QuickItem, key: String) {
        host.stayAwake()
        if (open?.panel != item) return
        when (item) {
            QuickItem.VIDEO, QuickItem.AUDIO, QuickItem.SUBTITLES ->
                trackChoice(item, key, playback.tracks.value)?.let { (type, choice) -> playback.selectTrack(type, choice) }
            QuickItem.ASPECT -> AspectMode.entries.firstOrNull { it.name == key }?.let(host::saveAspect)
            QuickItem.SLEEP -> applySleepChoice(sleepTimer, key)
            QuickItem.RECORD -> when (key) {
                KEY_STOP -> host.stopRecording()
                KEY_EXTEND -> host.extendRecording()
            }
            else -> Unit
        }
        closePanel()
    }

    /** One step of the audio delay, applied at once; saved [AUDIO_DELAY_WRITE_MS] after the last step. */
    fun step(direction: Int) {
        host.stayAwake()
        if (open?.panel != QuickItem.AUDIO_DELAY || direction == 0) return
        val next = normaliseAudioDelay(delayMs + direction.sign * AUDIO_DELAY_STEP_MS)
        steppedDelay = next
        playback.setAudioDelay(next)
        writeJob?.cancel()
        writeJob = scope.launch {
            delay(AUDIO_DELAY_WRITE_MS)
            saveDelay(next)
        }
        refresh()
    }

    /**
     * Saves a stepped delay still waiting for its write now, outside [scope], so leaving the screen
     * (which cancels [scope]) never loses it.
     */
    fun flushDelay() {
        // Still set until a save finishes, even when [scope] has already cancelled the timed write.
        val next = steppedDelay ?: return
        if (flushing) return
        flushing = true
        writeJob?.cancel()
        // ATOMIC starts even when [scope] is already cancelled; NonCancellable lets the write finish.
        writeJob = scope.launch(start = CoroutineStart.ATOMIC) { withContext(NonCancellable) { saveDelay(next) } }
    }

    /** Set once [flushDelay] has started the final save; the screen is going away. */
    private var flushing = false

    private suspend fun saveDelay(next: Int) {
        val saved = try {
            updatePlayback { it.copy(audioDelayMs = next) }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        if (saved) storedDelay = next else playback.setAudioDelay(storedDelay)
        steppedDelay = null
        refresh()
    }

    /** Back to the tiles, focus on the tile whose list was open. */
    fun closePanel() {
        host.stayAwake()
        val o = open ?: return
        if (o.panel == null) return
        open = Open(o.panel, null)
        refresh()
    }

    fun refresh() {
        val o = open
        if (o == null) {
            _ui.value = null
            return
        }
        val v = host.values().copy(delayMs = delayMs)
        val panel = when (o.panel) {
            null -> null
            QuickItem.AUDIO_DELAY -> QuickPanel.Delay(delayMs)
            else -> QuickPanel.Choices(o.panel, quickChoices(o.panel, v))
        }
        val items = itemsNow()
        // A tile that went away (Watch from start once replaying) hands the focus to the first one.
        val focus = o.focus.takeIf { it in items } ?: items.first()
        _ui.value = QuickMenuUi(quickEntries(items, v), focus, panel)
    }
}
