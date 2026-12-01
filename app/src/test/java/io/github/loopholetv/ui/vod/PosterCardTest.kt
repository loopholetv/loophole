package io.github.loopholetv.ui.vod

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import io.github.loopholetv.ui.theme.LoopholeColors
import io.github.loopholetv.data.settings.AppTheme
import io.github.loopholetv.ui.theme.OverlayColors
import io.github.loopholetv.ui.theme.Palettes
import io.github.loopholetv.ui.theme.ProvideColors
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PosterCardTest {
    @get:Rule val compose = createComposeRule()

    @Test fun nullLogoShowsTitle() {
        compose.setContent {
            PosterCard(title = "Heat", logo = null, subtitle = null, onClick = {}, onLongClick = {})
        }

        compose.onNodeWithText("Heat").assertIsDisplayed()
    }

    @Test fun showsProgressBarWhenFractionSet() {
        compose.setContent {
            PosterCard(title = "Heat", logo = null, subtitle = "S1 E2", fraction = 0.4f, onClick = {}, onLongClick = {})
        }

        compose.onNodeWithTag(POSTER_PROGRESS_TAG, useUnmergedTree = true).assertExists()
        compose.onNodeWithText("S1 E2", useUnmergedTree = true).assertExists()
    }

    @Test fun showsBadgeWhenSet() {
        compose.setContent {
            PosterCard(title = "Heat", logo = null, subtitle = null, badge = "4K", onClick = {}, onLongClick = {})
        }

        compose.onNodeWithTag(POSTER_BADGE_TAG, useUnmergedTree = true).assertExists()
        compose.onNodeWithText("4K", useUnmergedTree = true).assertExists()
    }

    @Test fun noBadgeWithoutOne() {
        compose.setContent {
            PosterCard(title = "Heat", logo = null, subtitle = null, onClick = {}, onLongClick = {})
        }

        compose.onNodeWithTag(POSTER_BADGE_TAG, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun noProgressBarWithoutFraction() {
        compose.setContent {
            PosterCard(title = "Heat", logo = null, subtitle = null, onClick = {}, onLongClick = {})
        }

        compose.onNodeWithTag(POSTER_PROGRESS_TAG, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun programmeCardShowsTitleAndTime() {
        compose.setContent {
            ProgrammeCard(channelLogo = null, title = "Evening News", timeText = "Today, 20:00", onClick = {}, onLongClick = {})
        }

        compose.onNodeWithText("Evening News").assertIsDisplayed()
        compose.onNodeWithText("Today, 20:00").assertIsDisplayed()
    }

    private fun textColour(text: String): Color {
        val result = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode().config
            .getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(result)
        return result.single().layoutInput.style.color
    }

    @Test fun captionAndBadgeStayLegibleOverTheirBlackFillInLight() {
        compose.setContent {
            ProvideColors(Palettes.of(AppTheme.LIGHT)) {
                PosterCard(title = "Heat", logo = null, subtitle = "S1 E2", badge = "4K", locked = true, onClick = {}, onLongClick = {})
            }
        }

        assertEquals(OverlayColors.onBackground, textColour("S1 E2"))
        assertEquals(OverlayColors.onBackground, textColour("4K"))
    }
}
