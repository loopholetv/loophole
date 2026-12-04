package io.github.loopholetv.ui.settings

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import io.github.loopholetv.R
import io.github.loopholetv.data.settings.PauseWindow
import io.github.loopholetv.data.settings.PlaybackSettings
import io.github.loopholetv.record.storage.StorageKind
import io.github.loopholetv.data.db.LockCounts
import io.github.loopholetv.data.settings.AppLanguage
import io.github.loopholetv.data.settings.AppSettings
import io.github.loopholetv.data.settings.AppearanceSettings
import io.github.loopholetv.ui.theme.LoopholeTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PlaybackPageTest {
    @get:Rule val compose = createComposeRule()

    private fun vm(settings: MutableStateFlow<AppSettings>, internalFree: Long? = null) = SettingsViewModel(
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
        internalFreeBytes = { internalFree },
    )

    private fun pauseOn(storage: StorageKind = StorageKind.INTERNAL) =
        AppSettings(recordStorage = storage, playback = PlaybackSettings(pauseLive = true))

    private fun show(vm: SettingsViewModel) = compose.setContent {
        LoopholeTheme(AppearanceSettings()) {
            val ui by vm.state.collectAsState()
            PlaybackPage(ui, vm, focusKey = null, onFocusConsumed = {}, pipSupported = false)
        }
    }

    private fun SemanticsNodeInteraction.requestFocus() = performSemanticsAction(SemanticsActions.RequestFocus)

    private fun exists(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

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

    @Test fun pauseRowsAppearInOrder() {
        show(vm(MutableStateFlow(pauseOn(StorageKind.USB))))
        compose.waitForIdle()
        val labels = listOf("Buffer size", "Pause live TV", "How far back", "Keep the buffer on", "Video decoder")
        val tops = labels.map { compose.onNodeWithText(it).fetchSemanticsNode().positionInRoot.y }
        assertEquals(tops.sorted(), tops)
        assertEquals(tops.size, tops.toSet().size)
    }

    @Test fun howFarBackHiddenWhileOff() {
        val settings = MutableStateFlow(AppSettings())
        show(vm(settings))
        compose.waitForIdle()
        compose.onNodeWithText("Pause live TV").assertExists()
        compose.onNodeWithText("How far back").assertDoesNotExist()
        compose.onNodeWithText("Keep the buffer on").assertDoesNotExist()
        settings.update { it.copy(playback = it.playback.copy(pauseLive = true)) }
        compose.waitForIdle()
        compose.onNodeWithText("How far back").assertExists()
    }

    @Test fun usbOfferedOnlyWithUsbStorage() {
        show(vm(MutableStateFlow(pauseOn(StorageKind.USB))))
        compose.waitForIdle()
        compose.onNodeWithText("Keep the buffer on").requestFocus().performKeyInput { pressKey(Key.DirectionCenter) }
        compose.waitForIdle()
        compose.onNodeWithText("This TV").assertExists()
        compose.onNodeWithText("USB drive").assertExists()
    }

    private fun assertBufferNotOfferedWith(kind: StorageKind) {
        show(vm(MutableStateFlow(pauseOn(kind))))
        compose.waitForIdle()
        compose.onNodeWithText("Keep the buffer on").assertDoesNotExist()
        compose.onNodeWithText("How far back").assertExists()
    }

    @Test fun networkFolderNeverOffersTheBuffer() = assertBufferNotOfferedWith(StorageKind.SMB)

    @Test fun nfsFolderNeverOffersTheBuffer() = assertBufferNotOfferedWith(StorageKind.NFS)

    @Test fun thisTvAloneOffersNoChoice() = assertBufferNotOfferedWith(StorageKind.INTERNAL)

    @Test fun costLineShown() {
        show(vm(MutableStateFlow(pauseOn()), internalFree = 3L shl 30))
        compose.waitForIdle()
        assertTrue(exists("About 1.8 GB for 30 minutes at 8 Mbps. Free: 3.0 GB."))
    }

    @Test fun costLineWithoutKnownFreeSpaceHasNoFreeFigure() {
        show(vm(MutableStateFlow(pauseOn())))
        compose.waitForIdle()
        assertTrue(exists("About 1.8 GB for 30 minutes at 8 Mbps."))
        assertFalse(exists("Free:"))
    }

    @Test fun pickingKeepsFocus() {
        val settings = MutableStateFlow(pauseOn())
        show(vm(settings))
        compose.waitForIdle()
        compose.onNodeWithText("How far back").requestFocus().performKeyInput { pressKey(Key.DirectionCenter) }
        compose.waitForIdle()
        compose.onNodeWithText("10 minutes").requestFocus().performKeyInput { pressKey(Key.DirectionCenter) }
        compose.waitForIdle()
        assertEquals(PauseWindow.TEN, settings.value.playback.pauseMinutes)
        compose.onNodeWithText("How far back").assertIsFocused()
    }
}
