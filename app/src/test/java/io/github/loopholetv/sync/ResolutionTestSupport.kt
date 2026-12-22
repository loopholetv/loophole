package io.github.loopholetv.sync

import io.github.loopholetv.data.db.PlaylistEntity
import io.github.loopholetv.data.db.PlaylistType
import io.github.loopholetv.data.db.SyncMarkEntity

/** An Xtream playlist; each [user] gives it a tag of its own. */
internal fun xtreamPlaylist(id: Long, user: String = "u$id", enabled: Boolean = true, server: String = "http://xt.test") = PlaylistEntity(
    id = id, name = "P$id", type = PlaylistType.XTREAM, url = null, xtreamServer = server, xtreamUser = user,
    xtreamPass = "p", epgUrlsFromSource = "", manualEpgUrl = null, lastRefreshedAt = null, lastError = null,
    enabled = enabled,
)

/** A local file playlist: it has no tag. */
internal fun filePlaylist(id: Long) = PlaylistEntity(
    id = id, name = "F$id", type = PlaylistType.M3U_FILE, url = "file:///x/$id.m3u", xtreamServer = null, xtreamUser = null,
    xtreamPass = null, epgUrlsFromSource = "", manualEpgUrl = null, lastRefreshedAt = null, lastError = null,
)

internal fun tagOf(p: PlaylistEntity): String = syncTag(p)!!

internal fun stampAt(ms: Long): Long = ms shl 16

internal fun mark(
    kind: SyncKind = SyncKind.FAVOURITE,
    tag: String,
    key: String,
    present: Boolean = true,
    name: String? = null,
    group: String? = null,
    guide: String? = null,
    year: Int? = null,
    stampMs: Long = 1_699_000_000_000L,
    node: String = "tv-b",
) = SyncMarkEntity(
    kind = kind, profileId = "main", tag = tag, itemKey = key, present = present, stamp = stampAt(stampMs), stampNode = node,
    name = name, group = group, guideId = guide, year = year,
)
