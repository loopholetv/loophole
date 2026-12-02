package io.github.loopholetv.player

import io.github.loopholetv.i18n.resolve
import io.github.loopholetv.i18n.EnglishTexts
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlaybackException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

@RunWith(RobolectricTestRunner::class)
class PlaybackErrorMessageTest {

    private val url = "http://provider.example.test/live/someuser/somepass/123.ts"
    private val spec = DataSpec(android.net.Uri.parse(url))

    private fun httpCode(code: Int): PlaybackException {
        val cause = HttpDataSource.InvalidResponseCodeException(
            code, "Status $code for $url", null, emptyMap(), spec, ByteArray(0),
        )
        return ExoPlaybackException.createForSource(cause, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
    }

    /** The message in English. */
    private fun english(channel: String, error: PlaybackException): String = errorMessage(channel, error).resolve(EnglishTexts)

    private fun httpIo(cause: IOException, code: Int = PlaybackException.ERROR_CODE_IO_UNSPECIFIED): PlaybackException {
        val wrapped = HttpDataSource.HttpDataSourceException(
            "Unable to connect to $url", cause, spec, code, HttpDataSource.HttpDataSourceException.TYPE_OPEN,
        )
        return ExoPlaybackException.createForSource(wrapped, code)
    }

    @Test
    fun http509MapsToConnectionLimitMessage() {
        assertEquals(
            "BBC One: provider connection limit reached (another device may be watching)",
            english("BBC One", httpCode(509)),
        )
    }

    @Test
    fun httpStatusTable() {
        val cases = mapOf(
            401 to "Ch: access denied by provider",
            403 to "Ch: access denied by provider",
            404 to "Ch: stream not found",
            429 to "Ch: provider connection limit reached (another device may be watching)",
            458 to "Ch: provider connection limit reached (another device may be watching)",
            509 to "Ch: provider connection limit reached (another device may be watching)",
            500 to "Ch: can't play this stream",
        )
        cases.forEach { (code, expected) -> assertEquals("HTTP $code", expected, english("Ch", httpCode(code))) }
    }

    @Test
    fun unreachableServerCauses() {
        val expected = "Ch: can't reach server"
        assertEquals(expected, english("Ch", httpIo(UnknownHostException("provider.example.test"))))
        assertEquals(expected, english("Ch", httpIo(SocketTimeoutException("timeout"))))
        assertEquals(expected, english("Ch", httpIo(ConnectException("refused"))))
    }

    @Test
    fun networkErrorCodesMapToUnreachable() {
        val expected = "Ch: can't reach server"
        listOf(
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        ).forEach { code ->
            assertEquals(expected, english("Ch", PlaybackException("io $url", IOException(url), code)))
        }
    }

    @Test
    fun otherErrorsAreGeneric() {
        val error = PlaybackException("decoder", null, PlaybackException.ERROR_CODE_DECODING_FAILED)
        assertEquals("Ch: can't play this stream", english("Ch", error))
    }

    @Test
    fun errorMessageHasNoUrl() {
        val errors = listOf(httpCode(509), httpCode(404), httpCode(500), httpIo(UnknownHostException(url)))
        errors.forEach { error ->
            val message = english("Ch", error)
            assertFalse(message, message.contains("://"))
            assertFalse(message, message.contains("provider.example.test"))
            assertFalse(message, message.contains("somepass"))
        }
    }
}
