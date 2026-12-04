package io.github.loopholetv.data.db

/** What matching a channel to a synced mark needs of it: not the whole row. [guideId] is the playlist's guide id. */
data class ChannelIndexRow(val playlistId: Long, val key: String, val name: String, val guideId: String?) {
    /** Keys and names are the user's data. */
    override fun toString() = "ChannelIndexRow(playlistId=$playlistId)"
}

/** What matching a film or show to a synced mark needs of it. */
data class TitleIndexRow(val playlistId: Long, val key: String, val name: String, val year: Int?) {
    override fun toString() = "TitleIndexRow(playlistId=$playlistId)"
}
