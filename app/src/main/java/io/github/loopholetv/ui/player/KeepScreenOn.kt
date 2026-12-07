package io.github.loopholetv.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import io.github.loopholetv.LoopholeApp
import io.github.loopholetv.player.Playback
import io.github.loopholetv.player.PlaybackState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The screen is held on only while a stream is loading or playing, never when idle or errored; a Multiview picture
 * that plays ([tilesPlaying]) holds it as well.
 */
fun shouldKeepScreenOn(state: PlaybackState, tilesPlaying: Boolean = false): Boolean =
    tilesPlaying || state is PlaybackState.Buffering || state is PlaybackState.Playing

/**
 * Keeps the screen on (no screensaver) while [playback] is buffering or playing, or [tilesPlaying] says a Multiview
 * picture plays; clears on dispose. By default [tilesPlaying] is the app's own, which is false until the grid is built.
 * Call exactly once, at the app root: the flag lives on the activity's single ComposeView, so
 * per-screen callers would clear each other's setting during navigation.
 */
@Composable
fun KeepScreenOnWhilePlaying(playback: Playback, tilesPlaying: StateFlow<Boolean> = appTilesPlaying()) {
    val state by playback.state.collectAsState()
    val tiles by tilesPlaying.collectAsState()
    val keepOn = shouldKeepScreenOn(state, tiles)
    val view = LocalView.current
    DisposableEffect(view, keepOn) {
        view.keepScreenOn = keepOn
        onDispose { view.keepScreenOn = false }
    }
}

private val NoTiles: StateFlow<Boolean> = MutableStateFlow(false)

/** Whether a Multiview picture plays, from the app this composition runs in; never plays outside the app. */
@Composable
private fun appTilesPlaying(): StateFlow<Boolean> {
    val app = LocalContext.current.applicationContext as? LoopholeApp
    return app?.container?.tilesPlaying ?: NoTiles
}
