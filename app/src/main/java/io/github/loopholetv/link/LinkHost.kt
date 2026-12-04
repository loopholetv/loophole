package io.github.loopholetv.link

import io.github.loopholetv.cast.net.HttpRequest
import io.github.loopholetv.cast.net.HttpResponse
import io.github.loopholetv.cast.net.LocalHttpServer
import io.github.loopholetv.cast.net.isLocalPeer
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import kotlinx.coroutines.CancellationException

/**
 * A request that passed [LinkAuth]. [body] is the plain body, released frame by frame as each
 * frame authenticates; reading it throws [LinkFrameException] when the sealed body is not intact.
 * [path] and [query] are the request's own; [challenge] names the exchange.
 */
class SignedRequest(
    val group: LinkGroup,
    val path: String,
    val query: Map<String, String>,
    val remote: InetAddress,
    val body: InputStream,
    val challenge: String,
) {
    override fun toString() = "SignedRequest(group=$group, remote=${remote.hostAddress})" // not UI text
}

/**
 * The linked-TV side of a [LocalHttpServer]: `GET /l/challenge`, and the signed routes other
 * features add with [signed]. Only addresses [isLocal] accepts are served. A signed route's request
 * body arrives sealed ([LinkFrames]) and its response leaves sealed, with the same key and with
 * its status inside the sealed frames: every outcome the handler produces, an empty one included,
 * is sealed, and the reply is always of the sealed type (a handler's content type and headers are
 * not sent). Only refusals made before the handler runs travel unsealed. Nothing here
 * logs a body, key, path, query or challenge.
 */
