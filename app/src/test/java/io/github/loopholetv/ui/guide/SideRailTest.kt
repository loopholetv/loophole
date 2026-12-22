package io.github.loopholetv.ui.guide

import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import io.github.loopholetv.i18n.EnglishTexts
import io.github.loopholetv.ui.theme.LoopholeTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

class SideRailTest {
    @Test fun railTvLabelIsGuide() {
        assertEquals("Guide", EnglishTexts.get(RailItem.TV.labelRes))
    }

    @Test fun railHasNoMyListAndKeepsRecordings() {
        val labels = RailItem.entries.map { EnglishTexts.get(it.labelRes) }
        assertFalse("My list" in labels)
        assertTrue("Recordings" in labels)
    }

    @Test fun theSwitchItemShowsOnlyWithTwoOrMoreProfiles() {
        assertFalse(RailItem.PROFILE in railItemsFor(films = true, shows = true, pin = true, profiles = false))
        assertFalse(RailItem.PROFILE in railItemsFor(films = true, shows = true, pin = true))
        assertTrue(RailItem.PROFILE in railItemsFor(films = false, shows = false, pin = false, profiles = true))
    }

    @Test fun itSitsAboveSettings() {
        val items = railItemsFor(films = true, shows = true, pin = true, profiles = true)
        assertEquals(RailItem.SETTINGS, items.last())
        assertEquals(RailItem.PROFILE, items[items.size - 2])
    }

    @Test fun withOneProfileTheRailIsUnchanged() {
        assertEquals(
            listOf(RailItem.SEARCH, RailItem.TV, RailItem.MOVIES, RailItem.SERIES, RailItem.TVS, RailItem.RECORDINGS, RailItem.LOCK, RailItem.SETTINGS),
            railItemsFor(films = true, shows = true, pin = true, profiles = false),
        )
        assertEquals(
            listOf(RailItem.SEARCH, RailItem.TV, RailItem.TVS, RailItem.RECORDINGS, RailItem.SETTINGS),
            railItemsFor(films = false, shows = false, pin = false),
        )
    }

    @Test fun theSwitchActionIsNamedInEnglish() {
        assertEquals("Switch profile", EnglishTexts.get(RailItem.PROFILE.labelRes))
    }
}

@RunWith(RobolectricTestRunner::class)
class SideRailProfileItemTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun itShowsTheCurrentAvatar() {
        compose.setContent {
            LoopholeTheme {
                SideRail(
                    items = railItemsFor(films = false, shows = false, pin = false, profiles = true),
                    onSelect = {},
                    onFocused = {},
                    profile = RailProfile(Color(0xFF2563EB), "Anna"),
                )
            }
        }
        compose.onNodeWithContentDescription("Anna profile").assertIsDisplayed()
    }

    @Test fun withNoProfileKnownItShowsItsOwnIcon() {
        compose.setContent {
            LoopholeTheme {
                SideRail(items = railItemsFor(films = false, shows = false, pin = false, profiles = true), onSelect = {}, onFocused = {})
            }
        }
        compose.onNodeWithContentDescription("Switch profile").assertIsDisplayed()
    }
}
