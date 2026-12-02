package io.github.loopholetv.ui.settings

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AboutPageTest {
    @get:Rule val compose = createComposeRule()

    @Test fun showsTranslationNote() {
        compose.setContent { AboutPage() }
        compose.waitForIdle()
        compose.onNodeWithText("Translations were made with the help of a machine. Suggest a fix:").assertExists()
        compose.onNodeWithText("https://github.com/loopholetv/loophole/issues").assertExists()
    }
}
