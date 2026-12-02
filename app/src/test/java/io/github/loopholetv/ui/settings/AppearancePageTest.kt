package io.github.loopholetv.ui.settings

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import io.github.loopholetv.data.db.LockCounts
import io.github.loopholetv.data.settings.AppSettings
import io.github.loopholetv.data.settings.AppLanguage
import io.github.loopholetv.data.settings.AppTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AppearancePageTest {
    @get:Rule val compose = createComposeRule()

    private fun vm(settings: MutableStateFlow<AppSettings>) = SettingsViewModel(
        playlists = flowOf(emptyList()),
        channelCounts = flowOf(emptyMap()),
        epgStatus = { flowOf(null) },
        refreshPlaylist = { _, _ -> error("unused") },
        deletePlaylist = {},
        refreshEpg = { _, _ -> error("unused") },
        stopPlayback = {},
        xtreamEpgUrl = { "" },
        settings = settings,
        updateSettings = { t -> settings.update(t) },
        lockCounts = flowOf(LockCounts(0, 0, 0, 0)),
        removeAllLocks = {},
    )

    private fun show(vm: SettingsViewModel) = compose.setContent {
        val ui by vm.state.collectAsState()
        AppearancePage(ui, vm, focusKey = null, onFocusConsumed = {})
    }

    @Test fun showsDefaults() {
        show(vm(MutableStateFlow(AppSettings())))
        compose.waitForIdle()
        listOf("Dark teal", "Light", "5 seconds").forEach { compose.onNodeWithText(it).assertExists() }
        assertEquals(2, compose.onAllNodesWithTextCount("Normal"))
        assertEquals(2, compose.onAllNodesWithTextCount("On"))
    }

    @Test fun pickingAThemeAppliesIt() {
        val settings = MutableStateFlow(AppSettings())
        val vm = vm(settings)
        show(vm)
        compose.waitForIdle()
        compose.onNodeWithText("Theme").requestFocus().performKeyInput { pressKey(Key.DirectionCenter) }
        compose.waitForIdle()
        listOf("Dark teal", "Slate blue", "Light", "Black").forEach { compose.onNodeWithText(it).assertExists() }
        compose.onNodeWithText("Light").requestFocus().performKeyInput { pressKey(Key.DirectionCenter) }
        compose.waitForIdle()
        assertEquals(AppTheme.LIGHT, vm.state.value.options.appearance.theme)
        compose.onNodeWithText("Theme").assertIsFocused()
    }

    @Test fun languageRowComesFirst() {
        show(vm(MutableStateFlow(AppSettings())))
        compose.waitForIdle()
        val first = compose.onAllNodes(hasClickAction()).onFirst()
        first.assert(hasText("Language")).assert(hasText("Follow the TV"))
        first.assertIsFocused()
    }

    @Test fun languageListUsesOwnNames() {
        show(vm(MutableStateFlow(AppSettings())))
        compose.waitForIdle()
        compose.onNodeWithText("Language").performKeyInput { pressKey(Key.DirectionCenter) }
        compose.waitForIdle()
        // In screen order: a focused item is drawn above the others, which moves it last in the tree.
        val options = compose.onAllNodes(hasClickAction()).fetchSemanticsNodes()
            .sortedBy { it.positionInRoot.y }
            .map { it.config[SemanticsProperties.Text].first().text }
        assertEquals(
            listOf(
                "Follow the TV", "English", "Español", "Français", "Deutsch", "Italiano",
                "Português", "Nederlands", "Polski", "Türkçe", "العربية",
            ),
            options,
        )
    }

    @Test fun pickingALanguageStoresItAndKeepsFocus() {
        val vm = vm(MutableStateFlow(AppSettings()))
        show(vm)
        compose.waitForIdle()
        compose.onNodeWithText("Language").performKeyInput { pressKey(Key.DirectionCenter) }
        compose.waitForIdle()
        compose.onNodeWithText("Deutsch").requestFocus().performKeyInput { pressKey(Key.DirectionCenter) }
        compose.waitForIdle()
        assertEquals(AppLanguage.GERMAN, vm.state.value.options.appearance.language)
        compose.onNodeWithText("Language").assertIsFocused()
    }

    private fun SemanticsNodeInteraction.requestFocus() = performSemanticsAction(SemanticsActions.RequestFocus)

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithTextCount(text: String): Int =
        onAllNodes(hasText(text)).fetchSemanticsNodes().size
}
