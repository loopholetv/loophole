package io.github.loopholetv.ui.profile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import io.github.loopholetv.LoopholeApp
import io.github.loopholetv.data.profile.Profile
import io.github.loopholetv.data.profile.ProfileId
import io.github.loopholetv.data.profile.ProfileLabels
import io.github.loopholetv.data.profile.ProfileRepository
import io.github.loopholetv.data.profile.ProfileSession
import io.github.loopholetv.ui.nav.StartPlayback
import io.github.loopholetv.ui.nav.StartSlot
import io.github.loopholetv.ui.nav.resolveStartFor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * One profile in the picker. A null [name] is the original profile before it was renamed (the screen shows the
 * text from resources); [needsSuffix] marks a name another profile on this TV also has. The name is the user's
 * data, so [toString] leaves it out.
 */
data class PickerEntry(
    val id: ProfileId,
    val name: String?,
    val colour: Int,
    val kids: Boolean,
    val needsSuffix: Boolean,
    /** The profile in use when the page opened. */
    val isCurrent: Boolean = false,
) {
    override fun toString() = "PickerEntry(kids=$kids, suffix=$needsSuffix)"
}

/** What the picker shows; [focusId] is the profile in use when it opened. */
data class PickerUi(val entries: List<PickerEntry>, val focusId: ProfileId?) {
    override fun toString() = "PickerUi(entries=${entries.size})"
}

/**
 * "Who's watching?": the live profiles, and the choice of one. A choice switches to it, closes the lock again and,
 * where [resolveStart] is given, finds the channel to open on from that profile's history; [startSlot] then holds
 * it for the guide. Nothing here adds, renames or deletes a profile, and nothing opens a stream. [current] is the
 * profile that was in use when the page opened.
 *
 * While Kids is in use or after it was left without its PIN ([ProfileSession.kidsAtExit]), choosing a profile
 * that is not Kids asks [leaveKids] first; a choice it refuses changes nothing. [leaveKids] also clears the exit
 * flag when it succeeds, as the app's binding does.
 */
class ProfilePickerViewModel(
    private val session: ProfileSession,
    repo: ProfileRepository,
    /** Read when a choice is made, so a view model kept across a recreation fills the slot now in use. */
    private val startSlot: () -> StartSlot,
    private val current: ProfileId,
    private val leaveKids: suspend () -> Boolean,
    private val relock: suspend () -> Unit = {},
    private val resolveStart: (suspend (ProfileId) -> StartPlayback?)? = null,
    /** What an unnamed original is called, to tell it from a profile that has the same name. */
    originalLabel: () -> String = { "" },
    /**
     * When given, a choice is a switch while the app runs: playback is closed, the lock closed again and the profile
     * set by it, and no start is looked up.
     */
    private val switcher: ProfileSwitcher? = null,
) : ViewModel() {
    val state: StateFlow<PickerUi> = repo.live.map { profiles -> uiOf(profiles, originalLabel()) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, PickerUi(emptyList(), current))

    private val _picked = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Emits once a profile was chosen and the start is ready: the page can leave. */
    val picked: SharedFlow<Unit> = _picked.asSharedFlow()

    private val _stayed = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Emits when a switch was asked for the profile already in use: nothing changed and the page can close. */
    val stayed: SharedFlow<Unit> = _stayed.asSharedFlow()

    private var choosing = false

    private fun uiOf(profiles: List<Profile>, originalLabel: String): PickerUi {
        val suffix = ProfileLabels.withDuplicateSuffix(profiles, originalLabel)
        val ordered = profiles.sortedWith(compareBy<Profile> { it.createdAt }.thenBy { it.id.value })
        val entries = ordered.map { PickerEntry(it.id, it.name, it.colour, it.kids, suffix[it.id] == true, it.id == current) }
        return PickerUi(entries, current.takeIf { id -> entries.any { it.id == id } } ?: entries.firstOrNull()?.id)
    }

    /** Chooses [id]; a second choice while one is being made is ignored. The job ends when the choice is made or refused. */
    fun pick(id: ProfileId): Job {
        if (choosing) return Job().apply { complete() }
        val target = state.value.entries.firstOrNull { it.id == id } ?: return Job().apply { complete() }
        choosing = true
        return viewModelScope.launch {
            try {
                if (!mayEnter(target)) return@launch
                if (switcher != null) {
                    when (switcher.switchTo(id)) {
                        SwitchOutcome.Switched -> _picked.emit(Unit)
                        SwitchOutcome.AlreadyActive -> _stayed.emit(Unit)
                    }
                    return@launch
                }
                session.switchTo(id)
                relock()
                startSlot().fill(resolveStart?.let { resolve -> safely { resolve(id) } })
                _picked.emit(Unit)
            } finally {
                choosing = false
            }
        }
    }

    private suspend fun mayEnter(target: PickerEntry): Boolean {
        // Kids in use counts as well as the stored flag: a PIN set under a Kids profile makes it effective with no switch.
        // Only a switch to the profile already in use is free; the first page after a start always asks, whatever
        // profile the start fell back to.
        val stays = switcher != null && target.id == current
        val leaving = (session.kidsAtExit.value || session.isKids.value) && !stays
        if (!leaving) return true
        // The effective flag, not the stored one: the original is not Kids while every live profile is. A look-up
        // that fails counts as not Kids, so the PIN is asked.
        val intoKids = try {
            session.wouldBeKids(target.id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        if (intoKids) return true
        // A gate that fails is a gate that refuses: the Kids profile stays.
        val allowed = try {
            leaveKids()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        return allowed
    }

    /** A failed look-up of the start channel only means the guide opens instead. */
    private suspend fun <T> safely(block: suspend () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    companion object {
        /** [startSlot] gives the one the guide takes; [startsOnLastChannel] false leaves it empty (a switch from the menu). */
        fun factory(
            startSlot: () -> StartSlot,
            /** True only once the PIN was verified; the caller owns the Pin pad. */
            leaveKids: suspend () -> Boolean,
            startsOnLastChannel: Boolean = true,
            /** True when the page opened over the running app: a choice then goes through the profile switcher. */
            switching: Boolean = false,
        ) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                val app = extras[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as LoopholeApp
                val c = app.container
                val current = c.currentProfile()
                return ProfilePickerViewModel(
                    session = c.profiles,
                    repo = c.profileRepository,
                    startSlot = startSlot,
                    current = current,
                    leaveKids = leaveKids,
                    relock = c.parentalLock::relock,
                    resolveStart = if (startsOnLastChannel && !switching) { id -> resolveStartFor(c, id) } else null,
                    originalLabel = { c.appLocale.texts().get(io.github.loopholetv.R.string.profile_main_name) },
                    switcher = if (switching) c.profileSwitcher else null,
                ) as T
            }
        }
    }
}
