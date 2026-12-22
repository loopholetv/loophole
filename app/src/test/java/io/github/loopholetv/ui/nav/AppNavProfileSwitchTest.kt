package io.github.loopholetv.ui.nav

import androidx.compose.foundation.layout.Box
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import io.github.loopholetv.data.db.ChannelScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The back stack around a profile switch made from the side menu. */
@RunWith(RobolectricTestRunner::class)
class AppNavProfileSwitchTest {
    @get:Rule val compose = createComposeRule()

    private lateinit var nav: NavHostController

    private fun start() {
        compose.setContent {
            nav = rememberNavController()
            NavHost(nav, startDestination = Routes.GUIDE) {
                composable(Routes.GUIDE) { Box {} }
                composable(Routes.PROFILE_PICKER) { Box {} }
                composable(Routes.PLAYER, arguments = Routes.playerArguments) { Box {} }
                composable(Routes.MULTIVIEW, arguments = Routes.multiviewArguments) { Box {} }
                composable(Routes.MOVIES) { Box {} }
                composable(Routes.SERIES) { Box {} }
                composable(Routes.SEARCH) { Box {} }
                composable(Routes.FILM, arguments = Routes.vodPageArguments) { Box {} }
                composable(Routes.SHOW, arguments = Routes.vodPageArguments) { Box {} }
            }
        }
        compose.waitForIdle()
    }

    private fun run(block: () -> Unit) {
        compose.runOnUiThread(block)
        compose.waitForIdle()
    }

    private val routes: List<String> get() = nav.currentBackStack.value.mapNotNull { it.destination.route }
        .filter { it.isNotBlank() && !it.startsWith("graph") }

    @Test fun theMenuItemOpensThePickerAndBackReturnsToTheGuide() {
        start()
        run { nav.navigate(Routes.PROFILE_PICKER) { launchSingleTop = true } }
        assertEquals(Routes.PROFILE_PICKER, nav.currentDestination?.route)
        assertTrue("the guide is under it", nav.previousBackStackEntry?.destination?.route == Routes.GUIDE)
        run { nav.popBackStack() }
        assertEquals(Routes.GUIDE, nav.currentDestination?.route)
        assertEquals(listOf(Routes.GUIDE), routes)
    }

    @Test fun aSwitchLeavesOnlyTheGuide() {
        start()
        run { nav.navigate(Routes.MOVIES) }
        run { nav.navigate(Routes.film(1, "f")) }
        run { nav.navigate(Routes.SEARCH) }
        run { nav.navigate(Routes.player(1, ChannelScope.All)) }
        run { nav.openMultiview(1, ChannelScope.All) }
        run { nav.navigate(Routes.PROFILE_PICKER) }
        run { nav.landOnGuideAfterSwitch() }
        assertEquals(Routes.GUIDE, nav.currentDestination?.route)
        assertEquals(listOf(Routes.GUIDE), routes)
    }

    @Test fun theSwitchModeIsOnlyWhenThePickerOpenedOverTheGuide() {
        start()
        run { nav.navigate(Routes.PROFILE_PICKER) }
        assertTrue("from the side menu", nav.pickerIsOverGuide())
        // The first screen of the app has nothing under it.
        run { nav.navigate(Routes.PROFILE_PICKER) { popUpTo(nav.graph.id) { inclusive = true } } }
        assertTrue("a stack of the picker alone is the first start", !nav.pickerIsOverGuide())
        run { nav.navigate(Routes.SEARCH) }
        run { nav.navigate(Routes.PROFILE_PICKER) }
        assertTrue("over another screen it is not the menu's", !nav.pickerIsOverGuide())
    }

    @Test fun landingOnTheGuideActsOnlyFromThePickerPage() {
        start()
        run { nav.navigate(Routes.SERIES) }
        run { nav.landOnGuideAfterSwitch() }
        assertEquals(Routes.SERIES, nav.currentDestination?.route)
        assertEquals(listOf(Routes.GUIDE, Routes.SERIES), routes)
    }

    @Test fun aProfileChangedUnderTheAppLeavesOnlyTheGuide() {
        start()
        run { nav.navigate(Routes.MOVIES) }
        run { nav.navigate(Routes.film(1, "f")) }
        run { nav.landOnGuideAfterProfileChange() }
        assertEquals(Routes.GUIDE, nav.currentDestination?.route)
        assertEquals(listOf(Routes.GUIDE), routes)
    }

    @Test fun aProfileChangeFromThePickerIsLeftToThePicker() {
        start()
        run { nav.navigate(Routes.MOVIES) }
        run { nav.navigate(Routes.PROFILE_PICKER) }
        run { nav.landOnGuideAfterProfileChange() }
        assertEquals(Routes.PROFILE_PICKER, nav.currentDestination?.route)
    }
}
