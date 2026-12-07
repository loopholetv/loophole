package io.github.loopholetv.ui.nav

import androidx.compose.foundation.layout.Box
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import io.github.loopholetv.data.db.ChannelScope
import io.github.loopholetv.data.db.toArg
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The back stack never holds two player entries, whichever way the grid is entered and left. */
@RunWith(RobolectricTestRunner::class)
class AppNavMultiviewTest {
    @get:Rule val compose = createComposeRule()

    private lateinit var nav: NavHostController

    private fun start() {
        compose.setContent {
            nav = rememberNavController()
            NavHost(nav, startDestination = Routes.GUIDE) {
                composable(Routes.GUIDE) { Box {} }
                composable(Routes.PLAYER, arguments = Routes.playerArguments) { Box {} }
                composable(Routes.MULTIVIEW, arguments = Routes.multiviewArguments) { Box {} }
                composable(Routes.SEARCH) { Box {} }
                composable(Routes.SETTINGS) { Box {} }
                composable(Routes.RECORDING_PLAYER, arguments = Routes.recordingPlayerArguments) { Box {} }
            }
        }
        compose.waitForIdle()
    }

    private fun run(block: () -> Unit) {
        compose.runOnUiThread(block)
        compose.waitForIdle()
    }

    private val routes: List<String?> get() = nav.currentBackStack.value.map { it.destination.route }.filter { it != null && it != "" && !it.startsWith("graph") && it.isNotBlank() }
    private val playerEntries get() = nav.currentBackStack.value.count { it.destination.route == Routes.PLAYER }

    private fun enterGridFromAPlayer(channel: Long = 1, scope: ChannelScope = ChannelScope.All) {
        run { nav.navigate(Routes.player(channel, scope)) }
        run { nav.openMultiview(channel, scope) }
        assertEquals(Routes.MULTIVIEW, nav.currentDestination?.route)
        assertEquals(1, playerEntries)
    }

    @Test fun neverTwoPlayerEntriesAcrossEnterAndLeave() {
        start()
        enterGridFromAPlayer()
        // Leave on another channel: the player entry is replaced, not stacked.
        run { nav.leaveMultiview(3, ChannelScope.All) }
        assertEquals(Routes.PLAYER, nav.currentDestination?.route)
        assertEquals(3L, nav.currentBackStackEntry?.arguments?.getLong(Routes.ARG_CHANNEL_ID))
        assertEquals(1, playerEntries)
        assertEquals(listOf(Routes.GUIDE, Routes.PLAYER), routes)
        // And again: enter, leave.
        run { nav.openMultiview(3, ChannelScope.All) }
        run { nav.leaveMultiview(3, ChannelScope.All) }
        assertEquals(1, playerEntries)
        assertEquals(listOf(Routes.GUIDE, Routes.PLAYER), routes)
    }

    @Test fun enteringTwiceQuicklyStacksOneGrid() {
        start()
        run { nav.navigate(Routes.player(1, ChannelScope.All)) }
        run {
            nav.openMultiview(1, ChannelScope.All)
            nav.openMultiview(1, ChannelScope.All)
        }
        assertEquals(1, nav.currentBackStack.value.count { it.destination.route == Routes.MULTIVIEW })
    }

    @Test fun leavingKeepsTheScopeOfTheEnteringPlayer() {
        start()
        val scope = ChannelScope.Group(7, "News")
        enterGridFromAPlayer(2, scope)
        run { nav.leaveMultiview(2, scope) }
        assertEquals(scope.toArg(), nav.currentBackStackEntry?.arguments?.getString(Routes.ARG_SCOPE))
    }

    @Test fun exitToTheGuideLeavesNothingUnderIt() {
        start()
        enterGridFromAPlayer()
        run { nav.returnToGuide() }
        assertEquals(Routes.GUIDE, nav.currentDestination?.route)
        assertEquals(0, playerEntries)
        assertEquals(listOf(Routes.GUIDE), routes)
    }

