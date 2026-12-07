package io.github.loopholetv.multiview

/** What the recording coordinator asks of the grid of pictures, when one is built. */
interface MultiviewHooks {
    /** Closes every picture and lets go of its connection. */
    suspend fun releaseAll()

    /** Whether a live picture of [channelId] is open. */
    fun liveTileOn(channelId: Long): Boolean

    /** Closes one live picture on [host]; false when there was none. */
    suspend fun closeOneLiveTileOn(host: String): Boolean

    /** Turns the live picture of [channelId] into the picture of recording [recordingId]. */
    suspend fun convertToRecording(channelId: Long, recordingId: Long)

    companion object {
        val NONE: MultiviewHooks = object : MultiviewHooks {
            override suspend fun releaseAll() = Unit
            override fun liveTileOn(channelId: Long): Boolean = false
            override suspend fun closeOneLiveTileOn(host: String): Boolean = false
            override suspend fun convertToRecording(channelId: Long, recordingId: Long) = Unit
        }
    }
}

/** [MultiviewHooks] answered by the grid once it exists; before that, nobody has a picture to give up. */
class ControllerHooks(private val grid: () -> MultiviewController?) : MultiviewHooks {
    override suspend fun releaseAll() {
        grid()?.releaseAll()
    }

    override fun liveTileOn(channelId: Long): Boolean = grid()?.liveTileOn(channelId) ?: false

    override suspend fun closeOneLiveTileOn(host: String): Boolean = grid()?.closeOneLiveTileOn(host) ?: false

    override suspend fun convertToRecording(channelId: Long, recordingId: Long) {
        grid()?.convertToRecording(channelId, recordingId)
    }
}
