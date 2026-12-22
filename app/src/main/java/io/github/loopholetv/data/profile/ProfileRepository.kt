package io.github.loopholetv.data.profile

import androidx.room.withTransaction
import io.github.loopholetv.data.db.AppDatabase
import io.github.loopholetv.data.db.ProfileEntity
import io.github.loopholetv.data.db.highestStamp
import io.github.loopholetv.setup.SetupProfile
import io.github.loopholetv.sync.DbProfileResolver
import io.github.loopholetv.sync.ProfileRecord
import io.github.loopholetv.sync.ProfileTarget
import io.github.loopholetv.sync.Stamp
import io.github.loopholetv.sync.SyncClock
import io.github.loopholetv.sync.isPlausibleStamp
import io.github.loopholetv.sync.purgeCutoff
import io.github.loopholetv.sync.tombstoneCutoff
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.security.SecureRandom

sealed interface CreateResult {
    data class Created(val id: ProfileId) : CreateResult {
        override fun toString() = "Created"
    }

    data object NameTaken : CreateResult
    data object NameInvalid : CreateResult
    data object AtLimit : CreateResult
    data object NeedsPin : CreateResult
}

enum class RenameResult { Renamed, NameTaken, NameInvalid, Unknown }

enum class KidsResult { Changed, NeedsPin, WouldLeaveNoNonKids, Unknown }

enum class DeleteResult { Deleted, IsOriginal, IsActive, WouldLeaveNoNonKids, Unknown }

/** What applying records from another TV did: whether any row changed, and whether the profile in use was one of them. */
data class ApplyProfiles(val changed: Boolean, val activeAffected: Boolean)

/**
 * The profiles on this TV: who exists, what they are called, which are Kids. Every change takes a new stamp,
 * is written in one transaction with the checks that allow it, and fires [signal]. Names are compared through
 * [ProfileName.normalise]. A deleted profile stays as a tombstone.
 */
