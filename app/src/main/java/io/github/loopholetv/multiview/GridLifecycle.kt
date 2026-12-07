package io.github.loopholetv.multiview

import io.github.loopholetv.player.Playback
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * What the sleep timer does when it runs out: stops the player and, when Multiview was ever built, lets go of every
 * picture and forgets the grid. [grid] is read when the timer expires, and builds nothing.
 */
fun sleepExpiry(playback: Playback, grid: () -> MultiviewController?): () -> Unit = {
    playback.stop()
    grid()?.releaseAllAndForget()
}

/**
 * What leaving the app does for the grid: every picture is released and the set is kept in memory for when the app
 * is back. [grid] is read once and builds nothing; with no grid built there is nothing to do.
 */
fun releaseGridOnStop(grid: () -> MultiviewController?, scope: CoroutineScope) {
    val built = grid() ?: return
    scope.launch {
        try {
            built.releaseAll()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The pictures are already let go of; only clearing idle connections can fail here.
        }
    }
}
