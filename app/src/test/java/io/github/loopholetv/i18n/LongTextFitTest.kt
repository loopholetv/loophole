package io.github.loopholetv.i18n

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.loopholetv.data.settings.AppLanguage
import io.github.loopholetv.data.settings.AppearanceSettings
import io.github.loopholetv.data.settings.TextSize
import io.github.loopholetv.ui.setup.PadButton
import io.github.loopholetv.ui.player.QuickValues
import io.github.loopholetv.ui.player.quickEntries
import io.github.loopholetv.ui.player.QuickItem
import io.github.loopholetv.ui.player.QuickTile
import io.github.loopholetv.ui.settings.ActionRow
import io.github.loopholetv.ui.settings.Confirm
import io.github.loopholetv.ui.settings.PillButton
import io.github.loopholetv.ui.settings.ToggleRow
import io.github.loopholetv.ui.setup.PAD_GRID_WIDTH
import io.github.loopholetv.ui.setup.PAD_KEY_WIDTH
import io.github.loopholetv.ui.theme.LoopholeTheme
import io.github.loopholetv.ui.theme.panelAlphas
import io.github.loopholetv.ui.vod.SeasonTabs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The longest translations (German, French, Polish) in the tightest spots, at Normal and Extra
 * large text: nothing is cut off, and nothing leaves its container. Each spot is the real composable
 * in the width it really gets.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w960dp-h540dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LongTextFitTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private class Spot(val key: String, val width: Dp?, val scrolls: Boolean = false, val cutByDesign: Boolean = false, val content: @Composable () -> Unit)

    private class Shown(val language: AppLanguage, val size: TextSize, val spots: List<Spot>)

    private var shown by mutableStateOf(Shown(AppLanguage.ENGLISH, TextSize.NORMAL, emptyList()))
    private var hosted = false

    private val sizes = listOf(TextSize.NORMAL, TextSize.EXTRA_LARGE)

    private fun strings(lang: String) = StringsXml.parse(StringsXml.file(if (lang == "en") "values" else "values-$lang")).strings

    /** Fills the placeholders of a label with a sample number. */
    private fun sample(text: String) = text.replace(Regex("""%(\d+\$)?[ds]"""), "12")

    private fun textNodes(node: SemanticsNode): List<SemanticsNode> =
        (if (SemanticsActions.GetTextLayoutResult in node.config) listOf(node) else emptyList()) + node.children.flatMap(::textNodes)

    /** The node's own size and place: `boundsInRoot` is cut to what its parents show, which would hide an overflow. */
    private fun unclipped(node: SemanticsNode) = Rect(node.positionInRoot, node.size.toSize())

    /** The word a line break falls inside, if any: a break must come after whitespace, a hyphen or a slash. */
    private fun brokenWord(layout: TextLayoutResult): String? {
        val text = layout.layoutInput.text.text
        for (i in 0 until layout.lineCount - 1) {
            val end = layout.getLineEnd(i)
            val before = text.getOrNull(end - 1) ?: continue
            if (!before.isWhitespace() && before != '-' && before != '/' && before != '\u00AD') return text.substring(layout.getLineStart(i), end) + "|" + text.substring(end).take(8)
        }
        return null
    }

    private fun layoutOf(node: SemanticsNode): TextLayoutResult {
        val out = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action!!(out)
        return out.single()
    }

    /** What is wrong with each spot: text that is cut, too many lines, or outside its container. */
    private fun problems(lang: String, size: TextSize, spots: List<Spot>, maxLines: Int = 2): List<String> {
        shown = Shown(AppLanguage.entries.first { it.tag == lang }, size, spots)
        if (!hosted) {
            hosted = true
            compose.setContent {
                val now = shown
                LoopholeTheme(AppearanceSettings(language = now.language, textSize = now.size)) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        now.spots.forEach { s -> Box((s.width?.let { Modifier.width(it) } ?: Modifier).testTag(s.key)) { s.content() } }
                    }
                }
            }
        }
        compose.waitForIdle()
        return buildList {
            for (s in spots) {
                val container = compose.onNodeWithTag(s.key, useUnmergedTree = true).fetchSemanticsNode()
                val box = unclipped(container)
                for (node in textNodes(container)) {
                    val layout = layoutOf(node)
                    val text = layout.layoutInput.text.text
                    val where = "$lang ${size.name} ${s.key}: \"$text\""
                    if (layout.hasVisualOverflow && !s.cutByDesign) add("$where is cut off")
                    brokenWord(layout)?.let { add("$where breaks inside the word \"$it\"") }
                    if (layout.lineCount > maxLines) add("$where takes ${layout.lineCount} lines")
                    val b = unclipped(node)
                    if (!s.scrolls && (b.left < box.left - 0.5f || b.right > box.right + 0.5f || b.bottom > box.bottom + 0.5f || b.top < box.top - 0.5f)) {
                        add("$where is outside its container")
                    }
                }
            }
        }
    }

    private fun labels(lang: String, suffix: String) = strings(lang).filterKeys { it.endsWith(suffix) }.mapValues { sample(it.value) }

    @Test fun longTranslationsFitTightSpots() {
        val found = buildList {
            for (lang in LANGUAGES) for (size in sizes) {
                addAll(pillsFit(lang, size))
                addAll(tabsFit(lang, size))
                addAll(quickTilesFit(lang, size))
                addAll(padKeysFit(lang, size))
                addAll(rowsFit(lang, size))
            }
        }
        assertEquals("", found.joinToString("\n"))
    }

    // The settings panel is the narrowest place a button sits: 35% of the screen, less its padding.
    private val panel = 280.dp

    private fun pillsFit(lang: String, size: TextSize): List<String> {
        val actions = labels(lang, "_action")
        val spots = actions.map { (name, label) -> Spot("pill:$name", panel) { PillButton(label) {} } } +
            actions.map { (name, label) -> Spot("confirm:$name", panel) { Confirm("?", label, {}, {}) } }
        return problems(lang, size, spots)
    }

    private fun tabsFit(lang: String, size: TextSize): List<String> {
        val t = strings(lang)
        val seasons = List(12) { n -> UiText.Raw(t.getValue("vod_season_tab").replace(Regex("""%(\d+\$)?d"""), "${n + 1}")) } + UiText.Raw(t.getValue("vod_other_tab"))
        val selected = FocusRequester()
        return problems(lang, size, listOf(Spot("tabs", 864.dp, scrolls = true) { SeasonTabs(seasons, 0, selected) {} }), maxLines = 1)
    }

    private fun quickTilesFit(lang: String, size: TextSize): List<String> {
        // The tiles as the menu builds them: with their values, and the labels that change with the state.
        val entries = quickEntries(QuickItem.entries, QuickValues()) +
            quickEntries(listOf(QuickItem.FAVOURITE, QuickItem.CAST, QuickItem.RECORD), QuickValues(favourite = true, casting = true, recording = true))
        val spots = entries.mapIndexed { i, entry ->
            Spot("tile:${entry.item}:$i", null) {
                QuickTile(entry = entry, alphas = panelAlphas(AppearanceSettings().panelOpacity), modifier = Modifier, onClick = {})
            }
        }
        return problems(lang, size, spots, maxLines = 3)
    }

    private fun padKeysFit(lang: String, size: TextSize): List<String> {
        val t = strings(lang)
        val keys = listOf("setup_pad_delete_action", "common_ok_action")
        val spots = keys.map { k -> Spot("pad:$k", null) { PadButton(t.getValue(k), highlighted = true, width = PAD_KEY_WIDTH) } } +
            Spot("pad:cancel", null) { PadButton(t.getValue("common_cancel_action"), highlighted = true, minWidth = PAD_KEY_WIDTH) } +
            Spot("pad:forgot", null) { PadButton(t.getValue("parental_forgot_pin_action"), highlighted = true, width = PAD_GRID_WIDTH) } +
            Spot("pad:confirm", null) {
                Column {
                    PadButton(t.getValue("common_remove_action"), highlighted = true)
                    PadButton(t.getValue("common_cancel_action"), highlighted = false)
                }
            }
        return problems(lang, size, spots)
    }

    private fun rowsFit(lang: String, size: TextSize): List<String> {
        val t = strings(lang)
        val spots = listOf("settings_remote_media_keys").map { k -> Spot("toggle:$k", panel) { ToggleRow(t.getValue(k), true, {}) } } +
            Spot("value", panel, cutByDesign = true) { ActionRow("Label", {}, trailing = LONG_VALUE) }
        val found = problems(lang, size, spots, maxLines = 6)
        return found + valueEllipsises(lang)
    }

    private fun valueEllipsises(lang: String): List<String> {
        val node = compose.onNodeWithTag("value", useUnmergedTree = true).fetchSemanticsNode()
        val layout = textNodes(node).map(::layoutOf).single { it.layoutInput.text.text == LONG_VALUE }
        return if (layout.lineCount == 1 && layout.isLineEllipsized(0)) emptyList() else listOf("$lang: a long row value takes ${layout.lineCount} lines instead of one ending in an ellipsis")
    }

    private fun resourceName(id: Int): String = compose.activity.resources.getResourceEntryName(id)

    private companion object {
        val LANGUAGES = listOf("en", "de", "fr", "pl", "es", "it", "pt", "nl", "tr", "ar")

        const val LONG_VALUE = "A value that is far longer than the column it sits in, going on and on and on and on"
    }
}
