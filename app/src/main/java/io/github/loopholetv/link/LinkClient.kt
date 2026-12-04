package io.github.loopholetv.link

import io.github.loopholetv.cast.CastPeer
import io.github.loopholetv.cast.net.LocalPeersOnly
import io.github.loopholetv.cast.net.isLocalIpv4Literal
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import java.net.URLDecoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink

/**
 * This TV's side of [LinkHost]: signed, sealed requests to another linked TV. Only a peer on the
 * local network is contacted (checked right before each request), redirects are never followed and
 * a request is never repeated. Nothing here logs a body, key, path, query or challenge.
 */
class LinkClient(
    http: OkHttpClient,
    private val group: () -> LinkGroup?,
    private val random: SecureRandom = SecureRandom(),
) {
    private val http = http.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .addInterceptor(LocalPeersOnly())
        .build()

    /**
     * Sends [method] [path] (a path with an optional query) to [peer], with [body] ([bodyLength]
     * bytes) when there is one, and gives [read] the status and the plain response body, which is
     * only available inside [read]. The status is part of what the reply seals, so it can't be
     * rewritten on the way. The body is read as it arrives: reading it throws [LinkFrameException]
     * if it is not intact, and a reply whose last frame does not authenticate is a failure even if
     * [read] stopped early. A reply that is not sealed counts only when it is a refusal made before
     * the request was read (401, 403, 410, 413, 429), and then [read] gets an empty body.
     *
     * Null when this TV holds no group, [peer] is not a local TV, it can't be reached, or it
     * answers with anything else (an unsealed success, another status without a seal, a reply that
     * is not intact). [peer]'s id is part of what is signed, so a request meant for one TV is
     * refused by another.
     */
    suspend fun <T> call(
        peer: CastPeer,
        method: String,
        path: String,
        body: InputStream?,
        bodyLength: Long,
        read: suspend (code: Int, body: InputStream) -> T,
    ): T? {
        val held = group() ?: return null
        val base = baseUrl(peer) ?: return null
        val target = target(path)
        return try {
            withContext(Dispatchers.IO) {
                val challenge = fetchChallenge(base) ?: return@withContext null
                val sealedLength = if (body == null) 0L else LinkFrames.sealedLength(bodyLength)
                // The caller's own freshness: a peer that repeats a challenge still gets a new key.
                val nonce = ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it.toInt() and 0xFF) }
                val exchange = challenge + nonce
                val signature = LinkAuth.sign(held, method, target, challenge, nonce, peer.id, sealedLength)
                val key = LinkFrames.deriveKey(held.key, exchange)
                val request = Request.Builder()
                    .url(base.toString().trimEnd('/') + target)
                    .header(HEADER_GROUP, held.id)
                    .header(HEADER_CHALLENGE, challenge)
                    .header(HEADER_NONCE, nonce)
                    .header(HEADER_AUTH, signature)
                    .method(method, requestBody(method, body, bodyLength, sealedLength, key, exchange))
                    .build()
                execute(request) { response ->
                    val code = response.code
                    if (response.header(LinkHost.HEADER_SEALED) != "1") {
                        // Not sealed: only a refusal made before the request was read is believable as a hint.
                        return@execute if (code in UNSEALED_REFUSALS) read(code, EmptyStream) else null
                    }
                    val stream = LinkFrames.opener(key, exchange, response.body.byteStream(), response = true, status = code)
                    val result = read(code, stream)
                    // The reply stands only if every frame, the last included, authenticated.
                    stream.copyTo(DiscardOutput)
                    result
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            null
        }
    }

    private suspend fun fetchChallenge(base: HttpUrl): String? = execute(
        Request.Builder().url(base.newBuilder().encodedPath(LinkHost.CHALLENGE_PATH).build()).build(),
    ) { response ->
        if (response.code != 200) return@execute null
        val source = response.body.source()
        source.request(MAX_CHALLENGE_REPLY)
        val text = source.buffer.readUtf8(minOf(source.buffer.size, MAX_CHALLENGE_REPLY))
        CHALLENGE_REPLY.matchEntire(text)?.groupValues?.get(1)
    }

    /** Runs [request], and [block] on its response; the call is cancelled with the coroutine. */
    private suspend fun <R> execute(request: Request, block: suspend (Response) -> R): R = coroutineScope {
        val call = http.newCall(request)
        val closer = launch {
            try {
                awaitCancellation()
            } finally {
                call.cancel()
            }
        }
        try {
            call.execute().use { block(it) }
        } finally {
            closer.cancel()
        }
    }

    private fun requestBody(
        method: String,
        body: InputStream?,
        bodyLength: Long,
        sealedLength: Long,
        key: ByteArray,
        challenge: String,
    ): RequestBody? {
        if (method == "GET" || method == "DELETE") {
            require(body == null) { "no body for $method" }
            return null
        }
        if (body == null) return ByteArray(0).toRequestBody()
        return object : RequestBody() {
            override fun contentType() = "application/octet-stream".toMediaType()
            override fun contentLength() = sealedLength
            override fun isOneShot() = true
            override fun writeTo(sink: BufferedSink) {
                LinkFrames.seal(key, challenge, body, bodyLength, sink.outputStream())
            }
        }
    }

    private companion object {
        const val HEADER_GROUP = "X-Link-Group"
        const val HEADER_CHALLENGE = "X-Link-Challenge"
        const val HEADER_NONCE = "X-Link-Nonce"
        /**
         * The refusals a TV makes before it reads a request, and so can't seal. They are unauthenticated:
         * another device can forge them, so a caller treats one as a hint (never as "that TV is Off").
         * An unsealed 503 ("not ready yet") is not among them: it reads as no answer, to try again later.
         */
        val UNSEALED_REFUSALS = setOf(401, 403, 410, 413, 429)
        const val HEADER_AUTH = "X-Link-Auth"
        const val MAX_CHALLENGE_REPLY = 256L
        val CHALLENGE_REPLY = Regex("""\{"c":"([0-9a-f]{32})"\}""")
        val PATH = Regex("""/[A-Za-z0-9_./-]{0,200}""")

        fun baseUrl(peer: CastPeer): HttpUrl? {
            if (peer.port !in 1..65_535 || !isLocalIpv4Literal(peer.host)) return null
            return HttpUrl.Builder().scheme("http").host(peer.host).port(peer.port).build()
        }

        /** [path] with its query in the form both sides sign. */
        fun target(path: String): String {
            val plain = path.substringBefore('?')
            require(PATH.matches(plain)) { "bad path" }
            val query = LinkedHashMap<String, String>()
            if ('?' in path) {
                path.substringAfter('?').split('&').filter { it.isNotEmpty() }.forEach {
                    query[URLDecoder.decode(it.substringBefore('='), "UTF-8")] = URLDecoder.decode(it.substringAfter('=', ""), "UTF-8")
                }
            }
            return LinkAuth.canonicalTarget(plain, query)
        }
    }
}

private object EmptyStream : InputStream() {
    override fun read(): Int = -1
}
