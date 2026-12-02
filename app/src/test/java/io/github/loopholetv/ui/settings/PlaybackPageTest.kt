package io.github.loopholetv.ui.settings

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import io.github.loopholetv.R
import io.github.loopholetv.data.db.LockCounts
import io.github.loopholetv.data.settings.AppLanguage
import io.github.loopholetv.data.settings.AppSettings
import io.github.loopholetv.data.settings.AppearanceSettings
import io.github.loopholetv.ui.theme.LoopholeTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PlaybackPageTest {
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

    @Test fun focusSurvivesALanguageSwitch() {
        val vm = vm(MutableStateFlow(AppSettings()))
        var language by mutableStateOf(AppLanguage.FOLLOW_TV)
        compose.setContent {
            LoopholeTheme(AppearanceSettings(language = language)) {
                val ui by vm.state.collectAsState()
                PlaybackPage(ui, vm, focusKey = null, onFocusConsumed = {}, pipSupported = false)
            }
        }
        compose.waitForIdle()
        // Found by the tag the page derives from the label's id: a page keyed on the label's text would carry another tag.
        val buffer = playbackRowKey(R.string.settings_playback_buffer)
        assertEquals("pb:${R.string.settings_playback_buffer}", buffer)
        compose.onNodeWithTag(buffer).assertIsFocused()

        language = AppLanguage.GERMAN
        compose.waitForIdle()
        compose.onNodeWithTag(buffer).assertIsFocused()
    }
}
