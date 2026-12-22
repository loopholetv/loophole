package io.github.loopholetv.data.db

import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.execSQL

/** v1 → v2: adds the EPG tables (`programmes`, `epg_status`, `epg_pending`). SQL matches Room's schema 2 export. */
val MIGRATION_1_2: Migration = SqlMigration(
    1,
    2,
    """CREATE TABLE IF NOT EXISTS `programmes` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
       `epgChannelId` TEXT NOT NULL, `start` INTEGER NOT NULL, `stop` INTEGER NOT NULL, `title` TEXT NOT NULL,
       `subTitle` TEXT, `description` TEXT, `category` TEXT, `generation` INTEGER NOT NULL)""",
    "CREATE INDEX IF NOT EXISTS `index_programmes_epgChannelId_start` ON `programmes` (`epgChannelId`, `start`)",
    """CREATE TABLE IF NOT EXISTS `epg_status` (`playlistId` INTEGER NOT NULL, `updatedAt` INTEGER,
       `matchedChannels` INTEGER NOT NULL, `ok` INTEGER NOT NULL, `message` TEXT, PRIMARY KEY(`playlistId`),
       FOREIGN KEY(`playlistId`) REFERENCES `playlists`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )""",
    "CREATE TABLE IF NOT EXISTS `epg_pending` (`generation` INTEGER NOT NULL, PRIMARY KEY(`generation`))",
)

/**
 * v2 → v3: adds `favourites` and `history` (keyed by playlistId + channel key) and the
 * `channels.epgChannelId` and `programmes(stop, title, epgChannelId, generation)` indices used by
 * programme search. SQL matches Room's schema 3 export.
 */
val MIGRATION_2_3: Migration = SqlMigration(
    2,
    3,
    """CREATE TABLE IF NOT EXISTS `favourites` (`playlistId` INTEGER NOT NULL, `channelKey` TEXT NOT NULL,
       `position` INTEGER NOT NULL, `addedAt` INTEGER NOT NULL, PRIMARY KEY(`playlistId`, `channelKey`),
       FOREIGN KEY(`playlistId`) REFERENCES `playlists`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )""",
    "CREATE INDEX IF NOT EXISTS `index_favourites_position` ON `favourites` (`position`)",
    """CREATE TABLE IF NOT EXISTS `history` (`playlistId` INTEGER NOT NULL, `channelKey` TEXT NOT NULL,
       `watchedAt` INTEGER NOT NULL, PRIMARY KEY(`playlistId`, `channelKey`),
       FOREIGN KEY(`playlistId`) REFERENCES `playlists`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )""",
    "CREATE INDEX IF NOT EXISTS `index_history_watchedAt` ON `history` (`watchedAt`)",
    "CREATE INDEX IF NOT EXISTS `index_channels_epgChannelId` ON `channels` (`epgChannelId`)",
    """CREATE INDEX IF NOT EXISTS `index_programmes_stop_title_epgChannelId_generation`
       ON `programmes` (`stop`, `title`, `epgChannelId`, `generation`)""",
)

/**
 * v3 → v4: playlist options and MAC portal columns; derived channel columns (seeded from the
 * existing number and guide id, so nothing moves); `channel_prefs`, `group_prefs`, `epg_sources`
 * and `epg_channels`. The old extra EPG link becomes the playlist's first EPG source. SQL matches
 * Room's schema 4 export.
 */
