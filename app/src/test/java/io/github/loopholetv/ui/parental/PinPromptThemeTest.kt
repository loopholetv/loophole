package io.github.loopholetv.ui.parental

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.emptyPreferences
import io.github.loopholetv.data.db.inMemoryDb
import io.github.loopholetv.data.parental.ParentalLock
import io.github.loopholetv.data.repo.ChannelEdits
import io.github.loopholetv.data.repo.ChannelOverlay
import io.github.loopholetv.data.settings.AppTheme
import io.github.loopholetv.data.settings.AppearanceSettings
import io.github.loopholetv.data.settings.SettingsStore
import io.github.loopholetv.ui.theme.LoopholeTheme
import io.github.loopholetv.ui.theme.OverlayColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-mdpi")
class PinPromptThemeTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    @Test fun promptReadsTheOverlayPaletteUnderTheLightTheme() {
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
            compose.setContent { LoopholeTheme(AppearanceSettings(theme = AppTheme.LIGHT)) { PinPromptHost(prompter) } }
            kotlinx.coroutines.runBlocking { lock.setPin("1234"); lock.relock() }
            scope.async { prompter.ask(PinPurpose.UNLOCK) }
            compose.waitUntil(5_000) { compose.onAllNodesWithTag(PIN_OVERLAY_TAG).fetchSemanticsNodes().isNotEmpty() }
            val result = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(TITLE_ENTER).fetchSemanticsNode().config
                .getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(result)
            assertEquals(OverlayColors.onBackground, result.single().layoutInput.style.color)
        } finally {
            scope.cancel()
            db.close()
        }
    }
}
