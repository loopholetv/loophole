package io.github.loopholetv.setup

import androidx.room.withTransaction
import io.github.loopholetv.data.db.AppDatabase
import io.github.loopholetv.data.db.ChannelPrefsEntity
import io.github.loopholetv.data.db.EpgSourceEntity
import io.github.loopholetv.data.db.FavouriteEntity
import io.github.loopholetv.data.db.GroupPrefsEntity
import io.github.loopholetv.data.db.HistoryEntity
import io.github.loopholetv.data.db.PlaylistEntity
import io.github.loopholetv.data.db.PlaylistType
import io.github.loopholetv.data.db.ShowPrefsEntity
import io.github.loopholetv.data.profile.ProfileId
import io.github.loopholetv.data.profile.ProfileMerger
import io.github.loopholetv.data.profile.ProfileRepository
import io.github.loopholetv.data.repo.ChannelOverlay
import io.github.loopholetv.data.repo.LocalM3uOpener
import io.github.loopholetv.data.settings.AppSettings
import io.github.loopholetv.data.settings.SettingsStore
import io.github.loopholetv.sync.MarkInput
import io.github.loopholetv.sync.MarkWriter
import io.github.loopholetv.sync.ProfileTarget
import io.github.loopholetv.sync.SyncKind
import io.github.loopholetv.sync.syncTag
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.Instant

sealed interface SetupImportResult {
    /**
     * [skippedFiles] local-file playlists were too large to copy (left out by the sending TV, or
     * by this one). [removed] are the playlists this TV had before, for clean-up the importer
     * can't do itself (portal sessions).
     */
    data class Ok(val skippedFiles: Int, val removed: List<RemovedPlaylist> = emptyList()) : SetupImportResult {
        override fun toString() = "Ok(skippedFiles=$skippedFiles, removed=${removed.size})"
    }

    /** Nothing was changed. */
    data object Failed : SetupImportResult
}

/** A playlist an import replaced. [url] may hold a login: never printed. */
data class RemovedPlaylist(val id: Long, val type: PlaylistType, val url: String?) {
    override fun toString() = "RemovedPlaylist(id=$id, type=$type)"
}

/**
 * Makes this TV a mirror of a [SetupBundle] for the copied parts: playlists (new ids), guide links,
 * channel, group and show edits (locks included), favourites and the copied settings (the PIN included) replace what was here. Everything
 * else stays: this TV's name and cast settings, its hardware playback choices, settings this
 * class doesn't know, and - for a playlist this TV already had (same type and address or login) -
 * its watch history and per-channel decoder and external player choices. Channels and the guide
 * come from the refresh the caller starts afterwards.
 *
 * Received file contents become each new playlist's last-good copy ([LocalM3uOpener.copyFile]),
 * and the playlist reads that file by absolute path, so refresh, delete and the copy tee treat it
 * like any other local file.
 *
 * All or nothing (Room and DataStore can't share a transaction, so the order matters):
 * 1. File contents are staged to temp files; if one can't be written, they go and nothing else is touched.
 * 2. One Room transaction replaces the rows, moves the staged files into place, and ends with the
 *    one DataStore edit. A failing row write or move never reaches the settings; a failing
 *    settings edit rolls the rows back.
 * 3. If the transaction fails after the settings edit ran (the commit fails, or the edit threw
 *    after storing), the copied settings are written back to what they were and the moved files
 *    are removed. Only that write-back failing as well could leave the settings ahead of the rows.
 * 4. After the commit, the replaced playlists' copies and file grants go (best effort).
 *
 * [serialize] runs the whole import under the caller's refresh lock, so a refresh in flight can't
 * write channels for a playlist being replaced.
 *
 * Profiles: the bundle's profiles are added or updated (a name and colour; a Kids flag is only ever raised), and no
 * profile is ever deleted. The favourites of the profiles the bundle lists are replaced, numbered within each profile;
 * those of every other profile, and every profile's history, are carried to the matching new playlists. A bundle that
 * lists no profile (an older one) is the original profile's. Afterwards profiles of the same name are merged, and a TV
 * left on a profile that no longer exists goes to the original one.
 *
 * Sync marks: a favourite this import adds (one that was not a favourite here before by the same profile, by playlist
 * identity and key) is marked as added now, in the same transaction. A favourite it takes away is not
 * marked as removed, and neither is a playlist that goes: marks describe what the user chose, not what a restore
 * or a copy leaves out.
 */
