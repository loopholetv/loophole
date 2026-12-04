package io.github.loopholetv.ui.settings

import androidx.compose.ui.platform.testTag
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.loopholetv.R
import io.github.loopholetv.data.settings.BufferPreset
import io.github.loopholetv.data.settings.ColourMode
import io.github.loopholetv.data.settings.DecoderChoice
import io.github.loopholetv.data.settings.Passthrough
import io.github.loopholetv.data.settings.PauseWindow
import io.github.loopholetv.data.settings.PlaybackSettings
import io.github.loopholetv.data.settings.SubtitleBackground
import io.github.loopholetv.data.settings.SubtitleColour
import io.github.loopholetv.data.settings.SubtitleEdge
import io.github.loopholetv.data.settings.SubtitleSize
import io.github.loopholetv.data.settings.SubtitleStyle
import io.github.loopholetv.data.settings.audioDelayText
import io.github.loopholetv.i18n.Texts
import io.github.loopholetv.i18n.rememberTexts
import io.github.loopholetv.record.storage.StorageKind

/** Focus-return key of a Playback row: the id of its label, never the (translated) text. */
internal fun playbackRowKey(@StringRes label: Int) = "pb:$label"

/**
 * Player settings: buffer, decoders, sound, audio delay, languages, subtitle style, then the
 * device-dependent options. Rows follow [playbackRows]; the picture-in-picture row appears
 * only when [pipSupported].
 */
@Composable
fun PlaybackPage(ui: SettingsUi, vm: SettingsViewModel, focusKey: String?, onFocusConsumed: () -> Unit, pipSupported: Boolean) {
    val host = rememberChoiceHost()
    val p = ui.options.playback
    val kind = ui.options.recordStorage
    val rows = playbackRows(pipSupported, p.pauseLive, usbOffered = kind == StorageKind.USB)
    // The cost line shows the free space, which is only read while the feature is on.
    LaunchedEffect(p.pauseLive) { if (p.pauseLive) vm.refreshStorageInfo() }
    LaunchedEffect(Unit) {
        focusSoon(host.requester(focusKey ?: playbackRowKey(rows.first())))
        onFocusConsumed()
    }
    host.Effects()
    host.spec?.let { ChoiceList(it.title, it.options, it.onPick); return }

    val t = rememberTexts()
    val pause = PauseRows(kind, pauseCostText(t, p, kind, ui.internalFreeBytes, ui.freeBytes))
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        rows.forEach { PlaybackRow(it, p, host, t, pause, vm::setPlayback) }
    }
}

/** What the Pause live TV rows need besides the settings: the storage in use and the line saying what the window costs. */
private class PauseRows(val recordStorage: StorageKind, val costLine: String)

