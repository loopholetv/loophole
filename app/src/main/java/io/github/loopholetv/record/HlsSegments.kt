package io.github.loopholetv.record

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The parts of following a live HLS stream that recording and the pause buffer share: reading a playlist,
 * choosing a variant, picking the segments not yet written, fetching AES-128 keys, and copying a segment
 * (decrypted when it is encrypted) to [write], one request at a time. It keeps its place between
 * playlists, so a playlist read again never repeats a segment.
 *
 * Requests are made with [newRequest], so playlists, keys and segments carry the same headers.
 * Key bytes live only as long as the few keys a stream rotates through. Nothing here logs a URL or a key.
 */
internal class HlsSegments(
    private val http: OkHttpClient,
    private val newRequest: (HttpUrl) -> Request,
    private val retryDelay: suspend (Long) -> Unit,
    private val write: suspend (ByteArray, Int, Int) -> Unit,
    /** How many of the newest segments a first look at a playlist (or a restarted numbering) takes. */
    private val firstSegments: Int = DEFAULT_FIRST_SEGMENTS,
) {
    /** Places where the media sequence jumped or restarted, so segments were missed. */
    var gaps = 0
        private set

    class Key(val method: String, val uri: HttpUrl?, val iv: ByteArray?, val ivInvalid: Boolean)
    class InitMap(val uri: HttpUrl)
    class Seg(val seq: Long, val uri: HttpUrl, val key: Key?, val map: InitMap?, val discontinuity: Boolean = false) {
        /** Encrypted in a way this cannot read. */
        val unsupportedKey: Boolean get() = key != null && (key.method != "AES-128" || key.uri == null)
    }
    class Media(val seqTagged: Boolean, val target: Int?, val end: Boolean, val segs: List<Seg>)

    private var nextSeq: Long? = null
    private val seenUris = LinkedHashSet<String>()
    private var initWritten: String? = null
    private val keys = object : LinkedHashMap<String, ByteArray>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>) = size > MAX_KEYS
    }
    private var started = false

    /** The best variant of the master playlist [text] (highest bandwidth), or null when it lists none. */
    fun bestVariant(text: String, base: HttpUrl): HttpUrl? {
        val lines = text.lines().map { it.trim() }
        var best: HttpUrl? = null
        var bestBandwidth = -1L
        for ((i, line) in lines.withIndex()) {
            if (!line.startsWith("#EXT-X-STREAM-INF")) continue
            val target = lines.drop(i + 1).firstOrNull { it.isNotEmpty() && !it.startsWith("#") } ?: continue
            val bandwidth = attributes(line)["BANDWIDTH"]?.toLongOrNull() ?: 0L
            val resolved = base.resolve(target) ?: continue
            if (bandwidth > bestBandwidth) {
                bestBandwidth = bandwidth
                best = resolved
            }
        }
        return best
    }

    /** The playlist at [url], or null when it can't be fetched whole. */
    suspend fun fetchText(url: HttpUrl): String? = fetchBytes(url, MAX_PLAYLIST_BYTES)?.toString(Charsets.UTF_8)

    /** The media playlist for [body], read from [url]; a master playlist is resolved to its best variant first. */
    suspend fun resolveMaster(url: String, body: String): Resolved {
        var base = url.toHttpUrlOrNull() ?: return Resolved.Unsupported
        var text = body
        if ("#EXT-X-STREAM-INF" in text) {
            base = bestVariant(text, base) ?: return Resolved.Unsupported
            text = fetchText(base) ?: return Resolved.Lost
        }
        return Resolved.Media(base, parse(text, base))
    }

    sealed interface Resolved {
        class Media(val url: HttpUrl, val media: HlsSegments.Media) : Resolved
        data object Lost : Resolved
        data object Unsupported : Resolved
    }

    fun parse(text: String, base: HttpUrl): Media {
        var seq = 0L
        var seqTagged = false
        var target: Int? = null
        var end = false
        var key: Key? = null
        var map: InitMap? = null
        var expectUri = false
        var discontinuity = false
        var index = 0L
        val segs = ArrayList<Seg>()
        for (raw in text.lines()) {
            val line = raw.trim()
            when {
                line.isEmpty() -> {}
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> {
                    seq = line.substringAfter(':').trim().toLongOrNull() ?: 0L
                    seqTagged = true
                }
                line.startsWith("#EXT-X-TARGETDURATION:") -> target = line.substringAfter(':').trim().toIntOrNull()
                line.startsWith("#EXT-X-ENDLIST") -> end = true
                line.startsWith("#EXT-X-DISCONTINUITY") && !line.startsWith("#EXT-X-DISCONTINUITY-SEQUENCE") -> discontinuity = true
                line.startsWith("#EXT-X-KEY:") -> key = keyOf(attributes(line), base)
                line.startsWith("#EXT-X-MAP:") -> map = attributes(line)["URI"]?.let { base.resolve(it) }?.let { InitMap(it) }
                line.startsWith("#EXTINF:") -> expectUri = true
                line.startsWith("#") -> {}
                expectUri -> {
                    expectUri = false
                    base.resolve(line)?.let {
                        segs += Seg(seq + index, it, key, map, discontinuity)
                        discontinuity = false
                    }
                    index++
                }
            }
        }
        return Media(seqTagged, target, end, segs)
    }

    /** The segments of [media] not yet written, oldest first (a long first window or a restart is cut to the newest ones). */
    fun select(media: Media): List<Seg> {
        if (!media.seqTagged) {
            val fresh = media.segs.filter { it.uri.toString() !in seenUris }
            if (started) return fresh
            started = true
            fresh.dropLast(firstSegments).forEach(::rememberUri)
            return fresh.takeLast(firstSegments)
        }
        val first = media.segs.firstOrNull()?.seq ?: return emptyList()
        val next = nextSeq ?: return media.segs.takeLast(firstSegments)
        val last = media.segs.last().seq
        return when {
            last < next - 1 -> { // The server restarted its numbering (last == next - 1 is a playlist with nothing new).
                gaps++
                media.segs.takeLast(firstSegments)
            }
            first > next -> {
                gaps++
                media.segs.takeLast(firstSegments)
            }
            else -> media.segs.filter { it.seq >= next }
        }
    }

    /** Marks [seg] as dealt with (written or skipped) so no later playlist offers it again. */
    fun done(media: Media, seg: Seg) {
        if (media.seqTagged) nextSeq = seg.seq + 1 else rememberUri(seg)
    }

    private fun rememberUri(seg: Seg) {
        seenUris.add(seg.uri.toString())
        if (seenUris.size > MAX_SEEN_URIS) seenUris.remove(seenUris.first())
    }

    /** True when the segment was written whole; false when it was skipped. */
    suspend fun writeSegment(seg: Seg): Boolean {
        seg.map?.let { map ->
            if (map.uri.toString() != initWritten) {
                val init = fetchBytes(map.uri, MAX_INIT_BYTES) ?: return false
                write(init, 0, init.size)
                initWritten = map.uri.toString()
            }
        }
        val key = seg.key ?: return copySegment(seg.uri, null, seg.seq)
        if (key.ivInvalid) return false
        return copySegment(seg.uri, key, seg.seq)
    }

    private suspend fun copySegment(url: HttpUrl, key: Key?, seq: Long): Boolean {
        repeat(SEGMENT_TRIES) { attempt ->
            var started = false
            try {
                val cipher = key?.let { cipherFor(it, seq) ?: return false }
                http.fetch(newRequest(url)) { resp ->
                    if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}") // not UI text
                    val source = resp.body.source()
                    val buf = ByteArray(COPY_BUFFER)
                    while (true) {
                        val n = source.read(buf)
                        if (n < 0) break
                        started = true
                        if (cipher == null) {
                            write(buf, 0, n)
                        } else {
                            cipher.update(buf, 0, n)?.let { write(it, 0, it.size) }
                        }
                    }
                    if (cipher != null) cipher.doFinal().let { write(it, 0, it.size) }
                }
                return true
            } catch (e: java.security.GeneralSecurityException) {
                key?.uri?.let { keys.remove(it.toString()) }
                return false
            } catch (e: IOException) {
                if (started) return false // Part of it is already written; a retry would repeat it.
                if (attempt + 1 < SEGMENT_TRIES) retryDelay(SEGMENT_RETRY_MS)
            }
        }
        return false
    }

    /** A decrypting cipher for the segment, or null when its key can't be had. */
    private suspend fun cipherFor(key: Key, seq: Long): Cipher? {
        val keyBytes = keyFor(key.uri!!) ?: return null
        return Cipher.getInstance("AES/CBC/PKCS5Padding").apply {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), IvParameterSpec(key.iv ?: sequenceIv(seq)))
        }
    }

    private suspend fun keyFor(uri: HttpUrl): ByteArray? {
        keys[uri.toString()]?.let { return it }
        val bytes = fetchBytes(uri, MAX_KEY_BYTES)?.takeIf { it.size == KEY_BYTES } ?: return null
        keys[uri.toString()] = bytes
        return bytes
    }

    /** The whole body, or null when it can't be fetched or is longer than [limit] (never a truncated body). */
    private suspend fun fetchBytes(url: HttpUrl, limit: Long): ByteArray? = try {
        http.fetch(newRequest(url)) { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}") // not UI text
            val source = resp.body.source()
            if (source.request(limit + 1)) throw IOException("Too large") // not UI text
            source.buffer.readByteArray()
        }
    } catch (e: IOException) {
        null
    }

    private fun keyOf(attrs: Map<String, String>, base: HttpUrl): Key? {
        val method = attrs["METHOD"] ?: return null
        if (method == "NONE") return null
        val rawIv = attrs["IV"]
        val iv = rawIv?.let(::parseIv)
        return Key(method, attrs["URI"]?.let { base.resolve(it) }, iv, ivInvalid = rawIv != null && iv == null)
    }

    private fun parseIv(value: String): ByteArray? {
        val hex = value.removePrefix("0x").removePrefix("0X")
        if (hex.isEmpty() || hex.length > 2 * KEY_BYTES || !hex.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) return null
        val padded = hex.padStart(2 * KEY_BYTES, '0')
        return ByteArray(KEY_BYTES) { padded.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }

    private fun sequenceIv(seq: Long): ByteArray {
        val iv = ByteArray(KEY_BYTES)
        for (i in 0 until Long.SIZE_BYTES) iv[KEY_BYTES - 1 - i] = (seq ushr (8 * i)).toByte()
        return iv
    }

    private fun attributes(line: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        ATTRIBUTE.findAll(line.substringAfter(':', "")).forEach {
            result.putIfAbsent(it.groupValues[1], it.groupValues[2].trim().removeSurrounding("\""))
        }
        return result
    }

    companion object {
        private val ATTRIBUTE = Regex("""([A-Z0-9-]+)=("[^"]*"|[^,]*)""")
        private const val KEY_BYTES = 16
        private const val COPY_BUFFER = 32 * 1024
        private const val MAX_PLAYLIST_BYTES = 2L * 1024 * 1024
        private const val MAX_KEY_BYTES = 64L
        private const val MAX_INIT_BYTES = 4L * 1024 * 1024
        private const val MAX_KEYS = 8
        const val DEFAULT_FIRST_SEGMENTS = 10
        private const val MAX_SEEN_URIS = 2_000
        private const val SEGMENT_TRIES = 2
        private const val SEGMENT_RETRY_MS = 500L
    }
}
