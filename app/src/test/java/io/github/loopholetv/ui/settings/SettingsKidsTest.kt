package io.github.loopholetv.ui.settings

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.tv.material3.Text as PlainText
import io.github.loopholetv.ui.profile.LocalProfileKids
import io.github.loopholetv.ui.theme.LoopholeTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Settings in a Kids profile: the screen refuses, and what only Settings reaches stays unreachable. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-mdpi")
class SettingsKidsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val root: File = listOf("src/main/java", "app/src/main/java").map(::File).first { it.isDirectory }

    private fun sources(): Map<String, String> = root.walkTopDown().filter { it.extension == "kt" }
        .associate { it.relativeTo(root).path to it.readText() }

    private fun gate(kids: Boolean, denied: () -> Unit) {
        compose.setContent {
            LoopholeTheme {
                CompositionLocalProvider(LocalProfileKids provides kids) {
                    SettingsLockGate(page = SettingsPage.Sections, onDenied = denied) { PlainText("the settings") }
                }
            }
        }
        compose.waitForIdle()
    }

    @Test fun theSettingsScreenRefusesToOpenInKids() {
        var denied = 0
        gate(kids = true) { denied++ }
        assertEquals("closed once", 1, denied)
        assertTrue(compose.onAllNodesText("the settings").isEmpty())
    }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesText(text: String) =
        onAllNodes(androidx.compose.ui.test.hasText(text)).fetchSemanticsNodes()

    @Test fun theSettingsLockAndUnlockMinutesRowsAreReachedOnlyThroughSettings() {
        val all = sources()
        // The rows live on one page, composed by the settings panel and nothing else.
        val parentalPage = all.filter { (_, text) -> Regex("""\bParentalPage\(""").containsMatchIn(text) }.keys
        assertEquals(setOf("io/github/loopholetv/ui/settings/ParentalPage.kt", "io/github/loopholetv/ui/settings/SettingsPanel.kt"), parentalPage)
        // The panel is composed in one place: the Settings destination, behind the Kids check.
        val panel = all.filter { (path, text) -> !path.endsWith("SettingsPanel.kt") && Regex("""\bSettingsPanel\(""").containsMatchIn(text) }.keys
        assertEquals(setOf("io/github/loopholetv/ui/nav/AppNav.kt"), panel)
        val nav = all.getValue("io/github/loopholetv/ui/nav/AppNav.kt")
        val route = nav.substringAfter("appDialog(\n                Routes.SETTINGS,")
        assertTrue(route.indexOf("SettingsLockGate(") in 0 until route.indexOf("SettingsPanel("))
        // The gate and the panel both refuse in Kids.
        assertTrue("LocalProfileKids" in all.getValue("io/github/loopholetv/ui/settings/ParentalPage.kt"))
        assertTrue("LocalProfileKids" in all.getValue("io/github/loopholetv/ui/settings/SettingsPanel.kt"))
        // And nothing else writes those two fields.
        val writers = all.filter { (_, text) -> "settingsLock = " in text || "unlockMinutes = m" in text }.keys
            .filterNot { it.contains("/data/") || it.contains("backup") || it.contains("setup/") || it.contains("phone/") }
        assertEquals(listOf("io/github/loopholetv/ui/settings/ParentalPage.kt"), writers.sorted())
    }

    @Test fun everyOtherEntryToTheSettingsRouteIsGuardedByTheKidsCheckOrTheScreen() {
        val nav = sources().getValue("io/github/loopholetv/ui/nav/AppNav.kt")
        assertFalse("an unguarded way in", Regex("""navController\.navigate\(Routes\.settings""").containsMatchIn(nav))
    }
}