val MIGRATION_3_4: Migration = SqlMigration(
    3,
    4,
    "ALTER TABLE `playlists` ADD COLUMN `enabled` INTEGER NOT NULL DEFAULT 1",
    "ALTER TABLE `playlists` ADD COLUMN `userAgent` TEXT",
    "ALTER TABLE `playlists` ADD COLUMN `updateHours` INTEGER",
    "ALTER TABLE `playlists` ADD COLUMN `updateOnStart` INTEGER",
    "ALTER TABLE `playlists` ADD COLUMN `useSourceEpg` INTEGER NOT NULL DEFAULT 1",
    "ALTER TABLE `playlists` ADD COLUMN `rekeyPending` INTEGER NOT NULL DEFAULT 0",
    "ALTER TABLE `playlists` ADD COLUMN `mac` TEXT",
    "ALTER TABLE `playlists` ADD COLUMN `portalEndpoint` TEXT",
    "ALTER TABLE `playlists` ADD COLUMN `portalToken` TEXT",
    "ALTER TABLE `playlists` ADD COLUMN `portalLogin` TEXT",
    "ALTER TABLE `playlists` ADD COLUMN `portalPassword` TEXT",
    "ALTER TABLE `playlists` ADD COLUMN `portalSerial` TEXT",
    "ALTER TABLE `playlists` ADD COLUMN `portalDeviceId` TEXT",
    "ALTER TABLE `playlists` ADD COLUMN `portalDeviceId2` TEXT",
    "ALTER TABLE `playlists` ADD COLUMN `portalSignature` TEXT",
    "ALTER TABLE `channels` ADD COLUMN `visible` INTEGER NOT NULL DEFAULT 1",
    "ALTER TABLE `channels` ADD COLUMN `guideNumber` INTEGER NOT NULL DEFAULT 0",
    "ALTER TABLE `channels` ADD COLUMN `groupRank` INTEGER NOT NULL DEFAULT 0",
    "ALTER TABLE `channels` ADD COLUMN `customName` TEXT",
    "ALTER TABLE `channels` ADD COLUMN `customLogo` TEXT",
    "ALTER TABLE `channels` ADD COLUMN `guideEpgId` TEXT",
    "ALTER TABLE `channels` ADD COLUMN `epgShiftMinutes` INTEGER NOT NULL DEFAULT 0",
    "ALTER TABLE `channels` ADD COLUMN `needsLink` INTEGER NOT NULL DEFAULT 0",
    "UPDATE `channels` SET `guideNumber` = `number`, `groupRank` = `number`, `guideEpgId` = `epgChannelId`",
    "DROP INDEX IF EXISTS `index_channels_number`",
    "CREATE INDEX IF NOT EXISTS `index_channels_playlistId_number` ON `channels` (`playlistId`, `number`)",
    "DROP INDEX IF EXISTS `index_channels_epgChannelId`",
    """CREATE INDEX IF NOT EXISTS `index_channels_playlistId_groupTitle_groupRank`
       ON `channels` (`playlistId`, `groupTitle`, `groupRank`)""",
    "CREATE INDEX IF NOT EXISTS `index_channels_visible_guideNumber` ON `channels` (`visible`, `guideNumber`)",
    "CREATE INDEX IF NOT EXISTS `index_channels_guideEpgId` ON `channels` (`guideEpgId`)",
    """CREATE TABLE IF NOT EXISTS `channel_prefs` (`playlistId` INTEGER NOT NULL, `channelKey` TEXT NOT NULL,
       `hidden` INTEGER NOT NULL, `customName` TEXT, `customLogo` TEXT, `epgOverride` TEXT,
       `epgShiftMinutes` INTEGER NOT NULL, `position` INTEGER, PRIMARY KEY(`playlistId`, `channelKey`),
       FOREIGN KEY(`playlistId`) REFERENCES `playlists`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )""",
    """CREATE TABLE IF NOT EXISTS `group_prefs` (`playlistId` INTEGER NOT NULL, `groupTitle` TEXT NOT NULL,
       `hidden` INTEGER NOT NULL, `customName` TEXT, `position` INTEGER, `sortMode` TEXT NOT NULL,
       PRIMARY KEY(`playlistId`, `groupTitle`),
       FOREIGN KEY(`playlistId`) REFERENCES `playlists`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )""",
    """CREATE TABLE IF NOT EXISTS `epg_sources` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
       `playlistId` INTEGER NOT NULL, `url` TEXT NOT NULL, `position` INTEGER NOT NULL,
       FOREIGN KEY(`playlistId`) REFERENCES `playlists`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )""",
    "CREATE INDEX IF NOT EXISTS `index_epg_sources_playlistId_position` ON `epg_sources` (`playlistId`, `position`)",
    """CREATE TABLE IF NOT EXISTS `epg_channels` (`playlistId` INTEGER NOT NULL, `epgId` TEXT NOT NULL,
       `displayName` TEXT NOT NULL, PRIMARY KEY(`playlistId`, `epgId`),
       FOREIGN KEY(`playlistId`) REFERENCES `playlists`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )""",
    """INSERT INTO `epg_sources` (`playlistId`, `url`, `position`)
       SELECT `id`, TRIM(`manualEpgUrl`), 0 FROM `playlists`
       WHERE `manualEpgUrl` IS NOT NULL AND TRIM(`manualEpgUrl`) <> ''""",
    "UPDATE `playlists` SET `manualEpgUrl` = NULL",
)

