package io.github.loopholetv.multiview

import io.github.loopholetv.data.db.LockDao
import io.github.loopholetv.data.db.failClosed
import io.github.loopholetv.data.db.isChannelLockedNow
import io.github.loopholetv.data.parental.LockState
import io.github.loopholetv.data.parental.ParentalLock
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map

/**
 * What decides whether a picture of a channel (or the recording of a channel) may play: the lock the channel or its
 * group carries, and whether the PIN is entered. The grid never asks for the PIN; it only reads this.
 */
interface TileLocks {
    /**
     * Whether channel [key] of [playlistId] is locked right now (a lock and no PIN entered). A lookup that fails
     * throws; the grid counts that as locked.
     */
    suspend fun channelLocked(playlistId: Long, key: String): Boolean

    /** Whether the channel a recording was made from is locked right now; a failed lookup throws. */
    suspend fun recordingLocked(lock: RecordingLock): Boolean

    /** True while the PIN is not entered, and each time that changes. */
    val pinLocked: Flow<Boolean>

    companion object {
        /** Nothing is ever locked, and the PIN state never changes. */
        val NONE: TileLocks = object : TileLocks {
            override suspend fun channelLocked(playlistId: Long, key: String): Boolean = false
            override suspend fun recordingLocked(lock: RecordingLock): Boolean = false
            override val pinLocked: Flow<Boolean> = emptyFlow()
        }
    }
}

/** The channel a recording was made from, as far as its lock is concerned. [toString] holds no name. */
data class RecordingLock(
    val playlistId: Long?,
    val channelKey: String?,
    val channelName: String,
) {
    override fun toString(): String = "RecordingLock()"
}

/** [TileLocks] over the lock tables and the app's PIN state, as the player reads them. */
class PinTileLocks(
    private val pin: ParentalLock,
    private val locks: LockDao,
) : TileLocks {
    override suspend fun channelLocked(playlistId: Long, key: String): Boolean =
        locks.isChannelLockedNow(pin.isUnlocked, playlistId, key)

    override suspend fun recordingLocked(lock: RecordingLock): Boolean {
        if (pin.isUnlocked) return false
        val playlistId = lock.playlistId
        val key = lock.channelKey
        return if (playlistId != null && key != null) {
            locks.isChannelLockedNow(unlocked = false, playlistId, key)
        } else {
            failClosed { locks.channelNameLocked(lock.channelName) }
        }
    }

    override val pinLocked: Flow<Boolean> = pin.state.map { it !is LockState.Unlocked }
}
