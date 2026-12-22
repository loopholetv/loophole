package io.github.loopholetv.ui.profile

import io.github.loopholetv.data.profile.ProfileId
import kotlinx.coroutines.CancellationException

/** What [ProfileSwitcher.switchTo] did. */
enum class SwitchOutcome { Switched, AlreadyActive }

/**
 * Changes the profile in use while the app runs. Whatever plays is closed first, exactly as leaving the player
 * does (the same calls, nothing more: casting, recordings and reminders are touched only as leaving touches them),
 * then the lock is closed again and only then is the new profile set, so nothing of the old profile is on screen,
 * playing or unlocked under the new one. Nothing is started here, not even the last channel. The caller lands on
 * the guide afterwards.
 *
 * Housekeeping that fails after the player is closed (the pause buffer, the grid) is skipped. A lock that cannot be
 * closed again aborts the switch with the old profile still set: the new profile is never entered with the old
 * profile's items open.
 */
class ProfileSwitcher(
    /** Stops what plays or previews. */
    private val stopPlayback: () -> Unit,
    /** Ends the pause buffer, returning once the provider read is closed. */
    private val endBuffer: suspend () -> Unit,
    /** Lets go of every picture of the multiview grid, when one was built, and forgets its set of pictures. */
    private val releaseMultiview: suspend () -> Unit,
    /** Closes the parental lock again. */
    private val relock: suspend () -> Unit,
    /** The profile in use now. */
    private val current: () -> ProfileId,
    /** Records the profile in use; it neither navigates nor relocks. */
    private val setProfile: suspend (ProfileId) -> Unit,
) {
    suspend fun switchTo(id: ProfileId): SwitchOutcome {
        if (current() == id) return SwitchOutcome.AlreadyActive
        stopPlayback()
        quietly { endBuffer() }
        quietly { releaseMultiview() }
        relock()
        setProfile(id)
        return SwitchOutcome.Switched
    }

    private suspend fun quietly(step: suspend () -> Unit) {
        try {
            step()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The stream is already stopped; what is left is housekeeping that the next open waits for anyway.
        }
    }
}