/**
 * v4 → v5: per-channel playback overrides on `channel_prefs` (video and audio decoder, external
 * player, aspect), all nullable so existing rows keep following the settings. SQL matches Room's
 * schema 5 export.
 */
val MIGRATION_4_5: Migration = SqlMigration(
    4,
    5,
    "ALTER TABLE `channel_prefs` ADD COLUMN `videoDecoder` TEXT",
    "ALTER TABLE `channel_prefs` ADD COLUMN `audioDecoder` TEXT",
    "ALTER TABLE `channel_prefs` ADD COLUMN `externalPlayer` TEXT",
    "ALTER TABLE `channel_prefs` ADD COLUMN `aspectMode` TEXT",
)

/**
 * v5 → v6: the provider's archive time zone and stream format on `playlists`, and a per-channel
 * archive time correction. SQL matches Room's schema 6 export.
 */
val MIGRATION_5_6: Migration = SqlMigration(
    5,
    6,
    "ALTER TABLE `playlists` ADD COLUMN `xtreamTimeZone` TEXT",
    "ALTER TABLE `playlists` ADD COLUMN `xtreamArchiveExt` TEXT",
    "ALTER TABLE `channels` ADD COLUMN `catchupCorrectionMinutes` INTEGER NOT NULL DEFAULT 0",
)

/**
 * v6 → v7: on-demand tables `vod_films`, `vod_episodes`, `vod_shows` and `vod_progress`. Progress
 * has no foreign key so it survives a refresh that drops the item. SQL matches Room's schema 7 export.
 */
val MIGRATION_6_7: Migration = SqlMigration(
    6,
    7,
    """CREATE TABLE IF NOT EXISTS `vod_films` (`playlistId` INTEGER NOT NULL, `key` TEXT NOT NULL,
       `name` TEXT NOT NULL, `category` TEXT NOT NULL, `logo` TEXT, `streamUrl` TEXT NOT NULL, `userAgent` TEXT,
       `referrer` TEXT, `tvgId` TEXT, `position` INTEGER NOT NULL, `firstSeenAt` INTEGER NOT NULL,
       PRIMARY KEY(`playlistId`, `key`),
       FOREIGN KEY(`playlistId`) REFERENCES `playlists`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )""",
    "CREATE INDEX IF NOT EXISTS `index_vod_films_playlistId_category_position` ON `vod_films` (`playlistId`, `category`, `position`)",
    "CREATE INDEX IF NOT EXISTS `index_vod_films_category_playlistId_position` ON `vod_films` (`category`, `playlistId`, `position`)",
    "CREATE INDEX IF NOT EXISTS `index_vod_films_firstSeenAt` ON `vod_films` (`firstSeenAt`)",
    """CREATE TABLE IF NOT EXISTS `vod_episodes` (`playlistId` INTEGER NOT NULL, `key` TEXT NOT NULL,
       `showKey` TEXT NOT NULL, `groupTitle` TEXT NOT NULL, `name` TEXT NOT NULL, `season` INTEGER, `episode` INTEGER,
       `logo` TEXT, `streamUrl` TEXT NOT NULL, `userAgent` TEXT, `referrer` TEXT, `tvgId` TEXT,
       `position` INTEGER NOT NULL, `firstSeenAt` INTEGER NOT NULL, PRIMARY KEY(`playlistId`, `key`),
       FOREIGN KEY(`playlistId`) REFERENCES `playlists`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )""",
    "CREATE INDEX IF NOT EXISTS `index_vod_episodes_playlistId_showKey` ON `vod_episodes` (`playlistId`, `showKey`)",
    "CREATE INDEX IF NOT EXISTS `index_vod_episodes_firstSeenAt` ON `vod_episodes` (`firstSeenAt`)",
    """CREATE TABLE IF NOT EXISTS `vod_shows` (`playlistId` INTEGER NOT NULL, `key` TEXT NOT NULL,
       `name` TEXT NOT NULL, `groupTitle` TEXT NOT NULL, `category` TEXT, `logo` TEXT, `firstSeenAt` INTEGER NOT NULL,
       `position` INTEGER NOT NULL, PRIMARY KEY(`playlistId`, `key`),
       FOREIGN KEY(`playlistId`) REFERENCES `playlists`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )""",
    "CREATE INDEX IF NOT EXISTS `index_vod_shows_category_name` ON `vod_shows` (`category`, `name`)",
    "CREATE INDEX IF NOT EXISTS `index_vod_shows_name` ON `vod_shows` (`name`)",
    """CREATE TABLE IF NOT EXISTS `vod_progress` (`kind` TEXT NOT NULL, `playlistId` INTEGER NOT NULL,
       `key` TEXT NOT NULL, `positionMs` INTEGER NOT NULL, `durationMs` INTEGER, `watched` INTEGER NOT NULL,
       `lastWatchedAt` INTEGER NOT NULL, PRIMARY KEY(`kind`, `playlistId`, `key`))""",
    "CREATE INDEX IF NOT EXISTS `index_vod_progress_lastWatchedAt` ON `vod_progress` (`lastWatchedAt`)",
)

