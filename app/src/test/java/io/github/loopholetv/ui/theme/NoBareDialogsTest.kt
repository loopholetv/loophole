package io.github.loopholetv.ui.theme

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every dialog or popup window goes through the theme's wrappers, so each one gets the text scale. */
class NoBareDialogsTest {
    private val root: File = listOf("src/main/java", "app/src/main/java").map(::File).first { it.isDirectory }

    @Test fun onlyThemeDialogsOpenWindows() {
        val sources = root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue("no sources under $root", sources.isNotEmpty())
        val offenders = sources
            .filterNot { it.invariantSeparatorsPath.endsWith("ui/theme/Dialogs.kt") }
            .flatMap { f -> bareWindowUses(f.readText()).map { "${f.relativeTo(root).invariantSeparatorsPath}: $it" } }
        assertEquals(emptyList<String>(), offenders)
    }

    @Test fun theCheckCatchesEveryWayIn() {
        val caught = listOf(
            "import androidx.compose.ui.window.Dialog",
            "import androidx.compose.ui.window.Dialog as Window",
            "import androidx.compose.ui.window.Popup",
            "import androidx.compose.ui.window.*\nfun f() { Dialog(onDismissRequest = {}) {} }",
            "import androidx.compose.ui.window.*\nfun f() { Popup {} }",
            "fun f() { androidx.compose.ui.window.Dialog(onDismissRequest = {}) {} }",
            "fun f() { androidx.compose.ui.window.Popup {} }",
            "import androidx.navigation.compose.dialog",
            "import androidx.navigation.compose.dialog as d",
            "import androidx.navigation.compose.*\nfun g() { dialog(\"route\") {} }",
            "fun g() { androidx.navigation.compose.dialog(\"route\") {} }",
            "fun f() { Popup(alignment = Alignment.Center) {} }",
        )
        for (source in caught) assertTrue(source, bareWindowUses(source).isNotEmpty())
        val fine = listOf(
            "import androidx.compose.ui.window.DialogProperties",
            "import androidx.compose.ui.window.DialogWindowProvider",
            "import androidx.navigation.compose.composable",
            "import androidx.navigation.compose.*\nfun g() { composable(\"a\") {} }",
            "fun f() { LoopholeDialog(onDismissRequest = {}) {} }",
            "fun g() { appDialog(\"route\") {} }",
            "fun f() { ChannelOptionsDialog(\"t\", emptyList()) {} }",
        )
        for (source in fine) assertEquals(source, emptyList<String>(), bareWindowUses(source))
    }

    private companion object {
        val window = Regex("""^\s*import\s+androidx\.compose\.ui\.window\.\*""", RegexOption.MULTILINE)
        val navigation = Regex("""^\s*import\s+androidx\.navigation\.compose\.\*""", RegexOption.MULTILINE)
        val banned = listOf(
            // Direct imports, aliased or not.
            Regex("""^\s*import\s+androidx\.compose\.ui\.window\.(Dialog|Popup)\b""", RegexOption.MULTILINE),
            Regex("""^\s*import\s+androidx\.navigation\.compose\.dialog\b""", RegexOption.MULTILINE),
            // Fully qualified calls.
            Regex("""androidx\.compose\.ui\.window\.(Dialog|Popup)\s*[({]"""),
            Regex("""androidx\.navigation\.compose\.dialog\s*\("""),
            // A popup by any route.
            Regex("""(?<![\w.])Popup\s*[({]"""),
        )
        val bareDialogCall = Regex("""(?<![\w.])Dialog\s*\(""")
        val bareNavDialogCall = Regex("""(?<![\w.])dialog\s*\(""")

        /** The ways [source] opens a dialog or popup window without the theme's wrappers. */
        fun bareWindowUses(source: String): List<String> = buildList {
            banned.forEach { r -> r.findAll(source).forEach { add(it.value.trim()) } }
            // A wildcard import only counts when the file then calls what it brought in.
            if (window.containsMatchIn(source)) bareDialogCall.findAll(source).forEach { add("window.*: ${it.value}") }
            if (navigation.containsMatchIn(source)) bareNavDialogCall.findAll(source).forEach { add("navigation.compose.*: ${it.value}") }
        }
    }
}
