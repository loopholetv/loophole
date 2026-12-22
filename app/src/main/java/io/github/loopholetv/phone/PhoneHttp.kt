package io.github.loopholetv.phone

import com.squareup.moshi.JsonReader
import com.squareup.moshi.JsonWriter
import io.github.loopholetv.cast.net.HttpRequest
import io.github.loopholetv.cast.net.HttpResponse
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.security.MessageDigest
import okio.Buffer

/** Sends a JSON body written by [write] with [code] and any extra [headers]. */
internal fun HttpResponse.sendJson(
    code: Int,
    headers: Map<String, String> = emptyMap(),
    write: JsonWriter.() -> Unit,
) {
    val buffer = Buffer()
    JsonWriter.of(buffer).use { it.write() }
    val bytes = buffer.readByteArray()
    start(code, JSON_TYPE, bytes.size.toLong(), headers)
    body.write(bytes)
}

/** `{"error":"<error>"}` with [code]. */
internal fun HttpResponse.sendError(code: Int, error: String) = sendJson(code) {
    beginObject()
    name("error").value(error)
    endObject()
}

/**
 * `{"pin":true}` with 401: the phone must enter the PIN and try again. Marked with [OWN_PIN_HEADER]:
 * a refusal this TV makes itself for a direct request says so. One made for a request forwarded from
 * another TV is answered through [withoutOwnMark] and never carries it.
 */
internal fun HttpResponse.sendPinRequired() = sendJson(401, mapOf(OWN_PIN_HEADER to "1")) {
    beginObject()
    name("pin").value(true)
    endObject()
}

/** [this] with [OWN_PIN_HEADER] dropped from whatever is started on it. */
internal fun HttpResponse.withoutOwnMark(): HttpResponse {
    val inner = this
    return object : HttpResponse {
        override fun start(code: Int, contentType: String?, length: Long?, headers: Map<String, String>) =
            inner.start(code, contentType, length, headers - OWN_PIN_HEADER)
        override val body: java.io.OutputStream get() = inner.body
    }
}

/** Present on a PIN refusal that comes from the TV the phone is talking to directly, not from one it reaches through it. */
internal const val OWN_PIN_HEADER = "X-Loophole-Own"

/** A status with no body. */
internal fun HttpResponse.sendEmpty(code: Int) = start(code, null, 0)

/** The whole request body (at most the route's limit, which the server has already checked). */
internal fun HttpRequest.readBytes(): ByteArray {
    if (bodyLength == 0L) return ByteArray(0)
    val out = ByteArrayOutputStream(bodyLength.toInt())
    val buf = ByteArray(4096)
    while (true) {
        val n = body.read(buf)
        if (n < 0) break
        out.write(buf, 0, n)
    }
    if (out.size().toLong() != bodyLength) throw EOFException()
    return out.toByteArray()
}

/**
 * Reads the rest of the body and throws it away, so a client still sending gets the answer.
 * Bounded by the route's limit and deadline; a peer that stops early just ends it.
 */
internal fun HttpRequest.discardBody() {
    if (bodyLength == 0L) return
    val buf = ByteArray(16 * 1024)
    try {
        while (body.read(buf) >= 0) Unit
    } catch (_: IOException) {
        // Gone or too slow: the answer goes out anyway.
    }
}

/** A reader over the request body; reading malformed JSON throws an IOException. */
internal fun HttpRequest.jsonBody(): JsonReader = JsonReader.of(Buffer().write(readBytes()))

/** The value of cookie [name] in a `Cookie` header, or null when it isn't there. */
internal fun cookieValue(header: String?, name: String): String? {
    if (header.isNullOrEmpty()) return null
    for (part in header.split(';')) {
        val eq = part.indexOf('=')
        if (eq < 0) continue
        if (part.substring(0, eq).trim() == name) return part.substring(eq + 1).trim().takeIf { it.isNotEmpty() }
    }
    return null
}

/**
 * Whether a request reached this server by one of its own addresses: [host] (the `Host` header) is
 * in [allowed]. Refuses DNS-rebinding pages, whose requests carry their own name.
 */
internal fun hostAllowed(host: String?, allowed: Set<String>): Boolean = host != null && host in allowed

/**
 * Whether a POST came from the phone page itself: it carries `X-Loophole: 1`, which a plain form
 * or another site can't send without a preflight, and an `Origin`, when there is one, of this host.
 */
internal fun postAllowed(headers: Map<String, String>): Boolean {
    if (headers["x-loophole"] != "1") return false
    val origin = headers["origin"] ?: return true
    val host = headers["host"] ?: return false
    return origin == "http://$host"
}

/** Lower-case hex SHA-256 of [text]. */
internal fun sha256Hex(text: String): String =
    MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

/**
 * Whether the part of a phone path after `/api/` may be sent on to another TV, or accepted from
 * one: the backup, forget, pair, link and tv routes never are (their first segment, as written or
 * percent-decoded, may not start with those names), and the path must be plain: no empty, `.` or
 * `..` segment, no control character, backslash, `?` or `#`.
 */
internal fun forwardedRestAllowed(rest: String): Boolean {
    if (rest.isEmpty() || rest.length > MAX_FORWARD_REST) return false
    if (rest.any { it < ' ' || it == '\u007f' || it == '\\' || it == '?' || it == '#' }) return false
    val segments = rest.split('/')
    if (segments.any { it.isEmpty() || it == "." || it == ".." }) return false
    var first = segments.first()
    repeat(3) {
        if (REFUSED_FIRST_SEGMENTS.any { name -> first.startsWith(name, ignoreCase = true) }) return false
        first = try {
            java.net.URLDecoder.decode(first, "UTF-8")
        } catch (_: IllegalArgumentException) {
            return false
        }
    }
    return segments.all { part ->
        try {
            java.net.URLDecoder.decode(part, "UTF-8").let { it != ".." && it != "." && it.none { c -> c < ' ' || c == '/' || c == '\\' } }
        } catch (_: IllegalArgumentException) {
            false
        }
    }
}

private const val MAX_FORWARD_REST = 512
private val REFUSED_FIRST_SEGMENTS = listOf("backup", "forget", "pair", "link", "tv", "parental")

private const val JSON_TYPE = "application/json; charset=utf-8"