/** My list and the Continue watching dismissals. Neither has a foreign key, so both survive a refresh. SQL matches Room's schema 8 export. */
val MIGRATION_7_8: Migration = SqlMigration(
    7,
    8,
    """CREATE TABLE IF NOT EXISTS `vod_my_list` (`kind` TEXT NOT NULL, `playlistId` INTEGER NOT NULL,
       `key` TEXT NOT NULL, `addedAt` INTEGER NOT NULL, PRIMARY KEY(`kind`, `playlistId`, `key`))""",
    "CREATE INDEX IF NOT EXISTS `index_vod_my_list_addedAt` ON `vod_my_list` (`addedAt`)",
    """CREATE TABLE IF NOT EXISTS `vod_continue_dismissed` (`kind` TEXT NOT NULL, `playlistId` INTEGER NOT NULL,
       `key` TEXT NOT NULL, `dismissedAt` INTEGER NOT NULL, PRIMARY KEY(`kind`, `playlistId`, `key`))""",
)

/**
 * v8 → v9: reminders, series rules and recordings (no foreign keys, so finished recordings outlive a
 * playlist), plus the guide's episode marker and the per-playlist connection limits. SQL matches
 * Room's schema 9 export.
 */
val MIGRATION_8_9: Migration = SqlMigration(
    8,
    9,
    "CREATE TABLE IF NOT EXISTS `reminders` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `playlistId` INTEGER NOT NULL, `channelKey` TEXT NOT NULL, `channelName` TEXT NOT NULL, `epgChannelId` TEXT, `title` TEXT NOT NULL, `subTitle` TEXT, `episodeKey` TEXT, `start` INTEGER NOT NULL, `stop` INTEGER NOT NULL, `seriesId` INTEGER, `notifiedAt` INTEGER)",
    "CREATE UNIQUE INDEX IF NOT EXISTS `index_reminders_playlistId_channelKey_start` ON `reminders` (`playlistId`, `channelKey`, `start`)",
    "CREATE INDEX IF NOT EXISTS `index_reminders_start` ON `reminders` (`start`)",
    "CREATE TABLE IF NOT EXISTS `series_rules` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `kind` TEXT NOT NULL, `playlistId` INTEGER NOT NULL, `channelKey` TEXT NOT NULL, `channelName` TEXT NOT NULL, `epgChannelId` TEXT, `title` TEXT NOT NULL, `keepLast` INTEGER, `padBeforeMin` INTEGER NOT NULL, `padAfterMin` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL)",
    "CREATE UNIQUE INDEX IF NOT EXISTS `index_series_rules_kind_playlistId_channelKey_title` ON `series_rules` (`kind`, `playlistId`, `channelKey`, `title`)",
    "CREATE TABLE IF NOT EXISTS `recordings` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `playlistId` INTEGER NOT NULL, `channelKey` TEXT NOT NULL, `channelName` TEXT NOT NULL, `epgChannelId` TEXT, `title` TEXT NOT NULL, `subTitle` TEXT, `episodeKey` TEXT, `description` TEXT, `start` INTEGER NOT NULL, `stop` INTEGER NOT NULL, `padBeforeMin` INTEGER NOT NULL, `padAfterMin` INTEGER NOT NULL, `seriesId` INTEGER, `sourcePlaylistId` INTEGER, `sourceChannelKey` TEXT, `state` TEXT NOT NULL, `reason` TEXT NOT NULL, `fileName` TEXT, `storageId` TEXT, `bytes` INTEGER NOT NULL, `startedAt` INTEGER, `endedAt` INTEGER, `positionMs` INTEGER NOT NULL, `gaps` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `archiveFrom` INTEGER, `archiveUntil` INTEGER)",
    "CREATE UNIQUE INDEX IF NOT EXISTS `index_recordings_playlistId_channelKey_start` ON `recordings` (`playlistId`, `channelKey`, `start`)",
    "CREATE INDEX IF NOT EXISTS `index_recordings_state` ON `recordings` (`state`)",
    "CREATE INDEX IF NOT EXISTS `index_recordings_start` ON `recordings` (`start`)",
    "CREATE INDEX IF NOT EXISTS `index_recordings_seriesId` ON `recordings` (`seriesId`)",
    "ALTER TABLE `programmes` ADD COLUMN `episodeKey` TEXT",
    "ALTER TABLE `playlists` ADD COLUMN `connectionsAllowed` INTEGER",
    "ALTER TABLE `playlists` ADD COLUMN `accountMaxConnections` INTEGER",
)

