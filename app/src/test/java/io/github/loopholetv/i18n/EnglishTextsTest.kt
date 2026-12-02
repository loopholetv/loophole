package io.github.loopholetv.i18n

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.loopholetv.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** [EnglishTexts] gives exactly what Android's own resources give, for every string and plural. */
@RunWith(AndroidJUnit4::class)
class EnglishTextsTest {
    private val res = resourcesFor("en")
    private val real = ResourcesTexts(res)
    private val file = StringsXml.parse(StringsXml.file())

    private fun id(type: String, name: String): Int = res.getIdentifier(name, type, "io.github.loopholetv").also {
        assertTrue("no $type $name", it != 0)
    }

    /** A sample argument per placeholder: `%n$s` is "x<n>", `%n$d` is 7·n. */
    private fun sampleArgs(text: String): Array<Any> {
        var next = 0
        val byIndex = sortedMapOf<Int, Any>()
        Regex("""%(\d+\$)?([sd])""").findAll(text).forEach { m ->
            val n = m.groupValues[1].dropLast(1).toIntOrNull() ?: ++next
            byIndex[n] = if (m.groupValues[2] == "s") "x$n" else 7 * n
        }
        return byIndex.values.toTypedArray()
    }

    @Test fun matchesRealResources() {
        val names = StringsXml.allStrings(StringsXml.file().readText()).keys
        assertTrue(names.isNotEmpty())
        for (name in names) {
            val id = id("string", name)
            val args = sampleArgs(res.getString(id))
            assertEquals(name, real.get(id, *args), EnglishTexts.get(id, *args))
        }
        for ((name, forms) in file.plurals) {
            val id = id("plurals", name)
            val args = sampleArgs(forms.getValue("other"))
            for (count in listOf(0, 1, 2, 5)) {
                assertEquals("$name/$count", real.plural(id, count, *args), EnglishTexts.plural(id, count, *args))
                if (args.size == 1) assertEquals("$name/$count, count only", real.plural(id, count), EnglishTexts.plural(id, count))
            }
        }
    }

    @Test fun readsAaptEscapes() {
        assertEquals("Don't \"quote\"\nme", StringsXml.unescape("""Don\'t \"quote\"\nme"""))
        assertEquals("a b", StringsXml.unescape("  a \n   b  "))
        assertEquals("  kept  ", StringsXml.unescape("\"  kept  \""))
        assertEquals("é", StringsXml.unescape("""é"""))
    }

    @Test fun uiTextResolvesNestedArgs() {
        val text = UiText.Res(R.string.settings_about_version, listOf(UiText.Plural(R.plurals.settings_hide_after_seconds, 5)))
        assertEquals("Version 5 seconds", text.resolve(EnglishTexts))
        assertEquals("Version 5 seconds", text.resolve(real))
        assertEquals("Version 0.1", UiText.Res(R.string.settings_about_version, listOf(UiText.Raw("0.1"))).resolve(EnglishTexts))
        assertEquals("3 seconds", UiText.Plural(R.plurals.settings_hide_after_seconds, 3).resolve(real))
    }
}
