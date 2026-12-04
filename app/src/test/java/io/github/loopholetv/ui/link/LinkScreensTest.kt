package io.github.loopholetv.ui.link

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import io.github.loopholetv.cast.CastPeer
import io.github.loopholetv.link.LinkFailure
import io.github.loopholetv.link.LinkState
import io.github.loopholetv.link.LinkView
import io.github.loopholetv.ui.setup.CodePad
import io.github.loopholetv.ui.setup.padKeyTag
import io.github.loopholetv.ui.theme.LoopholeTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-mdpi")
class LinkScreensTest {
    @get:Rule val compose = createComposeRule()

    private class FakeLink : LinkView {
        override val state = MutableStateFlow<LinkState>(LinkState.Idle)
        override val groupTag = MutableStateFlow<String?>(null)
        val codes = mutableListOf<String>()
        var cancels = 0
        override fun start(peer: CastPeer) {}
        override fun submitCode(code: String) { codes += code }
        var shows = 0
        var declines = 0
        override fun showCode() { shows++ }
        override fun decline() {
            declines++
            state.value = LinkState.Idle
        }
        override fun cancel() {
            cancels++
            state.value = LinkState.Idle
        }
    }

    private val link = FakeLink()
    private val inPip = mutableStateOf(false)
    private val under = mutableListOf<Key>()

    private fun showContent(state: LinkState, pad: CodePad = CodePad({}, {})) {
        compose.setContent { LoopholeTheme { LinkContent(state, pad, selfName = "Bedroom") } }
        compose.waitForIdle()
    }

    private fun startOverlay() {
        compose.setContent {
            LoopholeTheme {
                val focus = remember { FocusRequester() }
                LaunchedEffect(Unit) { focus.requestFocus() }
                Box(
                    Modifier.fillMaxSize().testTag(UNDER).focusRequester(focus).focusable()
                        .onKeyEvent { under += it.key; false },
                )
                LinkOverlay(link, selfName = { "Bedroom" }, hidden = inPip.value)
            }
        }
        compose.waitForIdle()
    }

    @Test fun theCodeScreenShowsTheFourDigitsAndThePrompt() {
        showContent(LinkState.ShowingCode("Living room", "4821", leavesGroup = false))
        for (digit in listOf("4", "8", "2", "1")) compose.onNodeWithText(digit).assertIsDisplayed()
        compose.onNodeWithText(
            "Link Living room to Bedroom? They will share favourites and My list, and one phone page will reach both.",
        ).assertIsDisplayed()
        compose.onNodeWithText("This TV will leave its current group.").assertDoesNotExist()
    }

    @Test fun theCodeScreenWarnsWhenTheTvLeavesItsGroup() {
        showContent(LinkState.ShowingCode("Living room", "4821", leavesGroup = true))
        compose.onNodeWithText("This TV will leave its current group.").assertIsDisplayed()
    }

    @Test fun theEntryScreenReusesTheCodePad() {
        val pad = CodePad({}, {})
        showContent(LinkState.EnteringCode("Living room", wrongCodes = 0), pad)
        compose.onNodeWithText("Enter the code shown on Living room").assertIsDisplayed()
        compose.onNodeWithTag(padKeyTag(0)).assertIsDisplayed()
        compose.onNodeWithTag(padKeyTag(12)).assertIsDisplayed()
    }

    @Test fun aWrongCodeSaysHowManyTriesAreLeft() {
        showContent(LinkState.EnteringCode("Living room", wrongCodes = 1))
        compose.onNodeWithText("Wrong code. 2 tries left.").assertIsDisplayed()
    }

    @Test fun resultsReadAsOneLine() {
        showContent(LinkState.Done("Living room"))
        compose.onNodeWithText("Linked with Living room.").assertIsDisplayed()
    }

    @Test fun aFailureSaysWhy() {
        showContent(LinkState.Failed(LinkFailure.WRONG_CODES))
        compose.onNodeWithText("Too many wrong codes. Linking cancelled.").assertIsDisplayed()
    }

