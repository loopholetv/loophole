package io.github.loopholetv.data.repo

sealed interface ImportError {
    /** Network failure: refused, unknown host, timeout, dropped mid-download, invalid address. */
    data object Unreachable : ImportError

    /** Xtream login rejected, or HTTP 401/403 for an M3U URL. */
    data object AuthFailed : ImportError

    /** Download/login succeeded but there were no usable channels. */
    data object EmptyPlaylist : ImportError

    /** The response is not a playlist (e.g. an HTML page) or not the Xtream JSON we expect. */
    data object NotAPlaylist : ImportError

    /** A bug or unexpected condition (not a network/source problem). */
    data object Unexpected : ImportError

    /** Any other non-2xx HTTP status. */
    data class Http(val code: Int) : ImportError
}

// English texts that are stored (a playlist's `lastError`) or sent to the phone page. What the TV
// shows is looked up from them by `knownMessage`, so older stored rows keep translating.
internal const val UNREACHABLE_COPY = "Couldn't reach the server. Check the address and your internet connection." // not UI text
internal const val AUTH_FAILED_COPY = "The server rejected the username or password." // not UI text
internal const val EMPTY_PLAYLIST_COPY = "The playlist loaded but contained no channels." // not UI text
internal const val NOT_A_PLAYLIST_COPY = "That address didn't return a playlist." // not UI text
internal const val UNEXPECTED_COPY = "Something went wrong while loading the playlist." // not UI text

/** English copy for an import failure. Never includes the raw (URL-bearing) failure message. */
fun errorCopy(error: ImportError): String = when (error) {
    ImportError.Unreachable -> UNREACHABLE_COPY
    ImportError.AuthFailed -> AUTH_FAILED_COPY
    ImportError.EmptyPlaylist -> EMPTY_PLAYLIST_COPY
    ImportError.NotAPlaylist -> NOT_A_PLAYLIST_COPY
    ImportError.Unexpected -> UNEXPECTED_COPY
    is ImportError.Http -> "The server returned an error (${error.code})." // not UI text
}

/** Stored as a playlist's `vodError` when its Xtream films or series couldn't be updated (the channels may still have been). */
const val VOD_NOT_UPDATED = "Films and series couldn't be updated" // not UI text

/** Trims [raw] and prepends "http://" unless it already starts with http:// or https:// (any case). */
fun withHttpScheme(raw: String): String {
    val t = raw.trim()
    return if (t.startsWith("http://", ignoreCase = true) || t.startsWith("https://", ignoreCase = true)) t else "http://$t"
}

sealed interface ImportResult {
    data class Success(val playlistId: Long, val channelCount: Int) : ImportResult

    /** [message] is redacted and safe to show or store. */
    data class Failure(val error: ImportError, val message: String) : ImportResult

    /**
     * An update stopped because a copied setup is replacing every playlist. Not a failure: nothing
     * changed, nothing was stored, and the copied playlists are updated next.
     */
    data object Stopped : ImportResult
}

/** Thrown inside an import to abort (and roll back) with a specific [error]. Message is not yet redacted. */
internal class ImportFailure(val error: ImportError, message: String) : Exception(message)
