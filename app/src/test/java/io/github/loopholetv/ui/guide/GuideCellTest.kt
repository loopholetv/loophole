package io.github.loopholetv.ui.guide

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Dp
import io.github.loopholetv.data.db.ChannelEntity
import io.github.loopholetv.data.settings.AppearanceSettings
import io.github.loopholetv.data.settings.GuideRowHeight
import io.github.loopholetv.data.settings.TextSize
import io.github.loopholetv.ui.theme.LoopholeTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-xhdpi")
// Real text measurement, so the name's height follows its font size.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GuideCellTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val channel = ChannelEntity(
        id = 1, playlistId = 1, key = "k1", number = 101, name = "News", streamUrl = "http://x/1",
        logo = null, groupTitle = "News", groupOrder = 0, sortOrder = 0, tvgId = null, tvgName = null,
        userAgent = null, referrer = null, catchupType = null, catchupDays = null, catchupSource = null,
        epgChannelId = "e1",
    )

    @Test fun extraLargeTextFitsGuideRow() {
        var row: Dp? = null
        compose.setContent {
            Column {
                LoopholeTheme(AppearanceSettings(textSize = TextSize.EXTRA_LARGE, rowHeight = GuideRowHeight.COMPACT)) {
                    val style = rememberGuideCellStyle()
                    row = style.rowHeight
                    Box(Modifier.height(style.rowHeight)) {
                        ChannelCell(channel, favourite = false, catchup = false, style = style, modifier = Modifier)
                    }
                }
                // The same cell at the normal sizes, to show the larger text did reach the cell.
                LoopholeTheme {
                    val style = rememberGuideCellStyle()
                    Box(Modifier.height(style.rowHeight)) {
                        ChannelCell(channel.copy(name = "Sport"), favourite = false, catchup = false, style = style, modifier = Modifier)
                    }
                }
            }
        }
        compose.waitForIdle()
        val name = layoutOf("News")
        val normal = layoutOf("Sport")
        val rowPx = with(name.layoutInput.density) { row!!.toPx() }
        // The name's own laid-out text, not its node (the row caps the node's height). Short names,
        // so the one line fits across too and an overflow can only be the height.
        assertFalse("name overflows a row of $row", name.didOverflowHeight)
        assertTrue("name ${name.multiParagraph.height} px in a row of $rowPx px", name.multiParagraph.height <= rowPx)
        assertTrue("name cut to ${name.size.height} px", name.size.height.toFloat() >= name.multiParagraph.height)
        assertTrue(
            "name ${name.multiParagraph.height} px, at normal ${normal.multiParagraph.height} px",
            name.multiParagraph.height > normal.multiParagraph.height,
        )
    }

    private fun setCell(settings: AppearanceSettings) {
        compose.setContent {
            LoopholeTheme(settings) {
                val style = rememberGuideCellStyle()
                Box(Modifier.height(style.rowHeight)) {
                    ChannelCell(channel.copy(logo = "http://x/logo.png"), favourite = false, catchup = false, style = style, modifier = Modifier)
                }
            }
        }
        compose.waitForIdle()
    }

    @Test fun defaultsShowNumberAndLogo() {
        setCell(AppearanceSettings())
        compose.onAllNodesWithText("101").assertCountEquals(1)
        compose.onAllNodesWithTag("channelLogo").assertCountEquals(1)
    }

    @Test fun numbersOffHidesTheNumber() {
        setCell(AppearanceSettings(showNumbers = false))
        compose.onAllNodesWithText("101").assertCountEquals(0)
        compose.onAllNodesWithTag("channelLogo").assertCountEquals(1)
        compose.onNodeWithText("News").assertExists()
    }

    @Test fun logosOffHidesTheLogo() {
        setCell(AppearanceSettings(showLogos = false))
        compose.onAllNodesWithTag("channelLogo").assertCountEquals(0)
        compose.onAllNodesWithText("101").assertCountEquals(1)
    }

    @Test fun bothOffStillShowsTheName() {
        setCell(AppearanceSettings(showLogos = false, showNumbers = false))
        compose.onAllNodesWithText("101").assertCountEquals(0)
        compose.onAllNodesWithTag("channelLogo").assertCountEquals(0)
        compose.onNodeWithText("News").assertExists()
    }

    private fun layoutOf(text: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(text).fetchSemanticsNode().config
            .getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
        return results.single()
    }
}