/** v9 → v10: the Xtream stream format and the account's status and expiry. SQL matches Room's schema 10 export. */
val MIGRATION_9_10: Migration = SqlMigration(
    9,
    10,
    "ALTER TABLE `playlists` ADD COLUMN `xtreamFormat` TEXT",
    "ALTER TABLE `playlists` ADD COLUMN `accountStatus` TEXT",
    "ALTER TABLE `playlists` ADD COLUMN `accountExpiresAt` INTEGER",
)

/** v10 → v11: TMDB details and the matches linking them to films and shows. SQL matches Room's schema 11 export. */
val MIGRATION_10_11: Migration = SqlMigration(
    10,
    11,
    "CREATE TABLE IF NOT EXISTS `tmdb_titles` (`tmdbKind` TEXT NOT NULL, `tmdbId` INTEGER NOT NULL, `title` TEXT NOT NULL, `originalTitle` TEXT, `year` INTEGER, `overview` TEXT, `posterPath` TEXT, `backdropPath` TEXT, `rating` REAL, `voteCount` INTEGER, `runtimeMinutes` INTEGER, `seasonCount` INTEGER, `cast` TEXT, `language` TEXT NOT NULL, `fetchedAt` INTEGER NOT NULL, PRIMARY KEY(`tmdbKind`, `tmdbId`))",
    "CREATE INDEX IF NOT EXISTS `index_tmdb_titles_tmdbKind_title` ON `tmdb_titles` (`tmdbKind`, `title`)",
    "CREATE TABLE IF NOT EXISTS `tmdb_title_genres` (`tmdbKind` TEXT NOT NULL, `tmdbId` INTEGER NOT NULL, `genreId` INTEGER NOT NULL, PRIMARY KEY(`tmdbKind`, `tmdbId`, `genreId`))",
    "CREATE INDEX IF NOT EXISTS `index_tmdb_title_genres_genreId` ON `tmdb_title_genres` (`genreId`)",
    "CREATE TABLE IF NOT EXISTS `tmdb_genres` (`tmdbKind` TEXT NOT NULL, `genreId` INTEGER NOT NULL, `name` TEXT NOT NULL, `language` TEXT NOT NULL, PRIMARY KEY(`tmdbKind`, `genreId`))",
    "CREATE TABLE IF NOT EXISTS `tmdb_episodes` (`tvId` INTEGER NOT NULL, `season` INTEGER NOT NULL, `episode` INTEGER NOT NULL, `title` TEXT, `overview` TEXT, PRIMARY KEY(`tvId`, `season`, `episode`))",
    "CREATE TABLE IF NOT EXISTS `vod_matches` (`playlistId` INTEGER NOT NULL, `kind` TEXT NOT NULL, `key` TEXT NOT NULL, `fingerprint` TEXT NOT NULL, `state` TEXT NOT NULL, `tmdbKind` TEXT, `tmdbId` INTEGER, `badge` TEXT, `sourceName` TEXT NOT NULL, `sourceTvgId` TEXT, `lookedUpAt` INTEGER NOT NULL, `lastSeenAt` INTEGER NOT NULL, PRIMARY KEY(`playlistId`, `kind`, `key`))",
    "CREATE INDEX IF NOT EXISTS `index_vod_matches_fingerprint` ON `vod_matches` (`fingerprint`)",
    "CREATE INDEX IF NOT EXISTS `index_vod_matches_tmdbKind_tmdbId` ON `vod_matches` (`tmdbKind`, `tmdbId`)",
)