class LinkHost(
    private val auth: LinkAuth,
    private val isLocal: (InetAddress) -> Boolean = ::isLocalPeer,
) {
    private class SignedRoute(
        val method: String,
        val prefix: String,
        val maxPlainBytes: Long,
        val bodyTimeoutMs: Long,
        val handler: suspend (SignedRequest, HttpResponse) -> Unit,
    )

    private val lock = Any()
    private var server: LocalHttpServer? = null
    private val pending = ArrayList<SignedRoute>()

    /** Adds `GET /l/challenge` to [server], and every route added with [signed]. */
    fun register(server: LocalHttpServer) {
        val routes = synchronized(lock) {
            this.server = server
            pending.toList()
        }
        server.route("GET", CHALLENGE_PATH, ::challenge)
        routes.forEach { install(server, it) }
    }

    /**
     * Serves [method] requests under [prefix] to [handler] once they are signed. A plain body of up
     * to [maxPlainBytes] is taken (0 takes none) and must arrive within [bodyTimeoutMs]. The
     * handler's response is sealed on its way out. A refusal never reaches the handler.
     */
    fun signed(
        method: String,
        prefix: String,
        maxPlainBytes: Long,
        bodyTimeoutMs: Long,
        handler: suspend (SignedRequest, HttpResponse) -> Unit,
    ) {
        val route = SignedRoute(method, prefix, maxPlainBytes, bodyTimeoutMs, handler)
        val target = synchronized(lock) {
            pending.removeAll { it.method == method && it.prefix == prefix }
            pending += route
            server
        }
        target?.let { install(it, route) }
    }

    private fun install(server: LocalHttpServer, route: SignedRoute) {
        // A sealed body is never empty, so a route that takes none is the only one with a limit of 0.
        val maxSealed = if (route.maxPlainBytes == 0L) 0L else LinkFrames.sealedLength(route.maxPlainBytes)
        server.route(route.method, route.prefix, maxSealed, route.bodyTimeoutMs) { req, res ->
            serve(route, req, res)
        }
    }

    private suspend fun challenge(req: HttpRequest, res: HttpResponse) {
        if (!isLocal(req.remote)) return empty(res, 403)
        val c = auth.challenge(req.remote.hostAddress.orEmpty()) ?: return empty(res, 429)
        val json = """{"c":"$c"}""".toByteArray(Charsets.UTF_8)
        res.start(200, "application/json", json.size.toLong())
        res.body.write(json)
    }

    private suspend fun serve(route: SignedRoute, req: HttpRequest, res: HttpResponse) {
        if (!isLocal(req.remote)) return empty(res, 403)
        val head = LinkHead(
            method = req.method,
            path = LinkAuth.canonicalTarget(req.path, req.query),
            remote = req.remote.hostAddress.orEmpty(),
            groupId = req.headers[HEADER_GROUP],
            challenge = req.headers[HEADER_CHALLENGE],
            nonce = req.headers[HEADER_NONCE],
            signature = req.headers[HEADER_AUTH],
            sealedLength = req.bodyLength,
        )
        when (val verdict = auth.verify(head)) {
            is LinkVerdict.Refused -> {
                if (verdict.code == 403) {
                    val text = UNKNOWN_GROUP.toByteArray(Charsets.UTF_8)
                    res.start(403, "text/plain", text.size.toLong())
                    res.body.write(text)
                } else {
                    empty(res, verdict.code)
                }
            }
            is LinkVerdict.Accepted -> run(route, req, res, verdict)
        }
    }

    private suspend fun run(route: SignedRoute, req: HttpRequest, res: HttpResponse, verdict: LinkVerdict.Accepted) {
        val exchange = verdict.exchange
        val key = LinkFrames.deriveKey(verdict.group.key, exchange)
        val body = if (req.bodyLength == 0L) NoBody else LinkFrames.opener(key, exchange, req.body, response = false)
        val sealed = SealedResponse(res, key, exchange)
        try {
            route.handler(SignedRequest(verdict.group, req.path, req.query, req.remote, body, exchange), sealed)
            // Whatever the handler read, the rest of the body must be intact too before a reply stands.
            body.copyTo(DiscardOutput)
        } catch (e: CancellationException) {
            throw e
        } catch (e: LinkFrameException) {
            // The request's own body was altered or cut short.
            if (sealed.started) throw e
            return sealed.replyEmpty(400)
        } catch (e: Exception) {
            // Anything else the handler throws, an IOException of its own included, is the handler's failure.
            if (sealed.started) throw e
            return sealed.replyEmpty(500)
        }
        if (!sealed.started) sealed.replyEmpty(200) else sealed.finish()
    }

    private fun empty(res: HttpResponse, code: Int) = res.start(code, null, 0)

    /** The handler's response, with its body sealed; the type and extra headers of the plain response are not sent. */
    private class SealedResponse(
        private val real: HttpResponse,
        private val key: ByteArray,
        private val challenge: String,
    ) : HttpResponse {
        var started = false
            private set
        private var sealer: OutputStream? = null

        override fun start(code: Int, contentType: String?, length: Long?, headers: Map<String, String>) {
            check(!started) { "already started" }
            // These statuses can't carry the sealed frame the reply is made of.
            require(code !in 100..199 && code != 204 && code != 304) { "a sealed reply needs a status with a body" }
            real.start(code, "application/octet-stream", length?.let(LinkFrames::sealedLength), mapOf(HEADER_SEALED to "1"))
            sealer = LinkFrames.sealer(key, challenge, real.body, response = true, status = code)
            started = true
        }

        override val body: OutputStream = object : OutputStream() {
            private fun out() = checkNotNull(sealer) { "start() must be called before writing the body" }
            override fun write(b: Int) = out().write(b)
            override fun write(b: ByteArray, off: Int, len: Int) = out().write(b, off, len)
            override fun flush() = out().flush()
        }

        fun finish() {
            sealer?.close()
        }

        /** A sealed reply with no body: one final frame. (Not 204: that status may carry no body at all.) */
        fun replyEmpty(code: Int) {
            start(code, null, 0, emptyMap())
            finish()
        }
    }

    companion object {
        const val CHALLENGE_PATH = "/l/challenge"
        const val HEADER_GROUP = "x-link-group"
        const val HEADER_CHALLENGE = "x-link-challenge"
        const val HEADER_NONCE = "x-link-nonce"
        const val HEADER_AUTH = "x-link-auth"
        const val HEADER_SEALED = "X-Link-Sealed"
        const val UNKNOWN_GROUP = "unknown_group"
    }
}

/** The body of a request without one. */
private object NoBody : InputStream() {
    override fun read(): Int = -1
}
