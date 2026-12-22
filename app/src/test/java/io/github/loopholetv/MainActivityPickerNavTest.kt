package io.github.loopholetv

import android.content.Intent
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import io.github.loopholetv.data.db.ProfileEntity
import io.github.loopholetv.data.db.addPlaylist
import io.github.loopholetv.data.db.channel
import io.github.loopholetv.data.db.insertChannels
import io.github.loopholetv.player.PlaybackState
import io.github.loopholetv.record.EXTRA_PLAY_CHANNEL
import io.github.loopholetv.record.playChannelExtra
import io.github.loopholetv.setup.HoldReasons
import io.github.loopholetv.data.db.ChannelRef
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The real navigation: the picker is first, a channel asked for waits for the pick, and a recreation never shows it. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-mdpi")
class MainActivityPickerNavTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<LoopholeApp>()

    @After fun settleUi() = settleMainLooper()

    private fun seed(): ChannelRef = runBlocking {
        val c = app.container
        c.parentalReady.await()
        c.db.profileDao().upsert(ProfileEntity("00000000000000aa", "Anna", 1, false, false, 1, "n", 1, null))
        c.profiles.refresh()
        val playlist = c.db.addPlaylist()
        c.db.insertChannels(channel(playlist, "a", 1))
        ChannelRef(playlist, "a")
    }

    private fun until(what: String, check: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < deadline) {
            compose.waitForIdle()
            if (check()) return
            Thread.sleep(50)
        }
        throw AssertionError("timed out waiting for $what")
    }

    private fun shown(text: String) = runCatching { compose.onNodeWithText(text).assertExists() }.isSuccess

    private fun pickAnna() {
        until("the focused first tile") { shown("Anna") }
        compose.onNodeWithText("Main").performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithText("Anna").performKeyInput { pressKey(Key.DirectionCenter) }
    }

    @Test fun aChannelAskedForWaitsForThePickAndOpensAfterIt() {
        val ref = seed()
        val state = app.container.playback.state
        val launch = Intent(app, MainActivity::class.java).putExtra(EXTRA_PLAY_CHANNEL, playChannelExtra(ref))
        ActivityScenario.launch<MainActivity>(launch).use {
            until("the picker") { shown("Who's watching?") }
            assertTrue(app.container.holds.has(HoldReasons.Reason.PICKER))
            Thread.sleep(1_000)
            compose.waitForIdle()
            assertEquals("nothing plays while the picker is up", PlaybackState.Idle, state.value)
            pickAnna()
            until("the channel after the pick") { state.value !is PlaybackState.Idle }
            assertFalse(app.container.holds.has(HoldReasons.Reason.PICKER))
        }
    }

    @Test fun anActivityRecreatedAfterThePickNeverShowsThePicker() {
        seed()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            until("the picker") { shown("Who's watching?") }
            pickAnna()
            until("the picker to be left") { !shown("Who's watching?") }
            scenario.recreate()
            Thread.sleep(1_000)
            compose.waitForIdle()
            assertFalse(shown("Who's watching?"))
            assertFalse(app.container.holds.has(HoldReasons.Reason.PICKER))
        }
    }
}
