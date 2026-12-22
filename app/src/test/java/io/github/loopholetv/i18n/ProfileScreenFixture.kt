package io.github.loopholetv.i18n

import io.github.loopholetv.data.db.AppDatabase
import io.github.loopholetv.data.parental.KidsKit
import io.github.loopholetv.ui.parental.PinPrompter
import kotlinx.coroutines.cancel
import java.io.File
import io.github.loopholetv.data.profile.CreateResult
import io.github.loopholetv.data.profile.ProfileId
import io.github.loopholetv.data.profile.ProfileRepository
import io.github.loopholetv.data.settings.AppSettings
import io.github.loopholetv.data.settings.ParentalSettings
import io.github.loopholetv.ui.MainDispatcherRule
import io.github.loopholetv.ui.profile.PickerEntry
import io.github.loopholetv.ui.settings.ProfilesViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import java.security.SecureRandom

/** Real profiles over an in-memory database with a PIN set, for the screens that read them through the view model. */
internal class ProfileScreenFixture(private val main: MainDispatcherRule, dir: File) : AutoCloseable {
    private val kit = KidsKit(dir)
    val db: AppDatabase get() = kit.db
    val repo: ProfileRepository get() = kit.repo
    val prompter = PinPrompter(kit.lock)

    init {
        runBlocking {
            kit.repo.ensureMain()
            kit.withLockedPin()
        }
    }

    fun make(name: String, colour: Int = 1, kids: Boolean = false): ProfileId =
        runBlocking { (repo.create(name, colour, kids) as CreateResult.Created).id }

    /** The view model of the profile pages; [hasPin] decides what the Kids row says, [hint] shows the note about the original. */
    fun viewModel(active: ProfileId = ProfileId.MAIN, hasPin: Boolean = true, hint: Boolean = false): ProfilesViewModel {
        val parental = if (hasPin) ParentalSettings(pinHash = "h", pinSalt = "s") else ParentalSettings()
        val vm = main.keep(ProfilesViewModel(repo, active, MutableStateFlow(AppSettings(parental = parental)), {}, { "Main" }))
        // A first extra profile raises the note; the caller made it already, so ask for it the way the form does.
        if (hint) runBlocking { vm.create("Hint holder", 2, false) }
        return vm
    }

    override fun close() {
        kit.scope.cancel()
        kit.db.close()
    }

    companion object {
        /** A name at the limit of 20 characters, with a space where a line may break. */
        const val LONG_NAME = "Maximiliane Konstanz"

        /** One tile per flag, each named at the 20-character limit; the first is the original, in use. */
        fun entries(vararg kids: Boolean): List<PickerEntry> {
            val random = SecureRandom()
            return kids.mapIndexed { i, k ->
                PickerEntry(if (i == 0) ProfileId.MAIN else ProfileId.random(random), LONG_NAME.dropLast(1) + i, i % 8, k, needsSuffix = false, isCurrent = i == 0)
            }
        }
    }
}
