package io.github.loopholetv.ui.search

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.loopholetv.data.vod.FilmCard
import io.github.loopholetv.data.vod.ShowCard
import io.github.loopholetv.ui.guide.GuideFormat
import io.github.loopholetv.data.db.ChannelEntity
import io.github.loopholetv.data.db.ProgrammeEntity
import io.github.loopholetv.data.db.ProgrammeHit
import io.github.loopholetv.data.settings.AppearanceSettings
import io.github.loopholetv.ui.theme.LoopholeTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class SearchResultsContentTest {
    @get:Rule val compose = createComposeRule()

    @Test fun filmAndShowResultsShowTheirBadge() {
        val ui = SearchUi.Results(
            channels = emptyList(),
            programmes = emptyList(),
            films = listOf(FilmCard(1, "f1", "Heat", null, "4K"), FilmCard(1, "f2", "Ronin", null)),
            shows = listOf(ShowCard(1, "s1", "The Office", null, null, "FHD")),
        )
        val requesters = HashMap<String, FocusRequester>()
        compose.setContent {
            Column {
                ResultsContent(
                    ui, Instant.EPOCH, GuideFormat(true, ZoneOffset.UTC, Locale.ENGLISH),
                    { requesters.getOrPut(it) { FocusRequester() } },
                    {}, {}, {}, {}, {}, {},
                )
            }
        }

        compose.onNodeWithText("4K", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("FHD", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Ronin", useUnmergedTree = true).assertExists()
    }

    private val channel = ChannelEntity(
        playlistId = 1, key = "k", number = 7, name = "News One", streamUrl = "u", logo = null,
        groupTitle = "g", groupOrder = 0, sortOrder = 0, tvgId = null, tvgName = null, userAgent = null,
        referrer = null, catchupType = null, catchupDays = null, catchupSource = null, epgChannelId = null,
    )
    private val hit = ProgrammeHit(
        ProgrammeEntity(
            epgChannelId = "e", start = Instant.EPOCH, stop = Instant.EPOCH.plusSeconds(1800),
            title = "Evening Show", subTitle = null, description = null, category = null, generation = 1,
        ),
        channelId = 1, channelName = "News One", channelNumber = 7, channelLogo = null, shiftMinutes = 0,
    )

    private fun show(appearance: AppearanceSettings) {
        val ui = SearchUi.Results(channels = listOf(channel), programmes = listOf(hit))
        val requesters = HashMap<String, FocusRequester>()
        compose.setContent {
            LoopholeTheme(appearance) {
                Column {
                    ResultsContent(
                        ui, Instant.EPOCH.plusSeconds(86_400), GuideFormat(true, ZoneOffset.UTC, Locale.ENGLISH),
                        { requesters.getOrPut(it) { FocusRequester() } },
                        {}, {}, {}, {}, {}, {},
                    )
                }
            }
        }
    }

    @Test fun numbersOffHidesTheNumberOnChannelAndProgrammeResults() {
        show(AppearanceSettings(showNumbers = false, showLogos = false))

        compose.onNodeWithText("7", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("7  News One", substring = true, useUnmergedTree = true).assertDoesNotExist()
        compose.onAllNodesWithText("News One", substring = true, useUnmergedTree = true).assertCountEquals(2)
    }

    @Test fun numbersOnKeepsTheNumberOnChannelAndProgrammeResults() {
        show(AppearanceSettings())

        compose.onNodeWithText("7", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("7  News One", substring = true, useUnmergedTree = true).assertExists()
    }
}
