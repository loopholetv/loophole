package io.github.loopholetv.sync

import io.github.loopholetv.link.LinkAuth
import io.github.loopholetv.link.LinkFrames
import io.github.loopholetv.link.LinkGroup
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** A hand-made signed POST, so a challenge can be used twice. */
internal class RawSignedPost(private val port: Int, private val group: LinkGroup, private val recipient: String) {
    class Sent(val code: Int, val challenge: String)

    private val http = OkHttpClient()

    fun send(path: String, body: ByteArray, reuseChallenge: String?): Sent {
        val challenge = reuseChallenge ?: http.newCall(Request.Builder().url("http://127.0.0.1:$port/l/challenge").build())
            .execute().use { r -> Regex("\"c\":\"([0-9a-f]{32})\"").find(r.body.string())!!.groupValues[1] }
        val nonce = "0123456789abcdef0123456789abcdef"
        val exchange = challenge + nonce
        val key = LinkFrames.deriveKey(group.key, exchange)
        val sealed = ByteArrayOutputStream().also { LinkFrames.seal(key, exchange, ByteArrayInputStream(body), body.size.toLong(), it) }.toByteArray()
        val signature = LinkAuth.sign(group, "POST", path, challenge, nonce, recipient, sealed.size.toLong())
        val request = Request.Builder().url("http://127.0.0.1:$port$path")
            .header("X-Link-Group", group.id).header("X-Link-Challenge", challenge).header("X-Link-Nonce", nonce)
            .header("X-Link-Auth", signature)
            .post(sealed.toRequestBody("application/octet-stream".toMediaType())).build()
        return http.newCall(request).execute().use { Sent(it.code, challenge) }
    }
}