/**
 * v11 → v12: Xtream films and series — the playlist's Films and series switch and update error, the
 * provider's columns on films, episodes and shows, and the provider's film details. SQL matches Room's
 * schema 12 export.
 */
val MIGRATION_11_12: Migration = SqlMigration(
    11,
    12,
    "ALTER TABLE `playlists` ADD COLUMN `xtreamVod` INTEGER NOT NULL DEFAULT 1",
    "ALTER TABLE `playlists` ADD COLUMN `vodError` TEXT",
    "ALTER TABLE `playlists` ADD COLUMN `vodUpdatedAt` INTEGER",
    "ALTER TABLE `vod_films` ADD COLUMN `container` TEXT",
    "ALTER TABLE `vod_films` ADD COLUMN `providerYear` INTEGER",
    "ALTER TABLE `vod_films` ADD COLUMN `providerRating` REAL",
    "ALTER TABLE `vod_episodes` ADD COLUMN `container` TEXT",
    "ALTER TABLE `vod_shows` ADD COLUMN `source` TEXT NOT NULL DEFAULT 'M3U'",
    "ALTER TABLE `vod_shows` ADD COLUMN `tvgId` TEXT",
    "ALTER TABLE `vod_shows` ADD COLUMN `lastModified` TEXT",
    "ALTER TABLE `vod_shows` ADD COLUMN `episodesFetchedAt` INTEGER",
    "ALTER TABLE `vod_shows` ADD COLUMN `plot` TEXT",
    "ALTER TABLE `vod_shows` ADD COLUMN `cast` TEXT",
    "ALTER TABLE `vod_shows` ADD COLUMN `genre` TEXT",
    "ALTER TABLE `vod_shows` ADD COLUMN `rating` REAL",
    "ALTER TABLE `vod_shows` ADD COLUMN `year` INTEGER",
    "ALTER TABLE `vod_shows` ADD COLUMN `backdrop` TEXT",
    "CREATE TABLE IF NOT EXISTS `vod_provider_details` (`playlistId` INTEGER NOT NULL, `key` TEXT NOT NULL, `plot` TEXT, `cast` TEXT, `genre` TEXT, `rating` REAL, `year` INTEGER, `runtimeMinutes` INTEGER, `backdrop` TEXT, `fetchedAt` INTEGER NOT NULL, PRIMARY KEY(`playlistId`, `key`))",
)

/**
 * v12 → v13: the lock flag on channel and group edits, per-show edits (`show_prefs`) and the single
 * `lock_state` row. SQL matches Room's schema 13 export.
 */
val MIGRATION_12_13: Migration = SqlMigration(
    12,
    13,
    "ALTER TABLE `channel_prefs` ADD COLUMN `locked` INTEGER NOT NULL DEFAULT 0",
    "ALTER TABLE `group_prefs` ADD COLUMN `locked` INTEGER NOT NULL DEFAULT 0",
    "CREATE TABLE IF NOT EXISTS `show_prefs` (`playlistId` INTEGER NOT NULL, `showKey` TEXT NOT NULL, `locked` INTEGER NOT NULL, PRIMARY KEY(`playlistId`, `showKey`), FOREIGN KEY(`playlistId`) REFERENCES `playlists`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
    "CREATE TABLE IF NOT EXISTS `lock_state` (`id` INTEGER NOT NULL, `unlocked` INTEGER NOT NULL, PRIMARY KEY(`id`))",
    "INSERT INTO `lock_state` (`id`, `unlocked`) VALUES (1, 0)",
)

/**
 * v13 → v14: `sync_marks`, whether each synced item is present or removed, with the stamp of the change.
 * SQL matches Room's schema 14 export.
 */
