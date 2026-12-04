package io.github.loopholetv.sync

/**
 * What a synced mark is about: a favourite channel, a film on My list or a show on My list.
 * Stored by name in the database and sent by name to other TVs: never rename a constant.
 */
enum class SyncKind { FAVOURITE, MY_FILM, MY_SHOW }
