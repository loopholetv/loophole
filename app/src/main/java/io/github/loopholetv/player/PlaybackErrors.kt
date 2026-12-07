package io.github.loopholetv.player

import androidx.annotation.StringRes
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.HttpDataSource
import io.github.loopholetv.R
import io.github.loopholetv.i18n.UiText
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

private val UNREACHABLE_ERROR_CODES = setOf(
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
)

/**
 * A user-facing message for a playback failure. Built only from [channelName] and fixed text, so it
 * never contains the stream URL (Media3 exception messages often do).
 */
fun errorMessage(channelName: String, error: PlaybackException): UiText = channelError(channelName, errorReason(error))

/** The reason text of a playback failure, with no channel name: the same mapping [errorMessage] uses. */
@StringRes
fun errorReason(error: PlaybackException): Int {
    val causes = generateSequence<Throwable>(error) { it.cause }.take(MAX_CAUSE_DEPTH).toList()
    val httpCode = causes.filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode
    return when {
        httpCode == 401 || httpCode == 403 -> R.string.player_error_denied
        httpCode == 404 -> R.string.player_error_not_found
        httpCode == 429 || httpCode == 458 || httpCode == 509 -> R.string.player_error_limit
        httpCode != null -> GENERIC
        error.errorCode in UNREACHABLE_ERROR_CODES || causes.any(::isUnreachable) -> R.string.player_error_unreachable
        else -> GENERIC
    }
}

/** The message for a stream that failed for no particular reason. */
fun cantPlayMessage(name: String): UiText = channelError(name, GENERIC)

/** "<channel>: <reason>" as one text, so a language can order and punctuate it as it needs. */
fun channelError(name: String, @StringRes reason: Int): UiText =
    UiText.Res(R.string.player_error_with_channel, listOf(UiText.Raw(name), UiText.Res(reason)))

private fun isUnreachable(t: Throwable): Boolean =
    t is UnknownHostException || t is SocketTimeoutException || t is ConnectException || t is NoRouteToHostException

private val GENERIC = R.string.player_error_cant_play
private const val MAX_CAUSE_DEPTH = 16