    @Test fun overlayTakesTheRemoteAndTypingSubmitsTheCode() {
        startOverlay()
        compose.onNodeWithTag(UNDER).assertIsFocused()
        link.state.value = LinkState.EnteringCode("Living room", 0)
        compose.waitForIdle()
        compose.onNodeWithTag(LINK_OVERLAY_TAG).assertIsFocused()
        compose.onNodeWithTag(LINK_OVERLAY_TAG).performKeyInput {
            pressKey(Key.Seven)
            pressKey(Key.NumPad2)
            pressKey(Key.Nine)
            pressKey(Key.Four)
        }
        compose.waitForIdle()
        assertEquals(listOf("7294"), link.codes)
        assertEquals(0, link.cancels)
        assertEquals("the screen underneath gets none of it", emptyList<Key>(), under)
    }

    @Test fun backCancelsOnTheEntryScreenAndOnTheCodeScreen() {
        startOverlay()
        link.state.value = LinkState.EnteringCode("Living room", 0)
        compose.waitForIdle()
        compose.onNodeWithTag(LINK_OVERLAY_TAG).performKeyInput { pressKey(Key.Back) }
        compose.waitForIdle()
        assertEquals(1, link.cancels)
        compose.onNodeWithTag(LINK_OVERLAY_TAG).assertDoesNotExist()
        compose.onNodeWithTag(UNDER).assertIsFocused()

        link.state.value = LinkState.ShowingCode("Living room", "1234", leavesGroup = false)
        compose.waitForIdle()
        compose.onNodeWithTag(LINK_OVERLAY_TAG).performKeyInput { pressKey(Key.Back) }
        compose.waitForIdle()
        assertEquals(2, link.cancels)
        compose.onNodeWithTag(LINK_OVERLAY_TAG).assertDoesNotExist()
    }

    @Test fun backDeletesADigitBeforeItCancels() {
        startOverlay()
        link.state.value = LinkState.EnteringCode("Living room", 0)
        compose.waitForIdle()
        compose.onNodeWithTag(LINK_OVERLAY_TAG).performKeyInput {
            pressKey(Key.Five)
            pressKey(Key.Back)
        }
        compose.waitForIdle()
        assertEquals("a digit goes first", 0, link.cancels)
    }

    @Test fun okClosesAResult() {
        startOverlay()
        link.state.value = LinkState.Done("Living room")
        compose.waitForIdle()
        compose.onNodeWithText("Linked with Living room.").assertIsDisplayed()
        compose.onNodeWithTag(LINK_OVERLAY_TAG).performKeyInput { pressKey(Key.DirectionCenter) }
        compose.waitForIdle()
        assertEquals(1, link.cancels)
        compose.onNodeWithTag(LINK_OVERLAY_TAG).assertDoesNotExist()
    }

    @Test fun hiddenInPictureInPicture() {
        inPip.value = true
        startOverlay()
        link.state.value = LinkState.ShowingCode("Living room", "4821", leavesGroup = false)
        compose.waitForIdle()
        compose.onNodeWithTag(LINK_OVERLAY_TAG).assertDoesNotExist()
        inPip.value = false
        compose.waitForIdle()
        compose.onNodeWithTag(LINK_OVERLAY_TAG).assertIsDisplayed()
    }

    @Test fun aRequestIsASmallCardWithNoCodeAndNoFullScreen() {
        startOverlay()
        link.state.value = LinkState.Requested("Living room", leavesGroup = true)
        compose.waitForIdle()
        compose.onNodeWithText("Living room wants to link with this TV").assertIsDisplayed()
        compose.onNodeWithText("This TV will leave its current group.").assertIsDisplayed()
        compose.onNodeWithTag(LINK_OVERLAY_TAG).assertDoesNotExist()
        compose.onNodeWithText("Show code").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        assertEquals(1, link.shows)
    }

    @Test fun notNowAndBackDeclineTheRequest() {
        startOverlay()
        link.state.value = LinkState.Requested("Living room", leavesGroup = false)
        compose.waitForIdle()
        compose.onNodeWithText("Not now").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        assertEquals(1, link.declines)
        compose.onNodeWithText("Living room wants to link with this TV").assertDoesNotExist()
    }

    @Test fun anotherTvInAnotherGroupIsSaidOnTheEntryScreen() {
        showContent(LinkState.EnteringCode("Living room", wrongCodes = 0, otherLeaves = true))
        compose.onNodeWithText("That TV is in another group and will leave it. Enter the code again to go on.").assertIsDisplayed()
    }

    private companion object {
        const val UNDER = "under"
    }
}