val MIGRATION_13_14: Migration = SqlMigration(
    13,
    14,
    "CREATE TABLE IF NOT EXISTS `sync_marks` (`kind` TEXT NOT NULL, `tag` TEXT NOT NULL, `itemKey` TEXT NOT NULL, `present` INTEGER NOT NULL, `stamp` INTEGER NOT NULL, `stampNode` TEXT NOT NULL, `name` TEXT, `group` TEXT, `guideId` TEXT, `year` INTEGER, `seq` INTEGER NOT NULL, `unresolved` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`kind`, `tag`, `itemKey`))",
    "CREATE INDEX IF NOT EXISTS `index_sync_marks_stamp` ON `sync_marks` (`stamp`)",
    "CREATE INDEX IF NOT EXISTS `index_sync_marks_seq` ON `sync_marks` (`seq`)",
)

/** The original profile's row: no name yet, no colour, not Kids, stamp 0 so any real edit wins. */
internal const val PROFILES_MAIN_INSERT =
    "INSERT OR IGNORE INTO `profiles` (`id`, `name`, `colour`, `kids`, `deleted`, `stamp`, `stampNode`, `createdAt`, `mergedInto`) " +
        "VALUES ('main', NULL, 0, 0, 0, 0, '-', 0, NULL)"

/**
 * v14 → v15: the `profiles` table and its original row, and a profile in the key of the watching state
 * (favourites, history, watch progress, My list, Continue watching dismissals) and in the key of the sync marks,
 * every existing row going to `main`. Each table is rebuilt (SQLite 3.9 has no column drop or key change). SQL matches Room's schema 15
 * export.
 */
