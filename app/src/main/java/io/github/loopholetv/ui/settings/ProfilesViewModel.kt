package io.github.loopholetv.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import io.github.loopholetv.LoopholeApp
import io.github.loopholetv.R
import io.github.loopholetv.data.profile.CreateResult
import io.github.loopholetv.data.profile.DeleteResult
import io.github.loopholetv.data.profile.KidsResult
import io.github.loopholetv.data.profile.Profile
import io.github.loopholetv.data.profile.ProfileId
import io.github.loopholetv.data.profile.ProfileLabels
import io.github.loopholetv.data.profile.ProfileName
import io.github.loopholetv.data.profile.ProfileRepository
import io.github.loopholetv.data.profile.RenameResult
import io.github.loopholetv.data.settings.AppSettings
import io.github.loopholetv.i18n.UiText
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn

/**
 * One profile on the Profiles pages. A null [name] is the original before it was renamed (the screen shows the text
 * from resources); [needsSuffix] marks a name another profile on this TV also has. The name is the user's data, so
 * [toString] leaves it out.
 */
data class ProfileRow(
    val id: ProfileId,
    val name: String?,
    val colour: Int,
    val kids: Boolean,
    val isOriginal: Boolean,
    val isActive: Boolean,
    val needsSuffix: Boolean,
    /** Not Kids, and no other live profile is: it cannot be made Kids or deleted. */
    val isLastNonKids: Boolean,
) {
    /** Delete is offered for neither the original, the profile in use nor the last one that is not Kids. */
    val canDelete: Boolean get() = !isOriginal && !isActive && !isLastNonKids

    override fun toString() = "ProfileRow(kids=$kids, active=$isActive, original=$isOriginal)"
}

/** What the Profiles pages show. */
data class ProfilesUi(
    val rows: List<ProfileRow> = emptyList(),
    /** [ProfileRepository.MAX_CREATED] live profiles exist: nothing more can be added here. */
    val atLimit: Boolean = false,
    val hasPin: Boolean = false,
    /** "Everything you had so far is in Main" is showing. */
    val hint: Boolean = false,
    /** False until the first read. */
    val loaded: Boolean = false,
) {
    override fun toString() = "ProfilesUi(rows=${rows.size}, atLimit=$atLimit, hasPin=$hasPin, hint=$hint)"
}

/**
 * Settings → Profiles: the live profiles with what may be done to each, and the changes, which all go through the
 * [ProfileRepository]. A change that is refused answers the reason as a [UiText]; null means it was made. Nothing
 * here logs a name.
 */
