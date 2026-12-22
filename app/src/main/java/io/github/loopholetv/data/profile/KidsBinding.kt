package io.github.loopholetv.data.profile

import android.util.Log
import io.github.loopholetv.data.parental.LockState
import io.github.loopholetv.data.parental.ParentalLock
import io.github.loopholetv.setup.HoldReasons
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Keeps the parental lock and the request holds in step with the profile in use: [ParentalLock.kids] and
 * [ParentalLock.kidsAtExit] follow the session, and the Kids hold on other TVs' setup and link requests is on
 * while a Kids profile is in use.
 *
 * [start] sets the lock's flags from what the session loaded before it returns, so a restored activity has them
 * before anything reads the lock, then follows the session. The collectors run where the session publishes, so a
 * Kids profile is never active while the lock still allows opening. The lock is closed again when Kids turns on.
 */
class KidsBinding(
    private val session: ProfileSession,
    private val lock: ParentalLock,
    private val holds: HoldReasons,
    private val scope: CoroutineScope,
) {
    private var started = false

    private companion object {
        const val TAG = "KidsBinding"
        const val RELOCK_TRIES = 3
        const val RELOCK_RETRY_MS = 500L
    }

    suspend fun start() {
        if (started) return
        started = true
        apply(session.isKids.value)
        lock.kidsAtExit = session.kidsAtExit.value
        lock.onForgot = {
            session.clearKidsAtExit()
            session.refresh()
        }
        scope.launch(Dispatchers.Unconfined) { session.isKids.collect(::apply) }
        scope.launch(Dispatchers.Unconfined) { session.kidsAtExit.collect { lock.kidsAtExit = it } }
        // A PIN set or removed (Settings, a copied setup, a restore, Forgot PIN) changes whether the flagged profile in
        // use is Kids in effect: work it out again at once.
        scope.launch {
            lock.state.map { it !is LockState.NoPin }.distinctUntilChanged().drop(1).collect {
                try {
                    session.refresh()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "refresh on a PIN change failed: ${e.javaClass.simpleName}")
                }
            }
        }
    }

    private fun apply(kids: Boolean) {
        val was = lock.kids
        lock.kids = kids
        holds.set(HoldReasons.Reason.KIDS, kids)
        if (kids && !was) {
            scope.launch {
                // The lock's state already reads locked and refuses to open while Kids is on; this closes the stored
                // visibility too, and is tried again a few times so a failed write does not leave it open.
                repeat(RELOCK_TRIES) { attempt ->
                    try {
                        lock.relock()
                        return@launch
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "relock on Kids failed: ${e.javaClass.simpleName}")
                        if (attempt < RELOCK_TRIES - 1) delay(RELOCK_RETRY_MS)
                    }
                }
            }
        }
    }

    /**
     * Runs [askPin], which shows the leave-Kids pad and answers true only for a right PIN, and on success clears
     * the flag that makes the next start ask again. A pad that fails or is cancelled leaves Kids as it was.
     */
    suspend fun leaveKids(askPin: suspend () -> Boolean): Boolean {
        val ok = try {
            askPin()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        if (ok) session.clearKidsAtExit()
        return ok
    }
}
