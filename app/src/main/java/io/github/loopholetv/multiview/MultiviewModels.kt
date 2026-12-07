package io.github.loopholetv.multiview

import androidx.media3.common.Player
import io.github.loopholetv.i18n.UiText

/** What one picture of the grid shows. */
sealed interface TileSource {
    /** A live channel; it holds one connection on its playlist's provider while it plays. */
    data class Live(val channelId: Long, val playlistId: Long) : TileSource

    /** A recording, played from its file: no provider connection. */
    data class Recording(val id: Long) : TileSource
}

/** Where a picture is in its life. Messages are built from fixed texts only: never an address or a name. */
sealed interface TileStatus {
    data object Connecting : TileStatus

    data object Playing : TileStatus

    /**
     * The picture could not open or failed; it holds no connection and no decoder. [details] are further fixed lines.
     * With [offersPicker] false, OK on it removes the picture instead of opening the picker.
     */
    data class Message(
        val text: UiText,
        val offersPicker: Boolean = true,
        val details: List<UiText> = emptyList(),
    ) : TileStatus

    /** The picture was closed by the grid; it holds nothing. */
    data class Closed(val text: UiText) : TileStatus

    /** A recording reached its end: its last frame stays on show and [text] says so. */
    data class Ended(val text: UiText) : TileStatus
}

/** The name of a status' kind, for logs and `toString`: never its text. */
internal fun TileStatus.kind(): String = when (this) {
    TileStatus.Connecting -> "Connecting" // not UI text
    TileStatus.Playing -> "Playing" // not UI text
    is TileStatus.Message -> "Message" // not UI text
    is TileStatus.Closed -> "Closed" // not UI text
    is TileStatus.Ended -> "Ended" // not UI text
}

/** One cell of the grid as the screen draws it. [name] is null for a locked channel. */
data class TileUi(
    val id: Int,
    val source: TileSource,
    val status: TileStatus,
    val name: UiText?,
    val hasSound: Boolean,
    val recording: Boolean,
    /** A recording that is still being written. */
    val inProgress: Boolean = false,
    /** The player a view draws for this picture; null while there is none. */
    val player: Player? = null,
) {
    override fun toString(): String = "TileUi(id=$id, status=${status.kind()})"
}

/** The whole grid: [focus] and [soundTile] are indexes into [tiles], or null. */
data class MultiviewUi(
    val tiles: List<TileUi>,
    val focus: Int?,
    val soundTile: Int?,
    val maxPictures: Int,
    val notice: UiText?,
    /** Whether another picture may be added: fewer than four, and the device's picture cap allows one more. */
    val canAdd: Boolean = true,
    /** What the add tile says instead of "add a picture" when the device's cap, not the count, stops one; else null. */
    val addNotice: UiText? = null,
    /**
     * Every picture was let go of (the app was left, say) and the set is kept to open again: an empty grid in
     * this state is not a grid that ended.
     */
    val resting: Boolean = false,
    /** The grid was ended from outside (the sleep timer ran out); the screen leaves for the guide. */
    val ended: Boolean = false,
) {
    override fun toString(): String = "MultiviewUi(tiles=${tiles.size}, focus=$focus, sound=$soundTile, max=$maxPictures)"

    companion object {
        val EMPTY = MultiviewUi(emptyList(), null, null, 4, null)
    }
}