val MIGRATION_14_15: Migration = SqlMigration(
    14,
    15,
    "CREATE TABLE IF NOT EXISTS `profiles` (`id` TEXT NOT NULL, `name` TEXT, `colour` INTEGER NOT NULL, `kids` INTEGER NOT NULL, `deleted` INTEGER NOT NULL, `stamp` INTEGER NOT NULL, `stampNode` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `mergedInto` TEXT, PRIMARY KEY(`id`))",
    PROFILES_MAIN_INSERT,
    "CREATE TABLE `favourites_new` (`playlistId` INTEGER NOT NULL, `channelKey` TEXT NOT NULL, `profileId` TEXT NOT NULL, `position` INTEGER NOT NULL, `addedAt` INTEGER NOT NULL, PRIMARY KEY(`playlistId`, `channelKey`, `profileId`), FOREIGN KEY(`playlistId`) REFERENCES `playlists`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
    "INSERT INTO `favourites_new` (`playlistId`, `channelKey`, `profileId`, `position`, `addedAt`) SELECT `playlistId`, `channelKey`, 'main', `position`, `addedAt` FROM `favourites`",
    "DROP TABLE `favourites`",
    "ALTER TABLE `favourites_new` RENAME TO `favourites`",
    "CREATE INDEX IF NOT EXISTS `index_favourites_profileId_position` ON `favourites` (`profileId`, `position`)",
    "CREATE TABLE `history_new` (`playlistId` INTEGER NOT NULL, `channelKey` TEXT NOT NULL, `profileId` TEXT NOT NULL, `watchedAt` INTEGER NOT NULL, PRIMARY KEY(`playlistId`, `channelKey`, `profileId`), FOREIGN KEY(`playlistId`) REFERENCES `playlists`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
    "INSERT INTO `history_new` (`playlistId`, `channelKey`, `profileId`, `watchedAt`) SELECT `playlistId`, `channelKey`, 'main', `watchedAt` FROM `history`",
    "DROP TABLE `history`",
    "ALTER TABLE `history_new` RENAME TO `history`",
    "CREATE INDEX IF NOT EXISTS `index_history_profileId_watchedAt` ON `history` (`profileId`, `watchedAt`)",
    "CREATE TABLE `vod_progress_new` (`profileId` TEXT NOT NULL, `kind` TEXT NOT NULL, `playlistId` INTEGER NOT NULL, `key` TEXT NOT NULL, `positionMs` INTEGER NOT NULL, `durationMs` INTEGER, `watched` INTEGER NOT NULL, `lastWatchedAt` INTEGER NOT NULL, PRIMARY KEY(`profileId`, `kind`, `playlistId`, `key`))",
    "INSERT INTO `vod_progress_new` (`profileId`, `kind`, `playlistId`, `key`, `positionMs`, `durationMs`, `watched`, `lastWatchedAt`) SELECT 'main', `kind`, `playlistId`, `key`, `positionMs`, `durationMs`, `watched`, `lastWatchedAt` FROM `vod_progress`",
    "DROP TABLE `vod_progress`",
    "ALTER TABLE `vod_progress_new` RENAME TO `vod_progress`",
    "CREATE INDEX IF NOT EXISTS `index_vod_progress_profileId_lastWatchedAt` ON `vod_progress` (`profileId`, `lastWatchedAt`)",
    "CREATE TABLE `vod_my_list_new` (`profileId` TEXT NOT NULL, `kind` TEXT NOT NULL, `playlistId` INTEGER NOT NULL, `key` TEXT NOT NULL, `addedAt` INTEGER NOT NULL, PRIMARY KEY(`profileId`, `kind`, `playlistId`, `key`))",
    "INSERT INTO `vod_my_list_new` (`profileId`, `kind`, `playlistId`, `key`, `addedAt`) SELECT 'main', `kind`, `playlistId`, `key`, `addedAt` FROM `vod_my_list`",
    "DROP TABLE `vod_my_list`",
    "ALTER TABLE `vod_my_list_new` RENAME TO `vod_my_list`",
    "CREATE INDEX IF NOT EXISTS `index_vod_my_list_profileId_addedAt` ON `vod_my_list` (`profileId`, `addedAt`)",
    "CREATE TABLE `vod_continue_dismissed_new` (`profileId` TEXT NOT NULL, `kind` TEXT NOT NULL, `playlistId` INTEGER NOT NULL, `key` TEXT NOT NULL, `dismissedAt` INTEGER NOT NULL, PRIMARY KEY(`profileId`, `kind`, `playlistId`, `key`))",
    "INSERT INTO `vod_continue_dismissed_new` (`profileId`, `kind`, `playlistId`, `key`, `dismissedAt`) SELECT 'main', `kind`, `playlistId`, `key`, `dismissedAt` FROM `vod_continue_dismissed`",
    "DROP TABLE `vod_continue_dismissed`",
    "ALTER TABLE `vod_continue_dismissed_new` RENAME TO `vod_continue_dismissed`",
    "CREATE TABLE `sync_marks_new` (`kind` TEXT NOT NULL, `profileId` TEXT NOT NULL, `tag` TEXT NOT NULL, `itemKey` TEXT NOT NULL, `present` INTEGER NOT NULL, `stamp` INTEGER NOT NULL, `stampNode` TEXT NOT NULL, `name` TEXT, `group` TEXT, `guideId` TEXT, `year` INTEGER, `seq` INTEGER NOT NULL, `unresolved` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`kind`, `profileId`, `tag`, `itemKey`))",
    "INSERT INTO `sync_marks_new` (`kind`, `profileId`, `tag`, `itemKey`, `present`, `stamp`, `stampNode`, `name`, `group`, `guideId`, `year`, `seq`, `unresolved`) SELECT `kind`, 'main', `tag`, `itemKey`, `present`, `stamp`, `stampNode`, `name`, `group`, `guideId`, `year`, `seq`, `unresolved` FROM `sync_marks`",
    "DROP TABLE `sync_marks`",
    "ALTER TABLE `sync_marks_new` RENAME TO `sync_marks`",
    "CREATE INDEX IF NOT EXISTS `index_sync_marks_stamp` ON `sync_marks` (`stamp`)",
    "CREATE INDEX IF NOT EXISTS `index_sync_marks_seq` ON `sync_marks` (`seq`)",
)

val ALL_MIGRATIONS: Array<Migration> = arrayOf(
    MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8,
    MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13,
    MIGRATION_13_14, MIGRATION_14_15,
)

/** Runs [statements] in order, via either Room API (support database or driver connection). */
private class SqlMigration(from: Int, to: Int, private vararg val statements: String) : Migration(from, to) {
    override fun migrate(db: SupportSQLiteDatabase) = statements.forEach { db.execSQL(it) }
    override fun migrate(connection: SQLiteConnection) = statements.forEach { connection.execSQL(it) }
}
