package io.github.loopholetv.i18n

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.loopholetv.R
import io.github.loopholetv.data.settings.AppLanguage
import io.github.loopholetv.data.settings.AppearanceSettings
import io.github.loopholetv.ui.theme.LoopholeDialog
import io.github.loopholetv.ui.theme.LoopholeTheme
import io.github.loopholetv.ui.theme.appDialog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LanguageSwitchTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private data class Seen(val language: String, val resourcesLanguage: String, val direction: LayoutDirection)

    @Composable
    private fun seen() = Seen(
        LocalConfiguration.current.locales[0].language,
        LocalResources.current.configuration.locales[0].language,
        LocalLayoutDirection.current,
    )

    @Test fun switchAppliesAtOnce() {
        var language by mutableStateOf(AppLanguage.FOLLOW_TV)
        var seen: Seen? = null
        val compositions = mutableSetOf<Any>()
        compose.setContent {
            LoopholeTheme(AppearanceSettings(language = language)) {
                compositions += remember { Any() }
                seen = seen()
            }
        }
        compose.waitForIdle()
        assertEquals(Seen("en", "en", LayoutDirection.Ltr), seen)

        language = AppLanguage.GERMAN
        compose.waitForIdle()
        assertEquals(Seen("de", "de", LayoutDirection.Ltr), seen)

        language = AppLanguage.ARABIC
        compose.waitForIdle()
        assertEquals(Seen("ar", "ar", LayoutDirection.Rtl), seen)

        language = AppLanguage.FOLLOW_TV
        compose.waitForIdle()
        assertEquals(Seen("en", "en", LayoutDirection.Ltr), seen)
        assertEquals("one composition throughout", 1, compositions.size)
    }

    @Test fun switchTranslatesAtOnce() {
        var language by mutableStateOf(AppLanguage.ENGLISH)
        val compositions = mutableSetOf<Any>()
        compose.setContent {
            LoopholeTheme(AppearanceSettings(language = language)) {
                compositions += remember { Any() }
                BasicText(stringResource(R.string.settings_appearance_language), Modifier.testTag("label"))
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("label").assertTextEquals("Language")

        for (target in AppLanguage.entries.filter { it.tag != null && it.tag != "en" }) {
            language = target
            compose.waitForIdle()
            val translated = resourcesFor(target.tag!!).getString(R.string.settings_appearance_language)
            assertNotEquals(target.tag, "Language", translated)
            compose.onNodeWithTag("label").assertTextEquals(translated)
        }
        assertEquals("one composition throughout", 1, compositions.size)
    }

    @Test fun storedCopyNoticeShowsTheLanguagesOwnMonth() {
        val notice = knownMessage("Couldn't open the file. Using the copy from 2 Dec.")
        assertEquals("No se pudo abrir el archivo. Se usa la copia del 2 dic.", notice.resolve(ResourcesTexts(resourcesFor("es"))))
        assertEquals("Couldn't open the file. Using the copy from 2 Dec.", notice.resolve(ResourcesTexts(resourcesFor("en"))))
    }

    @Test fun dialogsFollowTheLanguage() {
        var language by mutableStateOf(AppLanguage.FOLLOW_TV)
        var inDialog: Seen? = null
        var inNavDialog: Seen? = null
        compose.setContent {
            LoopholeTheme(AppearanceSettings(language = language)) {
                LoopholeDialog(onDismissRequest = {}) { inDialog = seen() }
                val nav = rememberNavController()
                NavHost(nav, startDestination = "screen") {
                    composable("screen") { LaunchedEffect(Unit) { nav.navigate("dialog") } }
                    appDialog("dialog") { inNavDialog = seen() }
                }
            }
        }
        compose.waitForIdle()
        assertEquals("en", inDialog?.language)
        assertEquals("en", inNavDialog?.language)

        language = AppLanguage.GERMAN
        compose.waitForIdle()
        assertEquals(Seen("de", "de", LayoutDirection.Ltr), inDialog)
        assertEquals(Seen("de", "de", LayoutDirection.Ltr), inNavDialog)

        language = AppLanguage.ARABIC
        compose.waitForIdle()
        assertEquals(LayoutDirection.Rtl, inDialog?.direction)
        assertEquals(LayoutDirection.Rtl, inNavDialog?.direction)
    }

    @Test fun contextStillReachesTheActivity() {
        var context: Context? = null
        compose.setContent { LoopholeTheme(AppearanceSettings(language = AppLanguage.GERMAN)) { context = LocalContext.current } }
        compose.waitForIdle()
        val c = context!!
        assertEquals("de", c.resources.configuration.locales[0].language)
        var unwrapped: Context = c
        while (unwrapped !is Activity && unwrapped is ContextWrapper) unwrapped = unwrapped.baseContext
        assertSame(compose.activity, unwrapped)
        assertSame(ApplicationProvider.getApplicationContext<Context>(), c.applicationContext)
    }
}