internal class SetupImporter(
    private val db: AppDatabase,
    private val settings: SettingsStore,
    private val files: LocalM3uOpener,
    private val serialize: suspend (suspend () -> Unit) -> Unit = { it() },
    private val overlay: ChannelOverlay = ChannelOverlay(db),
    /** Runs inside the transaction right after the settings edit (a test seam for a failing commit). */
    private val afterSettingsWritten: suspend () -> Unit = {},
    /** Runs after a committed import (the booking alarms are set again for what is left). */
    private val onReplaced: suspend () -> Unit = {},
    /**
     * Runs right after a committed import, before it reports success: the PIN and locks are the sender's
     * now, so everything starts locked again whatever was unlocked here.
     */
    private val startLocked: suspend () -> Unit = {},
    /**
     * Runs right before the import's transaction: no play may treat this TV as having no PIN while the
     * sender's PIN and locks commit. [startLocked] runs afterwards either way, settling the state again.
     */
    private val lockForImport: suspend () -> Unit = {},
    private val marks: MarkWriter? = null,
    /** The stored profiles; without it the bundle's profile list is not applied. */
    private val profiles: ProfileRepository? = null,
    /** Run after a commit that changed the profile list, so profiles of the same name merge. */
    private val merger: ProfileMerger? = null,
    /** The profile in use right now. */
    private val activeProfile: () -> ProfileId = { ProfileId.MAIN },
    /** Whether a Kids profile is in use: nothing is imported then. */
    private val isKids: () -> Boolean = { false },
    /** Whether Kids was left only with the PIN and has not been left yet; such a TV is never moved to another profile here. */
    private val kidsAtExit: () -> Boolean = { false },
    /** Moves the TV to the original profile and locks, when the profile in use no longer exists. */
    private val leaveMissingProfile: suspend () -> Unit = {},
    /** Works the Kids state out again once the imported PIN and profiles are in place. */
    private val refreshKids: suspend () -> Unit = {},
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    /**
     * Once started, an import finishes (or fails cleanly) even if the caller goes away. Imports
     * never overlap, whichever importer runs them.
     */
    suspend fun import(b: SetupBundle): SetupImportResult = LOCK.withLock {
        withContext(NonCancellable) {
            var result: SetupImportResult = SetupImportResult.Failed
            serialize { result = replace(b) }
            result
        }
    }

    /** A received file staged in a temp, to become playlist [index]'s copy. */
    private class Staged(val index: Int, val temp: File)

    private suspend fun replace(bundle: SetupBundle): SetupImportResult {
        if (isKids()) return SetupImportResult.Failed
        val (b, dropped) = withinLimits(bundle)
        val staged = ArrayList<Staged>()
        val moved = ArrayList<File>()
        try {
            withContext(Dispatchers.IO) {
                val copies = files.copyFile(0).parentFile
                b.playlists.forEachIndexed { i, p ->
                    val file = p.file ?: return@forEachIndexed
                    val own = file.staged
                    if (own != null && own.parentFile == copies) {
                        // Decoded straight into this TV's copies folder: moved into place as it is.
                        staged += Staged(i, own)
                    } else {
                        val (temp, out) = files.newTemp() ?: throw IOException("No temp file") // not UI text
                        staged += Staged(i, temp)
                        out.use { o -> file.open().use { it.copyTo(o) } }
                    }
                }
            }
        } catch (_: Exception) {
            discard(staged, moved)
            return SetupImportResult.Failed
        }
        var before: AppSettings? = null
        try {
            profiles?.awaitReady()
            lockForImport()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            discard(staged, moved)
            return SetupImportResult.Failed
        }
        val replaced = try {
            db.withTransaction {
                // A Kids profile that became active while this ran: nothing is replaced.
                if (isKids()) throw IllegalStateException("Kids profile in use") // not UI text
                val ids = replaceRows(b)
                staged.forEach { s ->
                    val target = files.copyFile(ids[s.index])
                    if (!s.temp.renameTo(target)) throw IOException("Couldn't move a received file") // not UI text
                    moved += target
                }
                settings.update { current ->
                    before = current
                    b.settings.applyTo(current)
                }
                // The same commit as the copied locks: whatever was unlocked here, they never show open.
                db.lockDao().setUnlocked(false)
                afterSettingsWritten()
                ids
            }
        } catch (_: Exception) {
            before?.let { restore(it) }
            discard(staged, moved)
            // Back to what the settings (restored) say: locked with a PIN, no PIN otherwise.
            settleLockState()
            return SetupImportResult.Failed
        }
        // Before the caller sees the result: the in-memory state and the unlock timer. The stored state is
        // already closed by the commit, and startLocked sets the in-memory one first, so a failure here stays shut.
        settleLockState()
        settleKids()
        runCatching { onReplaced() }
        settleProfiles(replaced.profilesChanged)
        withContext(Dispatchers.IO) {
            for (p in replaced.old) {
                runCatching { files.deleteCopy(p.id) }
                // No new playlist reads a content:// location, so every old grant can go.
                if (p.type == PlaylistType.M3U_FILE) p.url?.let { runCatching { files.release(it) } }
            }
        }
        return SetupImportResult.Ok(
            skippedFiles = b.skippedFiles + dropped,
            removed = replaced.old.map { RemovedPlaylist(it.id, it.type, it.url) },
        )
    }

    /**
     * After the commit: tells the linked TVs about changed profiles, merges profiles of the same name, and moves a TV
     * whose profile in use is gone to the original one. A failure here leaves the stored profiles as they are; the
     * merge runs again at the next start.
     */
    private suspend fun settleProfiles(changed: Boolean) {
        val repo = profiles ?: return
        try {
            if (changed) repo.announce()
            merger?.run(activeProfile())
            val active = activeProfile()
            // A merge never moves a running TV: a merged profile is resolved to its winner at the next switch or start.
            // Only a profile that resolves to nothing is left, and never out of Kids without the PIN.
            val target = repo.resolve(active.value)
            val gone = target !is ProfileTarget.Live && target !is ProfileTarget.Redirect
            if (gone && !isKids() && !kidsAtExit()) leaveMissingProfile()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Nothing of the copied rows depends on it.
        }
    }

    /** A PIN that arrived with the import makes a Kids-flagged profile in use Kids now; a failure only leaves it for the next change. */
    private suspend fun settleKids() {
        try {
            refreshKids()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("SetupImporter", "Kids refresh failed: ${e.javaClass.simpleName}")
        }
    }

    /** Runs [startLocked]; a failure leaves the state as [lockForImport] or the commit left it, shut. */
    private suspend fun settleLockState() {
        try {
            startLocked()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Locked in memory, and the stored state is closed by the commit or still as it was.
        }
    }

    /** Leaves out file playlists past the per-file or total cap (a bundle this TV didn't make). */
    private fun withinLimits(b: SetupBundle): Pair<SetupBundle, Int> {
        val keep = ArrayList<Int>()
        var total = 0L
        b.playlists.forEachIndexed { i, p ->
            val size = p.file?.size ?: 0
            if (size > MAX_SETUP_FILE_BYTES || total + size > MAX_SETUP_TOTAL_FILE_BYTES) return@forEachIndexed
            total += size
            keep += i
        }
        if (keep.size == b.playlists.size) return b to 0
        val position = keep.withIndex().associate { (newIndex, oldIndex) -> oldIndex to newIndex }
        val trimmed = b.copy(
            playlists = keep.map { b.playlists[it] },
            favourites = b.favourites.mapNotNull { f -> position[f.playlist]?.let { f.copy(playlist = it) } },
        )
        return trimmed to b.playlists.size - keep.size
    }

    /** Puts the copied settings back to [previous], leaving the others as they are now. */
    private suspend fun restore(previous: AppSettings) {
        val copied = SetupSettings.from(previous)
        try {
            // The storage too: a bundle without a network folder leaves it alone, but one with it changed it.
            // The TMDB key likewise: a blank one in [copied] would otherwise keep the imported key.
            settings.update { copied.applyTo(it).withStorageOf(previous).copy(tmdbKey = previous.tmdbKey) }
        } catch (_: Exception) {
            // Nothing more can be done; the next import or settings change overwrites them.
        }
    }

    private suspend fun discard(staged: List<Staged>, moved: List<File>) = withContext(Dispatchers.IO) {
        staged.forEach { runCatching { it.temp.delete() } }
        moved.forEach { runCatching { it.delete() } }
    }

    /** The new playlists' ids by bundle position, and the playlists that were here. */
    private class Ids(val new: LongArray, val old: List<PlaylistEntity>, val profilesChanged: Boolean) {
        operator fun get(index: Int) = new[index]
    }

    /** Inside the transaction: replaces the copied rows. */
    private suspend fun replaceRows(b: SetupBundle): Ids {
        val dao = db.setupDao()
        db.profileDao().insertMainIfAbsent()
        val profilesChanged = profiles?.applyBundle(b.profiles, nowMs()) ?: false
        // The profiles whose favourites the bundle replaces: those it lists (the original one when it lists none) that exist here.
        val live = dao.liveProfiles().map { it.id }.toSet()
        val named = (if (b.profiles.isEmpty()) setOf(ProfileId.MAIN.value) else b.profiles.map { it.id }.toSet()) intersect live
        val old = dao.playlists()
        val oldPrefs = dao.channelPrefs().groupBy { it.playlistId }
        val oldHistory = dao.history().groupBy { it.playlistId }
        val oldFavourites = dao.favourites()
        val hadFavourite = favouriteIdentities(oldFavourites, old)
        val unmatched = HashMap<String, ArrayDeque<PlaylistEntity>>()
        old.forEach { p -> p.identity()?.let { unmatched.getOrPut(it) { ArrayDeque() }.addLast(p) } }

        // Playlist ids change: bookings made on the replaced playlists go with them. Finished recordings stay.
        db.recordDao().deletePendingForPlaylists(old.map { it.id })
        dao.deleteAllPlaylists()
        val ids = LongArray(b.playlists.size)
        val links = ArrayList<EpgSourceEntity>()
        val channelEdits = ArrayList<ChannelPrefsEntity>()
        val groupEdits = ArrayList<GroupPrefsEntity>()
        val showLocks = ArrayList<ShowPrefsEntity>()
        val history = ArrayList<HistoryEntity>()
        val carriedTo = HashMap<Long, Long>()
        b.playlists.forEachIndexed { i, p ->
            val entity = p.toEntity()
            val id = dao.insertPlaylist(entity)
            if (p.type == PlaylistType.M3U_FILE) dao.setUrl(id, files.copyFile(id).absolutePath)
            ids[i] = id
            val same = entity.identity()?.let { unmatched[it]?.removeFirstOrNull() }
            p.guideLinks.forEachIndexed { position, url -> links += EpgSourceEntity(playlistId = id, url = url, position = position) }
            groupEdits += p.groupEdits.map { it.toEntity(id) }.filterNot { it.isDefault() }
            showLocks += p.showLocks.map { ShowPrefsEntity(id, it.showKey, locked = true) }
            channelEdits += mergeChannelEdits(id, p.channelEdits, same?.let { oldPrefs[it.id] }.orEmpty())
            same?.let { s ->
                oldHistory[s.id].orEmpty().mapTo(history) { it.copy(playlistId = id) }
                carriedTo[s.id] = id
            }
        }
        dao.insertEpgSources(links)
        dao.insertGroupPrefs(groupEdits)
        dao.insertShowPrefs(showLocks)
        dao.insertChannelPrefs(channelEdits)
        val replaced = replacedFavourites(b, ids, named)
        val carried = carriedFavourites(oldFavourites, named, carriedTo)
        dao.insertFavourites(replaced + carried)
        dao.insertHistory(history)
        markAddedFavourites(b, hadFavourite, named)
        // The same upkeep as a playlist delete.
        overlay.renumber()
        db.maintenanceDao().deleteUnreferencedProgrammes()
        return Ids(ids, old, profilesChanged)
    }

    /** The bundle's favourites of the [named] profiles, numbered from 1 within each profile in the bundle's order. */
    private fun replacedFavourites(b: SetupBundle, ids: LongArray, named: Set<String>): List<FavouriteEntity> {
        val next = HashMap<String, Long>()
        return b.favourites.filter { it.profile in named }.map { f ->
            val position = (next[f.profile] ?: 0L) + 1
            next[f.profile] = position
            FavouriteEntity(ids[f.playlist], f.key, f.profile, position = position, addedAt = Instant.ofEpochMilli(f.addedAtMs))
        }
    }

    /**
     * The favourites of the profiles the bundle does not name, on the new playlists that stand for their old ones
     * ([carriedTo]), in their order and numbered from 1 again within each profile (a playlist that went leaves a gap).
     */
    private fun carriedFavourites(old: List<FavouriteEntity>, named: Set<String>, carriedTo: Map<Long, Long>): List<FavouriteEntity> =
        old.filter { it.profileId !in named }
            .mapNotNull { f -> carriedTo[f.playlistId]?.let { f.copy(playlistId = it) } }
            .groupBy { it.profileId }
            .values
            .flatMap { rows -> rows.sortedBy { it.position }.mapIndexed { i, f -> f.copy(position = i + 1L) } }

    /** Who holds a favourite, as the sync marks tell it: the profile, the playlist's sync tag and the channel key. */
    private data class HeldFavourite(val profile: String, val tag: String, val key: String)

    /** Every favourite held before the import, of every profile; empty without a mark writer. */
    private fun favouriteIdentities(favourites: List<FavouriteEntity>, old: List<PlaylistEntity>): Set<HeldFavourite> {
        if (marks == null) return emptySet()
        val tags = old.mapNotNull { p -> syncTag(p)?.let { p.id to it } }.toMap()
        return favourites.mapNotNull { f -> tags[f.playlistId]?.let { HeldFavourite(f.profileId, it, f.channelKey) } }.toSet()
    }

    /** Marks the imported favourites that the same profile did not hold before, stamped now. */
    private suspend fun markAddedFavourites(b: SetupBundle, had: Set<HeldFavourite>, named: Set<String>) {
        if (marks == null) return
        val tags = b.playlists.map { syncTag(it.toEntity()) }
        val added = b.favourites.filter { it.profile in named }.mapNotNull { f ->
            val tag = tags.getOrNull(f.playlist) ?: return@mapNotNull null
            val profile = ProfileId.parse(f.profile) ?: return@mapNotNull null
            if (HeldFavourite(f.profile, tag, f.key) in had) null else MarkInput(SyncKind.FAVOURITE, profile, tag, f.key, present = true)
        }
        marks.stampAdded(added.distinct())
    }

    /** The copied edits, plus this TV's own decoder and external player choices for the same playlist. */
    private fun mergeChannelEdits(id: Long, edits: List<SetupChannelEdit>, kept: List<ChannelPrefsEntity>): List<ChannelPrefsEntity> {
        val byKey = edits.associateBy { it.key }
        val keptByKey = kept.associateBy { it.channelKey }
        return (byKey.keys + keptByKey.keys).mapNotNull { key ->
            val e = byKey[key]
            val k = keptByKey[key]
            ChannelPrefsEntity(
                playlistId = id,
                channelKey = key,
                hidden = e?.hidden ?: false,
                customName = e?.customName,
                customLogo = e?.customLogo,
                epgOverride = e?.epgOverride,
                epgShiftMinutes = e?.epgShiftMinutes ?: 0,
                position = e?.position,
                videoDecoder = k?.videoDecoder,
                audioDecoder = k?.audioDecoder,
                externalPlayer = k?.externalPlayer,
                aspectMode = e?.aspectMode,
                locked = e?.locked ?: false,
            ).takeUnless { it.isDefault() }
        }
    }

    /** A local file's location is set once its id (and so its copy's path) is known. */
    private fun SetupPlaylist.toEntity() = PlaylistEntity(
        name = name,
        type = type,
        url = if (type == PlaylistType.M3U_FILE) null else url,
        xtreamServer = xtreamServer,
        xtreamUser = xtreamUser,
        xtreamPass = xtreamPass,
        epgUrlsFromSource = "",
        manualEpgUrl = manualEpgUrl,
        lastRefreshedAt = null,
        lastError = null,
        enabled = enabled,
        userAgent = userAgent,
        updateHours = updateHours,
        updateOnStart = updateOnStart,
        useSourceEpg = useSourceEpg,
        mac = mac,
        portalLogin = portalLogin,
        portalPassword = portalPassword,
        portalSerial = portalSerial,
        portalDeviceId = portalDeviceId,
        portalDeviceId2 = portalDeviceId2,
        portalSignature = portalSignature,
        connectionsAllowed = connectionsAllowed,
        xtreamFormat = xtreamFormat,
        xtreamVod = xtreamVod,
    )

    private fun SetupGroupEdit.toEntity(playlistId: Long) = GroupPrefsEntity(
        playlistId = playlistId,
        groupTitle = title,
        hidden = hidden,
        customName = customName,
        position = position,
        sortMode = sortMode,
        locked = locked,
    )

    /**
     * Which playlist this is, across TVs: its type and address (and login or MAC). Null for a
     * local file, whose location means nothing on another TV.
     */
    private fun PlaylistEntity.identity(): String? = when (type) {
        PlaylistType.M3U -> url?.trim()?.let { "m3u\n$it" }
        PlaylistType.XTREAM -> {
            val server = xtreamServer?.trim()?.trimEnd('/')
            if (server == null || xtreamUser == null) null else "xtream\n$server\n${xtreamUser.trim()}"
        }
        PlaylistType.STALKER -> url?.trim()?.let { "portal\n$it\n${mac?.trim()?.uppercase().orEmpty()}" }
        PlaylistType.M3U_FILE -> null
    }

    private companion object {
        /** Shared by every importer: one import at a time per process. */
        val LOCK = Mutex()
    }
}