class ProfileRepository(
    private val db: AppDatabase,
    private val clock: SyncClock,
    private val hasPin: suspend () -> Boolean,
    private val signal: ProfilesSignal,
    private val random: SecureRandom,
    /** Completes once this TV's id is known, which every stamp carries. */
    private val ready: suspend () -> Unit = {},
    /** Wall-clock milliseconds, the creation time that orders the lists. */
    private val now: () -> Long = System::currentTimeMillis,
    /** What the screens call the original profile while it has no name. */
    private val originalLabel: () -> String = { "Main" }, // not UI text
) {
    private val dao get() = db.profileDao()

    /** Every row, tombstones included. */
    val all: Flow<List<ProfileEntity>> get() = dao.all()

    /** The live profiles, oldest first. */
    val live: Flow<List<Profile>> get() = dao.all().map { rows -> rows.mapNotNull { it.toProfile() } }

    /** Every row, tombstones included, as stored right now. */
    suspend fun rowsNow(): List<ProfileEntity> = dao.allOnce()

    suspend fun liveNow(): List<Profile> = dao.allOnce().mapNotNull { it.toProfile() }

    /** Makes sure the original profile exists; never changes one that does. */
    suspend fun ensureMain() = dao.insertMainIfAbsent()

    suspend fun create(name: String, colour: Int, kids: Boolean): CreateResult {
        ready()
        val clean = ProfileName.validate(name) ?: return CreateResult.NameInvalid
        val needsPin = kids && !hasPin()
        val result = db.withTransaction {
            val rows = dao.allOnce()
            val live = rows.filter { !it.deleted }
            when {
                live.any { sameName(it, clean) } -> CreateResult.NameTaken
                live.size >= MAX_CREATED -> CreateResult.AtLimit
                needsPin -> CreateResult.NeedsPin
                else -> {
                    val stamp = nextStamp()
                    var id = ProfileId.random(random)
                    while (rows.any { it.id == id.value }) id = ProfileId.random(random)
                    dao.upsert(
                        ProfileEntity(id.value, clean, colour.coerceIn(COLOURS), kids, false, stamp.value, stamp.node, now(), null),
                    )
                    CreateResult.Created(id)
                }
            }
        }
        if (result is CreateResult.Created) signal.fire()
        return result
    }

    suspend fun rename(id: ProfileId, name: String): RenameResult {
        ready()
        val clean = ProfileName.validate(name) ?: return RenameResult.NameInvalid
        val result = db.withTransaction {
            val rows = dao.allOnce()
            val row = rows.firstOrNull { it.id == id.value && !it.deleted } ?: return@withTransaction RenameResult.Unknown
            if (rows.any { it.id != row.id && !it.deleted && sameName(it, clean) }) return@withTransaction RenameResult.NameTaken
            write(row.copy(name = clean))
            RenameResult.Renamed
        }
        if (result == RenameResult.Renamed) signal.fire()
        return result
    }

    /** True when the colour is 0..7 and the profile is live and now has it. */
    suspend fun recolour(id: ProfileId, colour: Int): Boolean {
        ready()
        if (colour !in COLOURS) return false
        val changed = db.withTransaction {
            val row = dao.get(id.value)?.takeIf { !it.deleted } ?: return@withTransaction false
            write(row.copy(colour = colour))
            true
        }
        if (changed) signal.fire()
        return changed
    }

    suspend fun setKids(id: ProfileId, kids: Boolean): KidsResult {
        ready()
        val pinPresent = hasPin()
        val result = db.withTransaction {
            val rows = dao.allOnce()
            val row = rows.firstOrNull { it.id == id.value && !it.deleted } ?: return@withTransaction KidsResult.Unknown
            when {
                kids && !pinPresent -> KidsResult.NeedsPin
                kids && !row.kids && rows.none { it.id != row.id && !it.deleted && !it.kids } -> KidsResult.WouldLeaveNoNonKids
                else -> {
                    write(row.copy(kids = kids))
                    KidsResult.Changed
                }
            }
        }
        if (result == KidsResult.Changed) signal.fire()
        return result
    }

    /** Deletes [id] unless it is the original, the profile in use ([activeId]) or the last one that is not Kids. */
    suspend fun delete(id: ProfileId, activeId: ProfileId): DeleteResult {
        ready()
        if (id == ProfileId.MAIN) return DeleteResult.IsOriginal
        val result = db.withTransaction {
            val rows = dao.allOnce()
            val row = rows.firstOrNull { it.id == id.value && !it.deleted } ?: return@withTransaction DeleteResult.Unknown
            when {
                id == activeId -> DeleteResult.IsActive
                !row.kids && rows.none { it.id != row.id && !it.deleted && !it.kids } -> DeleteResult.WouldLeaveNoNonKids
                else -> {
                    write(row.copy(deleted = true))
                    db.profileRowsDao().removeAll(id.value)
                    db.syncMarkDao().deleteMarksOf(id.value)
                    DeleteResult.Deleted
                }
            }
        }
        if (result == DeleteResult.Deleted) signal.fire()
        return result
    }

    /**
     * The records to send to a linked TV: every row but an untouched original, and no tombstone old enough for the
     * receiver to drop, newest first so a message that has to leave some out leaves out the oldest. A row whose id is
     * not valid is left out.
     */
    suspend fun recordsForSync(nowMs: Long): List<ProfileRecord> {
        val cutoff = tombstoneCutoff(nowMs)
        return dao.allOnce().sortedByDescending { it.stamp }.mapNotNull { row ->
            if (row.stamp == 0L || (row.deleted && row.stamp < cutoff)) return@mapNotNull null
            val id = ProfileId.parse(row.id) ?: return@mapNotNull null
            ProfileRecord(id, row.name, row.colour, row.kids, row.deleted, row.mergedInto?.let(ProfileId::parse), row.stamp, row.stampNode)
        }
    }

    /**
     * Stores records that arrived from a linked TV, in one transaction. A record is dropped when its stamp is
     * implausible, when it is a tombstone older than the tombstone window, or when its name or colour is out of
     * bounds; one that deletes the original is ignored. A deleted record beats any live one for the same id whatever
     * the stamp, and a deleted row is never revived. Two live records are decided by their stamps, the whole record at
     * once. When one message holds several records for an id, one is chosen the same way whatever their order. A live
     * profile unknown here is added while fewer than [MAX_LIVE] live ones exist. Only what is stored changes: the
     * profile in use is [activeId], and is reported, never switched.
     */
    suspend fun applyRemote(records: List<ProfileRecord>, nowMs: Long, activeId: ProfileId? = null): ApplyProfiles {
        val usable = pickPerId(records.filter { usableRecord(it, nowMs) })
        if (usable.isEmpty()) return ApplyProfiles(changed = false, activeAffected = false)
        val touched = HashSet<String>()
        val applied = ArrayList<Long>()
        db.withTransaction {
            val rows = dao.allOnce().associateByTo(HashMap()) { it.id }
            var live = rows.values.count { !it.deleted }
            // Tombstones first: they free room for live records of the same message.
            for (record in usable.sortedWith(compareByDescending<ProfileRecord> { it.deleted }.thenBy { it.id.value })) {
                val local = rows[record.id.value]
                val next = if (record.deleted) tombstoneFor(record, local) else liveFor(record, local, live < MAX_LIVE, nowMs)
                if (next == null || next == local) continue
                if (local?.deleted == false && next.deleted) live--
                if (local == null && !next.deleted) live++
                dao.upsert(next)
                rows[next.id] = next
                touched += next.id
                applied += record.stamp
            }
        }
        applied.forEach { clock.observe(it) }
        if (touched.isEmpty()) return ApplyProfiles(changed = false, activeAffected = false)
        signal.fire()
        return ApplyProfiles(changed = true, activeAffected = activeId != null && activeId.value in touched)
    }

    /** Completes once this TV's id is known; call it before [applyBundle], which must not wait inside a transaction. */
    suspend fun awaitReady() = ready()

    /** Tells the linked TVs that a profile changed, for a caller that stored changes inside a transaction of its own. */
    fun announce() = signal.fire()

    /**
     * Adds or updates the profiles of a copied setup (call [awaitReady] first). A listed profile this TV does not have is
     * added while fewer than [MAX_LIVE] live ones exist; one it has gets the listed name (an unnamed original keeps its
     * own) and colour. A Kids flag is only ever raised: it is stored with or without a PIN here, and never lowered. A
     * deleted or merged profile is never revived, and a record whose name or colour is out of bounds is skipped. Every
     * changed row takes a new stamp, so it wins over older records on linked TVs. Does not fire the signal: the caller
     * does after its own transaction commits ([announce]). Returns whether any row changed.
     */
    suspend fun applyBundle(profiles: List<SetupProfile>, nowMs: Long): Boolean = db.withTransaction {
        val rows = dao.allOnce().associateByTo(HashMap()) { it.id }
        var live = rows.values.count { !it.deleted }
        var changed = false
        for (record in profiles.distinctBy { it.id }) {
            val id = ProfileId.parse(record.id)?.value ?: continue
            if (record.colour !in COLOURS) continue
            val name = record.name?.let(ProfileName::validate)
            if (record.name != null && name == null) continue
            val local = rows[id]
            val next = when {
                local == null ->
                    if (name == null || live >= MAX_LIVE) null
                    else ProfileEntity(id, name, record.colour, record.kids, false, 0L, "-", nowMs, null)
                local.deleted -> null
                else -> local.copy(name = name ?: local.name, colour = record.colour, kids = local.kids || record.kids)
            }
            if (next == null || next == local) continue
            val stamp = nextStamp()
            val stamped = next.copy(stamp = stamp.value, stampNode = stamp.node)
            dao.upsert(stamped)
            rows[id] = stamped
            if (local == null) live++
            changed = true
        }
        changed
    }

    /** Where [id] ends up on this TV: itself while live, the live profile it was merged into, or nowhere. */
    suspend fun resolve(id: String): ProfileTarget = DbProfileResolver(dao).resolve(id)

    /**
     * Merges live profiles that are not the original and share a name (compared through [ProfileName.normalise]) and
     * the Kids flag: the smallest id wins and each other becomes a tombstone pointing at it, with a new stamp so the
     * merge reaches the other TVs. Different Kids flags never merge. Returns how many profiles were merged away.
     */
    suspend fun mergeSameNames(): Int {
        ready()
        val merged = db.withTransaction {
            val groups = dao.allOnce()
                .filter { !it.deleted && it.id != ProfileId.MAIN.value && it.name != null }
                .groupBy { ProfileName.normalise(it.name.orEmpty()) to it.kids }
                .values.filter { it.size > 1 }
            if (groups.isEmpty()) return@withTransaction 0
            var count = 0
            for (group in groups) {
                val winner = group.minOf { it.id }
                for (loser in group.filter { it.id != winner }) {
                    write(loser.copy(deleted = true, mergedInto = winner))
                    count++
                }
            }
            count
        }
        if (merged > 0) signal.fire()
        return merged
    }

    /** Forgets tombstones that are older than the tombstone window, never the one for [keep]; returns how many. */
    suspend fun purgeTombstones(nowMs: Long, keep: ProfileId?): Int {
        val cutoff = purgeCutoff(nowMs, db.highestStamp()) ?: return 0
        return dao.purgeTombstonesBefore(cutoff, keep?.value.orEmpty())
    }

    private fun usableRecord(r: ProfileRecord, nowMs: Long): Boolean {
        if (!isPlausibleStamp(r.stamp, nowMs)) return false
        if (r.colour !in COLOURS) return false
        if (r.deleted) return r.id != ProfileId.MAIN && r.stamp >= tombstoneCutoff(nowMs)
        // The original may travel unnamed; any other profile has a valid name.
        return if (r.name == null) r.id == ProfileId.MAIN else ProfileName.validate(r.name) != null
    }

    /** One record per id: a deleted one first, then the newest stamp, then a fixed order of the content, so the pick never depends on the order given. */
    private fun pickPerId(records: List<ProfileRecord>): List<ProfileRecord> =
        records.groupBy { it.id }.values.map { group ->
            group.maxWithOrNull(
                compareBy<ProfileRecord> { it.deleted }
                    .thenComparator { a, b -> Stamp.compare(Stamp(a.stamp, a.node), Stamp(b.stamp, b.node)) }
                    .thenBy { it.name.orEmpty() }.thenBy { it.colour }.thenBy { it.kids }.thenBy { it.into?.value.orEmpty() },
            )!!
        }

    private fun tombstoneFor(record: ProfileRecord, local: ProfileEntity?): ProfileEntity? {
        val into = record.into?.takeIf { it != record.id }?.value
        if (local == null) {
            return ProfileEntity(record.id.value, null, record.colour, record.kids, true, record.stamp, record.node, 0L, into)
        }
        if (local.deleted && Stamp.compare(Stamp(record.stamp, record.node), Stamp(local.stamp, local.stampNode)) <= 0) return null
        return local.copy(deleted = true, mergedInto = into, stamp = record.stamp, stampNode = record.node)
    }

    private fun liveFor(record: ProfileRecord, local: ProfileEntity?, room: Boolean, nowMs: Long): ProfileEntity? {
        val name = record.name?.let(ProfileName::validate)
        if (local == null) {
            if (!room) return null
            return ProfileEntity(record.id.value, name, record.colour, record.kids, false, record.stamp, record.node, nowMs, null)
        }
        if (local.deleted) return null
        if (Stamp.compare(Stamp(record.stamp, record.node), Stamp(local.stamp, local.stampNode)) <= 0) return null
        return local.copy(name = name, colour = record.colour, kids = record.kids, stamp = record.stamp, stampNode = record.node)
    }

    private suspend fun nextStamp() = clock.next()

    /** Writes [row] with the next stamp of this TV. */
    private suspend fun write(row: ProfileEntity) {
        val stamp = nextStamp()
        dao.upsert(row.copy(stamp = stamp.value, stampNode = stamp.node))
    }

    /** Whether [row] already answers to [clean]; an unnamed original answers to its shown label and to `main`. */
    private fun sameName(row: ProfileEntity, clean: String): Boolean {
        val wanted = ProfileName.normalise(clean)
        val own = row.name
        if (own != null) return ProfileName.normalise(own) == wanted
        return row.id == ProfileId.MAIN.value && (wanted == ProfileName.normalise(originalLabel()) || wanted == "main")
    }

    companion object {
        /** Live profiles one TV lets its user create. */
        const val MAX_CREATED = 8

        /** Live profiles a TV accepts from linked TVs. */
        const val MAX_LIVE = 16

        val COLOURS = 0..7
    }
}
