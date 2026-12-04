package io.github.loopholetv.pause

import io.github.loopholetv.cast.CastHost
import io.github.loopholetv.cast.net.HttpRequest
import io.github.loopholetv.cast.net.HttpResponse
import io.github.loopholetv.cast.net.LocalHttpServer
import java.io.IOException
import java.net.InetAddress
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Serves the live buffer to this TV's own player: `GET /pause/<sessionId>` on loopback, where the id
 * is the session's secret. Anyone else on the network, and any other address, is refused.
 *
 * The read starts at the byte given by `?from=N`, by `Range: bytes=N-`, or by both added together (a
 * player reconnecting a read that began at `?from=`); with neither it starts at the oldest byte kept.
 * A `Range` gets 206, a plain request 200, both as `video/mp2t`. A reader at the live edge waits for
 * more. A reader the buffer had to leave behind is ended, and the byte to move to is in the session's
 * state; a start older than the buffer holds begins at the oldest byte and says so the same way.
 *
 * Nothing here logs the path, which holds the session id.
 */
class BufferServer(private val server: LocalHttpServer) {
    private val sessions = ConcurrentHashMap<String, PauseSession>()

    init {
        server.route("GET", ROUTE) { req, res -> handle(req, res) }
    }

    /** The port of the underlying server, once it runs. */
    val port: Int? get() = server.port

    /** Starts the server on loopback only, unless it already runs; returns its port. */
    @Synchronized
    fun start(): Int = server.port ?: server.start(listOf(InetAddress.getByName(LOOPBACK)))

    internal fun register(session: PauseSession) {
        sessions[session.id] = session
    }

    internal fun unregister(session: PauseSession) {
        sessions.remove(session.id, session)
    }

    /** Where [session] is served from, without its read position. */
    internal fun urlFor(session: PauseSession): String = "http://$LOOPBACK:${port ?: 0}$ROUTE/${session.id}"

    internal suspend fun handle(req: HttpRequest, res: HttpResponse) {
        if (!req.remote.isLoopbackAddress) return res.empty(403)
        val given = req.path.removePrefix("$ROUTE/")
        val session = sessions.values.firstOrNull { sameSecret(given, it.id) } ?: return res.empty(404)
        val range = CastHost.rangeStart(req.headers["range"])
        val from = req.query[PauseSession.FROM]
        val start = from?.toLongOrNull()?.takeIf { it >= 0 }
        if (from != null && start == null) return res.empty(400)
        val absolute = if (range == null && start == null) null else (start ?: 0L) + (range ?: 0L)
        val reader = session.openReader(absolute)
        try {
            if (range == null) {
                res.start(200, TS_TYPE)
            } else {
                res.start(206, TS_TYPE, headers = mapOf("Content-Range" to "bytes $range-*/*")) // not UI text
            }
            val buf = ByteArray(CHUNK)
            while (true) {
                val n = reader.read(buf, 0, buf.size)
                if (n < 0) break
                if (n > 0) res.body.write(buf, 0, n)
            }
        } catch (_: IOException) {
            // The player went away, or the reader was overtaken or closed: the response just ends.
        } finally {
            session.readerDone(reader)
        }
    }

    private fun HttpResponse.empty(code: Int) = start(code, null, 0)

    private fun sameSecret(given: String, expected: String): Boolean =
        MessageDigest.isEqual(given.toByteArray(), expected.toByteArray())

    companion object {
        const val ROUTE = "/pause"
        private const val LOOPBACK = "127.0.0.1"
        private const val TS_TYPE = "video/mp2t"
        private const val CHUNK = 64 * 1024
    }
}
