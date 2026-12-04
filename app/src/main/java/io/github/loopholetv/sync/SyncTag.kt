package io.github.loopholetv.sync

import io.github.loopholetv.data.db.PlaylistEntity
import io.github.loopholetv.data.db.PlaylistType
import java.security.MessageDigest
import java.util.Locale

/**
 * A short identifier for a playlist that is the same on every TV holding the same source, and reveals nothing
 * of it: the first 16 hex characters of a SHA-256 over a canonical form of its identity. Null for a local file
 * and for a playlist without a stable identity, which never take part in sync.
 *
 * Identity: Xtream is the lower-cased server host and port plus the user; an M3U link without its fragment; a
 * MAC portal is the lower-cased host and port plus the MAC. Nothing else (name, password, session) counts, so
 * two copies of one setup give one tag.
 */
fun syncTag(p: PlaylistEntity): String? {
    val identity = when (p.type) {
        PlaylistType.XTREAM -> {
            val server = hostPort(p.xtreamServer)
            val user = p.xtreamUser?.trim()?.takeIf { it.isNotEmpty() }
            if (server == null || user == null) null else "xtream|$server|$user"
        }
        PlaylistType.M3U -> p.url?.trim()?.substringBefore('#')?.takeIf { it.isNotEmpty() }?.let { "m3u|$it" }
        PlaylistType.STALKER -> {
            val server = hostPort(p.url)
            val mac = p.mac?.trim()?.uppercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
            if (server == null || mac == null) null else "portal|$server|$mac"
        }
        PlaylistType.M3U_FILE -> null
    } ?: return null
    val digest = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8))
    return digest.take(TAG_BYTES).joinToString("") { "%02x".format(it) }
}

private const val TAG_BYTES = 8

/** `host:port`, lower-cased, with the scheme's default port when none is written; null when there is no host. */
private fun hostPort(address: String?): String? {
    val raw = address?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val schemeEnd = raw.indexOf("://")
    val https = schemeEnd >= 0 && raw.substring(0, schemeEnd).equals("https", ignoreCase = true)
    val rest = if (schemeEnd >= 0) raw.substring(schemeEnd + 3) else raw
    val authority = rest.substringBefore('/').substringBefore('?').substringBefore('#').substringAfterLast('@')
    val portAt = authority.lastIndexOf(':').takeIf { it > authority.lastIndexOf(']') }
    val host = (if (portAt != null) authority.substring(0, portAt) else authority).lowercase(Locale.ROOT)
    if (host.isEmpty()) return null
    val port = portAt?.let { authority.substring(it + 1) }?.takeIf { it.isNotEmpty() } ?: if (https) "443" else "80"
    return "$host:$port"
}
