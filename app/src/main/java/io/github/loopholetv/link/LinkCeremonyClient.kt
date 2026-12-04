package io.github.loopholetv.link

import io.github.loopholetv.cast.CastPeer
import io.github.loopholetv.cast.net.LocalPeersOnly
import io.github.loopholetv.cast.net.isLocalIpv4Literal
import io.github.loopholetv.setup.SetupHost
import io.github.loopholetv.setup.SetupWire
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * The calling side of the link routes ([LinkCeremonyHost]). Only a TV on the local network is ever
 * contacted (checked before each call, and again by [LocalPeersOnly]); redirects are never followed.
 * Nothing here logs, and no failure carries a URL or message out.
 */
internal class LinkCeremonyClient(http: OkHttpClient) {
    private val quick = http.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .addInterceptor(LocalPeersOnly())
        .connectTimeout(QUICK_S, TimeUnit.SECONDS)
        .readTimeout(QUICK_S, TimeUnit.SECONDS)
        .writeTimeout(QUICK_S, TimeUnit.SECONDS)
        .callTimeout(QUICK_S * 2, TimeUnit.SECONDS)
        .build()

    /** The other TV makes its key and keeps its group before it answers: more time than a plain request. */
    private val slow = quick.newBuilder()
        .readTimeout(GROUP_READ_S, TimeUnit.SECONDS)
        .callTimeout(GROUP_READ_S * 2, TimeUnit.SECONDS)
        .build()

    /** The other TV's answer, or [UNREACHABLE] (code 0) when there was none. */
    class Answer(val code: Int, val bytes: ByteArray?) {
        private val fields: SetupWire.Fields? by lazy { bytes?.let(SetupWire::parse) }
        val error: String? get() = fields?.string(LinkCeremonyHost.ERROR)
        val id: String? get() = fields?.string("id")?.takeIf { SetupHost.ID.matches(it) }
        val publicKey: ByteArray? get() = fields?.string("pub")?.let(LinkExchange::unhex)
        override fun toString() = "Answer(code=$code, error=$error)" // not UI text
    }

    /** Asks [peer] to show a code for this TV ([fromId]); a 200 carries the request id. */
    suspend fun ask(peer: CastPeer, fromId: String, publicKey: ByteArray): Answer =
        post(quick, peer, LinkCeremonyHost.ASK, null, SetupWire.write("from" to fromId, "pub" to LinkExchange.hex(publicKey)), SetupWire.JSON)

    /** Sends the confirmation and sealed payload [message] for [peer]'s request [id]; a 200 carries the other TV's. */
    suspend fun group(peer: CastPeer, id: String, message: ByteArray): Answer =
        post(slow, peer, LinkCeremonyHost.GROUP, id, message, OCTETS)

    /** Tells [peer] the request [id] is over. Best effort. */
    suspend fun cancel(peer: CastPeer, id: String, reason: LinkCeremonyHost.End) {
        post(quick, peer, LinkCeremonyHost.CANCEL, id, SetupWire.write("reason" to reason.wire), SetupWire.JSON)
    }

    private suspend fun post(client: OkHttpClient, peer: CastPeer, route: String, id: String?, body: ByteArray, type: String): Answer =
        withContext(Dispatchers.IO) {
            val url = url(peer, route, id) ?: return@withContext UNREACHABLE
            try {
                val request = Request.Builder().url(url).post(body.toRequestBody(type.toMediaType())).build()
                client.newCall(request).await().use { response ->
                    val source = response.body.source()
                    val bytes = if (source.request(MAX_REPLY_BYTES + 1)) null else source.readByteArray()
                    Answer(response.code, bytes)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                UNREACHABLE
            }
        }

    private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        enqueue(
            object : Callback {
                override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)

                override fun onResponse(call: Call, response: Response) {
                    if (cont.isActive) cont.resume(response) else response.close()
                }
            },
        )
    }

    companion object {
        val UNREACHABLE = Answer(0, null)
        private const val OCTETS = "application/octet-stream"
        private const val QUICK_S = 5L
        private const val GROUP_READ_S = 20L
        private const val MAX_REPLY_BYTES = 32L * 1024

        /** `http://<host>:<port><route>[?id=]`; null unless [peer] is on the local network. */
        private fun url(peer: CastPeer, route: String, id: String?): HttpUrl? {
            if (peer.port !in 1..65_535 || !isLocalIpv4Literal(peer.host)) return null
            val b = HttpUrl.Builder().scheme("http").host(peer.host).port(peer.port)
            route.trim('/').split('/').forEach { b.addPathSegment(it) }
            if (id != null) b.addQueryParameter("id", id)
            return b.build()
        }
    }
}