    @Test fun existingPopUpToPlayerCallsStillWork() {
        start()
        // Search from the player (here: from the full-screen state of the grid) takes the player and the grid with it.
        enterGridFromAPlayer()
        run { nav.navigate(Routes.SEARCH, searchFromPlayerOptions()) }
        assertEquals(listOf(Routes.GUIDE, Routes.SEARCH), routes)
        // A handover to a recording does the same.
        run { nav.popBackStack() }
        enterGridFromAPlayer()
        run { nav.navigate(Routes.recordingPlayer(9, live = true), handoverToRecordingOptions()) }
        assertEquals(0, playerEntries)
        assertEquals(Routes.RECORDING_PLAYER, nav.currentDestination?.route)
        assertEquals(0, nav.currentBackStack.value.count { it.destination.route == Routes.MULTIVIEW })
    }

    @Test fun aChannelOpenedWhileTheGridShowsReplacesBothUnderIt() {
        start()
        enterGridFromAPlayer()
        val here = nav.currentDestination?.route
        run { nav.navigate(Routes.player(5, ChannelScope.All), openChannelOptions(here)) }
        assertEquals(1, playerEntries)
        assertEquals(listOf(Routes.GUIDE, Routes.PLAYER), routes)
        assertEquals(5L, nav.currentBackStackEntry?.arguments?.getLong(Routes.ARG_CHANNEL_ID))
        // From anywhere else it is the plain single-top navigation of before.
        run { nav.navigate(Routes.player(6, ChannelScope.All), openChannelOptions(nav.currentDestination?.route)) }
        assertEquals(1, playerEntries)
    }

    @Test fun aChannelOpenedFromOutsideWithAnOverlayOverTheGridReplacesTheGrid() {
        start()
        enterGridFromAPlayer()
        // Settings (an overlay) is open over the grid when a reminder or a failed take-over opens a channel.
        run { nav.navigate(Routes.settings()) }
        assertEquals(Routes.SETTINGS, nav.currentDestination?.route)
        run { nav.openChannelOverEverything(5) }
        assertEquals(Routes.PLAYER, nav.currentDestination?.route)
        assertEquals(1, playerEntries)
        assertEquals(0, nav.currentBackStack.value.count { it.destination.route == Routes.MULTIVIEW })
        assertEquals(0, nav.currentBackStack.value.count { it.destination.route == Routes.SETTINGS })
        assertEquals(listOf(Routes.GUIDE, Routes.PLAYER), routes)
        assertEquals(5L, nav.currentBackStackEntry?.arguments?.getLong(Routes.ARG_CHANNEL_ID))
    }

    @Test fun aChannelOpenedFromOutsideWithAnOverlayOverThePlayerLeavesOnePlayer() {
        start()
        run { nav.navigate(Routes.player(1, ChannelScope.All)) }
        run { nav.navigate(Routes.settings()) }
        assertEquals(Routes.SETTINGS, nav.currentDestination?.route)
        // The take-failed site: no grid anywhere.
        run { nav.openChannelOverEverything(4) }
        assertEquals(Routes.PLAYER, nav.currentDestination?.route)
        assertEquals(4L, nav.currentBackStackEntry?.arguments?.getLong(Routes.ARG_CHANNEL_ID))
        assertEquals(1, playerEntries)
        assertEquals(0, nav.currentBackStack.value.count { it.destination.route == Routes.SETTINGS })
    }

    @Test fun aChannelOpenedFromOutsideOverTheGridItselfReplacesTheGrid() {
        start()
        enterGridFromAPlayer()
        run { nav.openChannelOverEverything(6) }
        assertEquals(1, playerEntries)
        assertEquals(listOf(Routes.GUIDE, Routes.PLAYER), routes)
    }

    @Test fun aChannelOpenedFromOutsideOverTheGuideIsThePlainNavigation() {
        start()
        run { nav.openChannelOverEverything(7) }
        assertEquals(listOf(Routes.GUIDE, Routes.PLAYER), routes)
    }

    @Test fun multiviewRouteArgumentsRoundTrip() {
        assertEquals("multiview/12", Routes.multiview(12, ChannelScope.All))
        val scope = ChannelScope.Group(3, "News/World")
        assertTrue(Routes.multiview(12, scope).startsWith("multiview/12?scope="))
    }
}
