package io.github.loopholetv.ui.parental

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.layout.positionInRoot
import io.github.loopholetv.i18n.localized
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.emptyPreferences
import io.github.loopholetv.data.db.inMemoryDb
import io.github.loopholetv.data.parental.ParentalLock
import io.github.loopholetv.data.repo.ChannelEdits
import io.github.loopholetv.data.repo.ChannelOverlay
import io.github.loopholetv.data.settings.AppLanguage
import io.github.loopholetv.data.settings.AppearanceSettings
import io.github.loopholetv.data.settings.SettingsStore
import io.github.loopholetv.data.settings.TextSize
import io.github.loopholetv.ui.theme.LoopholeTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The PIN screen with "Forgot PIN?" shown stays on a 960x540dp screen, inside its padding, at every text size. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PinPromptFitTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private fun forgotFits(language: AppLanguage, size: TextSize) {
        val db = inMemoryDb()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val overlay = ChannelOverlay(db)
            val store = SettingsStore(
                PreferenceDataStoreFactory.create(
                    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
                    scope = scope,
                ) { File(tmp.root, "settings.preferences_pb") },
            )
            val lock = ParentalLock(store, ChannelEdits(db, overlay), overlay, scope) { System.currentTimeMillis() }
            val prompter = PinPrompter(lock)
            compose.setContent { LoopholeTheme(AppearanceSettings(language = language, textSize = size)) { PinPromptHost(prompter) } }
            kotlinx.coroutines.runBlocking { lock.setPin("1234"); lock.relock() }
            scope.async { prompter.ask(PinPurpose.UNLOCK) }
            compose.waitUntil(5_000) { compose.onAllNodesWithTag(PIN_OVERLAY_TAG).fetchSemanticsNodes().isNotEmpty() }
            compose.waitForIdle()
            val screen = compose.onNodeWithTag(PIN_OVERLAY_TAG).fetchSemanticsNode()
            val forgot = compose.onNodeWithTag(FORGOT_TAG, useUnmergedTree = true).fetchSemanticsNode()
            val density = compose.density.density
            val bottom = (forgot.positionInRoot.y + forgot.size.height) / density
            val top = forgot.positionInRoot.y / density
            val screenHeight = screen.size.height / density
            assertEquals("$language $size: screen height", 540f, screenHeight, 0.5f)
            assertTrue("$language $size: Forgot PIN ends at ${bottom}dp of ${screenHeight}dp", bottom <= screenHeight - 8f && top >= 0f)
        } finally {
            scope.cancel()
            db.close()
        }
    }

    /** The line that asks the PIN to leave Kids is whole (not cut after its third line) and stays inside the screen. */
    private fun leaveKidsLineFits(language: AppLanguage, size: TextSize) {
        val db = inMemoryDb()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val overlay = ChannelOverlay(db)
            val store = SettingsStore(
                PreferenceDataStoreFactory.create(
                    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
                    scope = scope,
                ) { File(tmp.root, "settings.preferences_pb") },
            )
            val lock = ParentalLock(store, ChannelEdits(db, overlay), overlay, scope) { System.currentTimeMillis() }
            val prompter = PinPrompter(lock)
            compose.setContent { LoopholeTheme(AppearanceSettings(language = language, textSize = size)) { PinPromptHost(prompter) } }
            kotlinx.coroutines.runBlocking { lock.setPin("1234"); lock.relock() }
            lock.kids = true
            scope.async { prompter.ask(PinPurpose.LEAVE_KIDS) }
            compose.waitUntil(5_000) { compose.onAllNodesWithTag(PIN_OVERLAY_TAG).fetchSemanticsNodes().isNotEmpty() }
            compose.waitForIdle()
            val screen = compose.onNodeWithTag(PIN_OVERLAY_TAG).fetchSemanticsNode()
            val title = compose.onNode(androidx.compose.ui.test.hasText(titleText(language)), useUnmergedTree = true).fetchSemanticsNode()
            val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            title.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action!!(layouts)
            assertTrue("$language $size: the line is cut off", !layouts.single().hasVisualOverflow)
            assertTrue("$language $size: the line takes ${layouts.single().lineCount} lines", layouts.single().lineCount <= 3)
            val right = (title.positionInRoot.x + title.size.width)
            assertTrue("$language $size: the line leaves the screen", right <= screen.size.width && title.positionInRoot.x >= 0f)
        } finally {
            scope.cancel()
            db.close()
        }
    }

    private fun titleText(language: AppLanguage): String {
        val context: android.content.Context = androidx.test.core.app.ApplicationProvider.getApplicationContext()
        return context.localized(android.os.LocaleList.forLanguageTags(language.tag)).resources.getString(io.github.loopholetv.R.string.profile_leave_kids_prompt)
    }

    @Test fun leaveKidsGermanNormal() = leaveKidsLineFits(AppLanguage.GERMAN, TextSize.NORMAL)

    @Test fun leaveKidsGermanExtraLarge() = leaveKidsLineFits(AppLanguage.GERMAN, TextSize.EXTRA_LARGE)

    @Test fun leaveKidsDutchNormal() = leaveKidsLineFits(AppLanguage.DUTCH, TextSize.NORMAL)

    @Test fun leaveKidsDutchExtraLarge() = leaveKidsLineFits(AppLanguage.DUTCH, TextSize.EXTRA_LARGE)

    @Test fun leaveKidsPolishNormal() = leaveKidsLineFits(AppLanguage.POLISH, TextSize.NORMAL)

    @Test fun leaveKidsPolishExtraLarge() = leaveKidsLineFits(AppLanguage.POLISH, TextSize.EXTRA_LARGE)

    @Test fun englishNormal() = forgotFits(AppLanguage.ENGLISH, TextSize.NORMAL)

    @Test fun englishExtraLarge() = forgotFits(AppLanguage.ENGLISH, TextSize.EXTRA_LARGE)

    @Test fun germanNormal() = forgotFits(AppLanguage.GERMAN, TextSize.NORMAL)

    @Test fun germanExtraLarge() = forgotFits(AppLanguage.GERMAN, TextSize.EXTRA_LARGE)
}
