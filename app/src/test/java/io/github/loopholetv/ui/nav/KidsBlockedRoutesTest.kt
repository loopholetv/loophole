package io.github.loopholetv.ui.nav

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import io.github.loopholetv.data.db.ChannelScope
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** What a Kids profile cannot reach, and how a screen it may not be on closes. */
@RunWith(RobolectricTestRunner::class)
class KidsBlockedRoutesTest {
    @get:Rule val compose = createComposeRule()

    private lateinit var nav: NavHostController
    private val kids = mutableStateOf(false)

    private val blocked = listOf(
        Routes.SETTINGS, Routes.TVS, Routes.PHONE_SETUP, Routes.BACKUP, Routes.RESTORE, Routes.PLAYLIST_FORM,
        Routes.SETUP_COPY_FROM, Routes.SETUP_PHONE, Routes.ONBOARDING, Routes.RECORDINGS, Routes.RECORDING_PLAYER,
    )

    private fun start(startDestination: String = Routes.GUIDE, guarded: Boolean = true) {
        compose.setContent {
            nav = rememberNavController()
            if (guarded) KidsRouteGuard(nav, kids.value)
            NavHost(nav, startDestination = startDestination) {
                composable(Routes.GUIDE) { Box {} }
                composable(Routes.PLAYER, arguments = Routes.playerArguments) { Box {} }
                composable(Routes.MOVIES) { Box {} }
                composable(Routes.SEARCH) { Box {} }
                composable(Routes.PROFILE_PICKER) { Box {} }
                composable(Routes.SETTINGS, arguments = Routes.settingsArguments) { Box {} }
                composable(Routes.RECORDING_PLAYER, arguments = Routes.recordingPlayerArguments) { Box {} }
                for (route in blocked - Routes.SETTINGS - Routes.RECORDING_PLAYER) composable(route) { Box {} }
            }
        }
        compose.waitForIdle()
    }

    private fun appNav(): String =
        listOf("src/main/java", "app/src/main/java").map(::File).first { it.isDirectory }
            .resolve("io/github/loopholetv/ui/nav/AppNav.kt").readText()

    private fun run(block: () -> Unit) {
        compose.runOnUiThread(block)
        compose.waitForIdle()
    }

    private val stack: List<String> get() = nav.currentBackStack.value.mapNotNull { it.destination.route }
        .filter { it.isNotBlank() && !it.startsWith("graph") }

    private fun concrete(route: String): String = when (route) {
        Routes.SETTINGS -> Routes.settings()
        Routes.RECORDING_PLAYER -> Routes.recordingPlayer(1)
        else -> route
    }

    @Test fun kidsBlockedRoutesAllPop() {
        assertEquals(11, blocked.size)
        kids.value = true
        start()
        for (route in blocked) {
            run { nav.navigate(Routes.MOVIES) }
            run { nav.navigate(concrete(route)) }
            assertEquals("$route ends on the guide", Routes.GUIDE, nav.currentDestination?.route)
            assertEquals(listOf(Routes.GUIDE), stack)
        }
    }

    @Test fun aBlockedFirstScreenGivesWayToTheGuide() {
        kids.value = true
        start(startDestination = Routes.ONBOARDING)
        assertEquals(Routes.GUIDE, nav.currentDestination?.route)
        assertEquals(listOf(Routes.GUIDE), stack)
    }

    @Test fun startingKidsUnderASettingsScreenClosesIt() {
        start()
        run { nav.navigate(Routes.settings()) }
        assertEquals(Routes.SETTINGS, nav.currentDestination?.route)
        run { kids.value = true }
        assertEquals(Routes.GUIDE, nav.currentDestination?.route)
    }

    @Test fun nonKidsRoutesAreUntouched() {
        kids.value = true
        start()
        run { nav.navigate(Routes.MOVIES) }
        run { nav.navigate(Routes.SEARCH) }
        run { nav.navigate(Routes.player(1, ChannelScope.All)) }
        assertEquals(Routes.PLAYER, nav.currentDestination?.route)
        assertEquals(listOf(Routes.GUIDE, Routes.MOVIES, Routes.SEARCH, Routes.PLAYER), stack)
        for (route in listOf(
            Routes.GUIDE, Routes.PLAYER, Routes.MOVIES, Routes.SERIES, Routes.SEARCH, Routes.FILM, Routes.SHOW, Routes.MULTIVIEW,
            Routes.VOD_PLAYER, Routes.CAST_FOLLOW, Routes.PROFILE_PICKER, null,
        )) {
            assertFalse("$route", kidsBlocked(route))
        }
        for (route in blocked) assertTrue(route, kidsBlocked(route))
    }

    @Test fun theGuardDoesNothingOutsideKids() {
        start()
        run { nav.navigate(Routes.settings()) }
        assertEquals(Routes.SETTINGS, nav.currentDestination?.route)
        run { nav.navigate(Routes.RECORDINGS) }
        assertEquals(Routes.RECORDINGS, nav.currentDestination?.route)
    }

    @Test fun navigateUnlessKidsDoesNothingInKidsAndNavigatesOtherwise() {
        start(guarded = false)
        run { nav.navigateUnlessKids(true, Routes.settings()) }
        assertEquals(Routes.GUIDE, nav.currentDestination?.route)
        run { nav.navigateUnlessKids(false, Routes.settings()) }
        assertEquals(Routes.SETTINGS, nav.currentDestination?.route)
    }

    @Test fun everyWayIntoSettingsGoesThroughTheKidsCheck() {
        // The guide's shortcut, the player's menu, Multiview and "Set up storage" all open Settings from AppNav.
        val source = appNav()
        val opens = Regex("""navController\.navigate\(Routes\.settings\(""").findAll(source).count()
        val guarded = Regex("""navController\.navigateUnlessKids\(kidsNow, Routes\.settings\(""").findAll(source).count()
        assertEquals("a settings navigation outside the Kids check", 0, opens)
        assertEquals(4, guarded)
    }

    @Test fun theRecordingHandoverIsDroppedInKidsBeforeItNavigates() {
        val source = appNav()
        val handover = source.substringAfter("coordinator.consumeHandover()")
        assertTrue("the handover is dropped in Kids before it navigates", handover.indexOf("if (kidsNow) return@collect") in 0 until handover.indexOf("recordingPlayer("))
    }

    @Test fun theStreamPromptsAnswerTheKidsWayInKids() {
        val source = appNav()
        assertTrue(
            "Keep watching is mapped for Kids",
            "PromptChoice.KEEP_WATCHING.let { if (kids) it.forKids() else it }" in source,
        )
        assertTrue(
            "Stop recording is mapped for Kids",
            "PromptChoice.STOP_RECORDING.let { if (kids) it.forKids() else it }" in source,
        )
        assertTrue("the warning offers no skip in Kids", "canSkip = !kids" in source)
        assertTrue("the holds-stream dialog offers no stop in Kids", "canStop = !kids" in source)
    }
}