@Composable
private fun PlaybackRow(
    @StringRes row: Int,
    p: PlaybackSettings,
    host: ChoiceHost,
    t: Texts,
    pause: PauseRows,
    set: ((PlaybackSettings) -> PlaybackSettings) -> Unit,
) {
    val label = stringResource(row)
    val key = playbackRowKey(row)
    val style = p.subtitleStyle
    val setStyle: ((SubtitleStyle) -> SubtitleStyle) -> Unit = { change -> set { it.copy(subtitleStyle = change(it.subtitleStyle)) } }
    @Composable
    fun toggle(value: Boolean, @StringRes hint: Int?, flip: (PlaybackSettings) -> PlaybackSettings) =
        ToggleRow(label, value, { set(flip) }, Modifier.focusRequester(host.requester(key)).testTag(key), hint?.let { stringResource(it) })

    when (row) {
        R.string.settings_playback_buffer -> host.Row(label, BufferPreset.entries, p.bufferPreset, { t.get(it.labelRes) }, key) { v ->
            set { it.copy(bufferPreset = v) }
        }
        R.string.pause_live ->
            toggle(p.pauseLive, R.string.pause_live_hint) { it.copy(pauseLive = !it.pauseLive) }
        R.string.pause_how_far -> host.Row(
            label, PauseWindow.entries, p.pauseMinutes, { t.get(it.labelRes) }, key,
            supporting = pause.costLine,
        ) { v -> set { it.copy(pauseMinutes = v) } }
        R.string.pause_where -> host.Row(
            label, pauseWhereChoices(pause.recordStorage), effectivePauseWhere(p.pauseWhere, pause.recordStorage), { pauseWhereText(t, it) }, key,
        ) { v -> set { it.copy(pauseWhere = v) } }
        R.string.settings_playback_video_decoder -> host.Row(
            label, DecoderChoice.entries, p.videoDecoder, { t.get(it.labelRes) }, key,
            supporting = stringResource(R.string.settings_playback_video_decoder_hint),
        ) { v -> set { it.copy(videoDecoder = v) } }
        R.string.settings_playback_colour -> host.Row(
            label, ColourMode.entries, p.colourMode, { t.get(it.labelRes) }, key,
            supporting = stringResource(R.string.settings_playback_colour_hint),
        ) { v -> set { it.copy(colourMode = v) } }
        R.string.settings_playback_audio_decoder -> host.Row(label, DecoderChoice.entries, p.audioDecoder, { t.get(it.labelRes) }, key) { v ->
            set { it.copy(audioDecoder = v) }
        }
        R.string.settings_playback_auto_frame_rate ->
            toggle(p.autoFrameRate, R.string.settings_playback_auto_frame_rate_hint) { it.copy(autoFrameRate = !it.autoFrameRate) }
        R.string.settings_playback_surround ->
            toggle(p.preferSurround, R.string.settings_playback_surround_hint) { it.copy(preferSurround = !it.preferSurround) }
        R.string.settings_playback_auto_play_next ->
            toggle(p.autoPlayNext, R.string.settings_playback_auto_play_next_hint) { it.copy(autoPlayNext = !it.autoPlayNext) }
        R.string.settings_playback_passthrough -> host.Row(
            label, Passthrough.entries, p.passthrough, { t.get(it.labelRes) }, key,
            supporting = stringResource(R.string.settings_playback_passthrough_hint),
        ) { v -> set { it.copy(passthrough = v) } }
        R.string.settings_playback_dts ->
            toggle(p.decodeDtsToPcm, R.string.settings_playback_dts_hint) { it.copy(decodeDtsToPcm = !it.decodeDtsToPcm) }
        R.string.settings_playback_audio_delay -> host.Row(label, audioDelayChoices(), p.audioDelayMs, { audioDelayText(t, it) }, key) { v ->
            set { it.copy(audioDelayMs = v) }
        }
        R.string.settings_playback_audio_language -> {
            val choices = audioLanguageChoices(t)
            host.Row(label, choices.map { it.first }, p.audioLanguage, { languageText(choices, it) }, key) { v ->
                set { it.copy(audioLanguage = v) }
            }
        }
        R.string.settings_playback_subtitle_language -> {
            val choices = subtitleLanguageChoices(t)
            host.Row(
                label, choices.map { it.first }, p.subtitleLanguage, { languageText(choices, it) }, key,
                supporting = stringResource(R.string.settings_playback_subtitle_language_hint),
            ) { v -> set { it.copy(subtitleLanguage = v) } }
        }
        R.string.settings_playback_subtitle_size -> host.Row(label, SubtitleSize.entries, style.size, { t.get(it.labelRes) }, key) { v ->
            setStyle { it.copy(size = v) }
        }
        R.string.settings_playback_subtitle_colour -> host.Row(label, SubtitleColour.entries, style.colour, { t.get(it.labelRes) }, key) { v ->
            setStyle { it.copy(colour = v) }
        }
        R.string.settings_playback_subtitle_background -> host.Row(label, SubtitleBackground.entries, style.background, { t.get(it.labelRes) }, key) { v ->
            setStyle { it.copy(background = v) }
        }
        R.string.settings_playback_subtitle_edge -> host.Row(label, SubtitleEdge.entries, style.edge, { t.get(it.labelRes) }, key) { v ->
            setStyle { it.copy(edge = v) }
        }
        R.string.settings_playback_pip_on_home -> toggle(p.pipOnHome, null) { it.copy(pipOnHome = !it.pipOnHome) }
        R.string.settings_playback_tunneling ->
            toggle(p.tunneling, R.string.settings_playback_tunneling_hint) { it.copy(tunneling = !it.tunneling) }
    }
}