class ProfilesViewModel(
    private val repo: ProfileRepository,
    /** The profile in use when the page opened; it cannot change while Settings is open. */
    private val active: ProfileId,
    private val settings: kotlinx.coroutines.flow.Flow<AppSettings>,
    /** Remembers that the note about the original profile was shown. */
    private val markHintShown: suspend () -> Unit,
    /** What the screens call the original while it has no name, to tell it from a profile that has the same name. */
    private val originalLabel: () -> String = { "" },
) : ViewModel() {
    private val hint = MutableStateFlow(false)

    val state: StateFlow<ProfilesUi> = combine(repo.live, settings, hint) { profiles, options, showHint ->
        uiOf(profiles, options.parental.hasPin, showHint)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, ProfilesUi())

    private fun uiOf(profiles: List<Profile>, hasPin: Boolean, showHint: Boolean): ProfilesUi {
        val suffix = ProfileLabels.withDuplicateSuffix(profiles, originalLabel())
        val ordered = profiles.sortedWith(compareBy<Profile> { it.createdAt }.thenBy { it.id.value })
        val nonKids = profiles.count { !it.kids }
        val rows = ordered.map {
            ProfileRow(
                id = it.id,
                name = it.name,
                colour = it.colour,
                kids = it.kids,
                isOriginal = it.id.isOriginal,
                isActive = it.id == active,
                needsSuffix = suffix[it.id] == true,
                isLastNonKids = !it.kids && nonKids == 1,
            )
        }
        return ProfilesUi(rows, atLimit = profiles.size >= ProfileRepository.MAX_CREATED, hasPin = hasPin, hint = showHint, loaded = true)
    }

    /** Adds a profile; null when it was added, else why not. The note about the original shows once, at the first extra profile. */
    suspend fun create(name: String, colour: Int, kids: Boolean): UiText? {
        nameProblem(name)?.let { return it }
        val before = repo.liveNow().size
        return when (repo.create(name, colour, kids)) {
            is CreateResult.Created -> {
                if (before == 1 && !settings.first().profilesHintShown) {
                    hint.value = true
                    markHintShown()
                }
                null
            }
            CreateResult.NameTaken -> UiText.Res(R.string.profile_name_taken_value)
            CreateResult.NameInvalid -> UiText.Res(R.string.profile_name_invalid_value)
            CreateResult.AtLimit -> UiText.Plural(R.plurals.profile_add_limit_value, ProfileRepository.MAX_CREATED)
            CreateResult.NeedsPin -> UiText.Res(R.string.profile_kids_set_pin_first_value)
        }
    }

    /** Renames [id]; null when it was renamed, else why not. */
    suspend fun rename(id: ProfileId, name: String): UiText? {
        nameProblem(name)?.let { return it }
        return when (repo.rename(id, name)) {
            RenameResult.Renamed, RenameResult.Unknown -> null
            RenameResult.NameTaken -> UiText.Res(R.string.profile_name_taken_value)
            RenameResult.NameInvalid -> UiText.Res(R.string.profile_name_invalid_value)
        }
    }

    suspend fun recolour(id: ProfileId, colour: Int) {
        repo.recolour(id, colour)
    }

    /** Turns Kids on or off for [id]; null when it was done, else why not. */
    suspend fun setKids(id: ProfileId, kids: Boolean): UiText? = when (repo.setKids(id, kids)) {
        KidsResult.Changed, KidsResult.Unknown -> null
        KidsResult.NeedsPin -> UiText.Res(R.string.profile_kids_set_pin_first_value)
        KidsResult.WouldLeaveNoNonKids -> UiText.Res(R.string.profile_kids_last_nonkids_value)
    }

    /** Deletes [id] with its rows; null when it was deleted or is already gone, else why not. */
    suspend fun delete(id: ProfileId): UiText? = when (repo.delete(id, active)) {
        DeleteResult.Deleted, DeleteResult.Unknown -> null
        DeleteResult.IsOriginal, DeleteResult.IsActive -> UiText.Res(R.string.profile_delete_unavailable_value)
        DeleteResult.WouldLeaveNoNonKids -> UiText.Res(R.string.profile_kids_last_nonkids_value)
    }

    fun dismissHint() {
        hint.value = false
    }

    /** The reason [name] cannot be used by its form alone, or null; whether it is taken is the repository's to say. */
    private fun nameProblem(name: String): UiText? = when (ProfileName.check(name)) {
        is ProfileName.Check.Ok -> null
        ProfileName.Check.Empty -> UiText.Res(R.string.profile_name_empty_value)
        ProfileName.Check.TooLong -> UiText.Plural(R.plurals.backup_password_max, ProfileName.MAX_LENGTH)
        ProfileName.Check.HiddenCharacters -> UiText.Res(R.string.profile_name_characters_value)
    }

    companion object {
        val Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                val app = extras[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as LoopholeApp
                val c = app.container
                val active = c.currentProfile()
                return ProfilesViewModel(
                    repo = c.profileRepository,
                    active = active,
                    settings = c.settingsStore.settings,
                    markHintShown = { c.settingsStore.update { it.copy(profilesHintShown = true) } },
                    originalLabel = { c.appLocale.texts().get(R.string.profile_main_name) },
                ) as T
            }
        }
    }
}
