package io.github.loopholetv.ui.recordings

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import io.github.loopholetv.record.RecordPrompt
import io.github.loopholetv.record.Use
import io.github.loopholetv.ui.theme.LoopholeTheme
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The stream-conflict questions: what a Kids profile is shown. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-mdpi")
class KidsPromptCardsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val holds = RecordPrompt.HoldsStream(1, "Film", Instant.parse("2026-12-01T20:00:00Z"), null, false)
    private val warning = RecordPrompt.Warning(1, "Film4", "The Thing", Use.PLAYER, 30)

    private fun has(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    @Test fun theHoldsStreamQuestionOffersNoStopInKids() {
        val answers = mutableListOf<String>()
        compose.setContent {
            LoopholeTheme { HoldsStreamDialog(holds, onStop = { answers += "stop" }, onCancel = { answers += "cancel" }, canStop = false) }
        }
        compose.waitForIdle()
        assertTrue(!has("Stop recording"))
        compose.onNode(hasText("Cancel")).press()
        assertEquals(listOf("cancel"), answers)
    }

    @Test fun theHoldsStreamQuestionStillOffersStopOtherwise() {
        compose.setContent { LoopholeTheme { HoldsStreamDialog(holds, onStop = {}, onCancel = {}) } }
        compose.waitForIdle()
        assertTrue(has("Stop recording") && has("Cancel"))
    }

    @Test fun theWarningOffersNoKeepWatchingInKids() {
        val answers = mutableListOf<String>()
        compose.setContent {
            LoopholeTheme { RecordWarningCard(warning, onKeep = { answers += "keep" }, onSwitch = { answers += "switch" }, canSkip = false) }
        }
        compose.waitForIdle()
        assertTrue(!has("Keep watching"))
        compose.onNode(hasText("Switch now")).press()
        assertEquals(listOf("switch"), answers)
    }

    @Test fun theWarningStillOffersBothOtherwise() {
        compose.setContent { LoopholeTheme { RecordWarningCard(warning, onKeep = {}, onSwitch = {}) } }
        compose.waitForIdle()
        assertTrue(has("Keep watching") && has("Switch now"))
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.press() =
        performKeyInput { pressKey(androidx.compose.ui.input.key.Key.DirectionCenter) }
}
