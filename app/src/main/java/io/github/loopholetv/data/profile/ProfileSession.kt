package io.github.loopholetv.data.profile

import io.github.loopholetv.data.db.ProfileEntity
import io.github.loopholetv.data.settings.SettingsStore
import io.github.loopholetv.sync.ProfileTarget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Which profile is in use on this TV, whether it is a Kids profile, and whether Kids was left without the
 * PIN. The active id and the exit flag are stored in the settings; [isKids] is worked out from the profiles
 * and whether a PIN exists ([effectiveKids]). Switching only records the choice: it neither navigates nor
 * relocks.
 *
 * Loading, switching, refreshing and the profile watcher run one at a time, and publish the Kids flag and the
 * active id in an order that never shows a Kids profile active with Kids off. Before [load] returns the flows
 * hold the original profile and no Kids.
 *
 * A change that arrives from another TV never moves this one while a profile is in use: Kids turned on applies at
 * once, but Kids turned off, and a delete or merge of the profile in use, only show up in the stored profiles. The
 * Kids flag and the active id stay as they were until the next [switchTo] or [load], which also finish the held
 * merges and removals through [applyDeferred].
 */
class ProfileSession(
    private val repo: ProfileRepository,
    private val settings: SettingsStore,
    private val hasPin: suspend () -> Boolean,
    private val scope: CoroutineScope,
    /**
     * Finishes the merges and removals that were held back while a profile was in use; given the profile now in
     * use.
     */
    private val applyDeferred: suspend (ProfileId) -> Unit = {},
) {
    private val _activeId = MutableStateFlow(ProfileId.MAIN)
    private val _isKids = MutableStateFlow(false)
    private val _kidsAtExit = MutableStateFlow(false)
    private val _profiles = MutableStateFlow<List<Profile>>(emptyList())
    private var watcher: Job? = null

    /** One change at a time: each reads the stored state, awaits the PIN lookup and publishes as a unit. */
    private val gate = Mutex()

    val activeId: StateFlow<ProfileId> = _activeId.asStateFlow()

    /** The profile in use each time it changes from the one it was when collecting began. */
    val changedProfile: kotlinx.coroutines.flow.Flow<ProfileId> get() = _activeId.drop(1)

    /** Effective: the active profile is Kids and a PIN exists. */
    val isKids: StateFlow<Boolean> = _isKids.asStateFlow()

    val kidsAtExit: StateFlow<Boolean> = _kidsAtExit.asStateFlow()

    /** The live profiles, empty until [load] returns. */
    val profiles: StateFlow<List<Profile>> = _profiles.asStateFlow()

    /** Reads the stored choice, falling back to the original when it names no live profile. */
    suspend fun load() = gate.withLock {
        repo.ensureMain()
        val stored = settings.current()
        val rows = repo.rowsNow()
        val wanted = wantedProfile(stored.activeProfile, rows)
        val kids = effectiveKids(rows, wanted, hasPin())
        _profiles.value = rows.mapNotNull { it.toProfile() }
        // Starting in Kids is leaving it only with the PIN, whichever way the profile became the one in use.
        if (kids && !stored.kidsAtExit) settings.update { it.copy(kidsAtExit = true) }
        _kidsAtExit.value = stored.kidsAtExit || kids
        publish(wanted, kids)
        if (wanted.value != stored.activeProfile) settings.update { it.copy(activeProfile = wanted.value) }
        finishDeferred(wanted)
        _profiles.value = repo.rowsNow().mapNotNull { it.toProfile() }
        if (watcher == null) watcher = scope.launch { repo.all.collect { refresh() } }
    }

    /** Persists [id] as the active profile; a Kids profile also sets the exit flag. */
    suspend fun switchTo(id: ProfileId) = gate.withLock {
        val rows = repo.rowsNow()
        val kids = effectiveKids(rows, id, hasPin())
        settings.update { it.copy(activeProfile = id.value, kidsAtExit = it.kidsAtExit || kids) }
        if (kids) _kidsAtExit.value = true
        _profiles.value = rows.mapNotNull { it.toProfile() }
        publish(id, kids)
        finishDeferred(id)
        _profiles.value = repo.rowsNow().mapNotNull { it.toProfile() }
    }

    /** Whether choosing [id] now would make Kids effective: its flag with a PIN present, as [effectiveKids] works it out. */
    suspend fun wouldBeKids(id: ProfileId): Boolean = effectiveKids(repo.rowsNow(), id, hasPin())

    suspend fun clearKidsAtExit() = gate.withLock {
        settings.update { it.copy(kidsAtExit = false) }
        _kidsAtExit.value = false
    }

    /**
     * Works the Kids flag out again from what is stored now, after a profile change or a PIN set or removed. Kids
     * that is on stays on while a PIN exists (raising it also sets the exit flag, which refresh never clears),
     * whatever the stored profiles now say: it goes off at the next switch or start, or when the PIN is gone.
     */
    suspend fun refresh() = gate.withLock {
        val rows = repo.rowsNow()
        val pin = hasPin()
        _profiles.value = rows.mapNotNull { it.toProfile() }
        val kids = effectiveKids(rows, _activeId.value, pin) || (pin && _isKids.value)
        // Kids that becomes effective in the middle of a session is left only with the PIN, as when a Kids profile
        // is chosen.
        if (kids && !_isKids.value) {
            settings.update { it.copy(kidsAtExit = true) }
            _kidsAtExit.value = true
        }
        publish(_activeId.value, kids)
    }

    /** Runs [applyDeferred]; a failure leaves the held work for the next time and never stops a switch or a start. */
    private suspend fun finishDeferred(active: ProfileId) {
        try {
            applyDeferred(active)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Not UI text.
            android.util.Log.w("ProfileSession", "Held profile changes failed: ${e.javaClass.simpleName}")
        }
    }

    /** The stored profile when it is live, the profile it was merged into, else the original. */
    private suspend fun wantedProfile(stored: String, rows: List<ProfileEntity>): ProfileId {
        val id = ProfileId.parse(stored) ?: return ProfileId.MAIN
        if (rows.any { it.id == id.value && !it.deleted }) return id
        val target = repo.resolve(id.value) as? ProfileTarget.Redirect ?: return ProfileId.MAIN
        return ProfileId.parse(target.winner) ?: ProfileId.MAIN
    }

    /**
     * Publishes the profile and its Kids flag so no collector sees a Kids profile active with Kids off: going
     * into Kids the flag is set first, coming out of it the id is.
     */
    private fun publish(id: ProfileId, kids: Boolean) {
        if (kids) {
            _isKids.value = true
            _activeId.value = id
        } else {
            _activeId.value = id
            _isKids.value = false
        }
    }
}
