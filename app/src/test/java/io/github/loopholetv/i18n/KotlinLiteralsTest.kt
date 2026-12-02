package io.github.loopholetv.i18n

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KotlinLiteralsTest {
    private fun flagged(source: String): List<String> = KotlinLiterals.scan(source).filter(::isUserFacing).map { it.text }

    @Test fun skipsCommentsAndKdoc() {
        val source = """
            /** Shows "Cancel" and "Couldn't save the change". /* nested "Not this" */ still a comment "Nor this" */
            // "Or this one"
            fun f() = Text("Keep me")
        """.trimIndent()
        assertEquals(listOf("Keep me"), KotlinLiterals.scan(source).map { it.text })
        assertEquals(3, KotlinLiterals.scan(source).single().line)
    }

    @Test fun stripsTemplates() {
        val literals = KotlinLiterals.scan("val a = \"Every \$hours hours\"\nval b = \"\$a:\$b\"\nval c = \"\${if (x) \"Big one\" else n} ok\"")
        assertEquals(listOf("Every  hours", ":", " ok", "Big one").sorted(), literals.map { it.text }.sorted())
        assertTrue(isUserFacing(literals.single { it.text == "Every  hours" }))
        assertFalse(isUserFacing(literals.single { it.text == ":" }))
    }

    @Test fun keepsQuotesAndRawStrings() {
        val source = "val q = '\"'\nval e = \"Say \\\"hi\\\" there\"\nval r = \"\"\"Raw text here\"\"\""
        assertEquals(listOf("Say \\\"hi\\\" there", "Raw text here"), KotlinLiterals.scan(source).map { it.text })
    }

    @Test fun ignoresNonUiLiterals() {
        val lines = listOf(
            "Modifier.testTag(\"guideGrid\")",
            "Log.w(\"Loophole\", \"x y\")",
            "val k = stringPreferencesKey(\"appearance_theme\")",
            "val u = \"https://a.b/c d\"",
            "val m = \"application/json\"",
            "val p = \"H:mm\"",
            "override fun toString() = \"X(a=\$a)\"",
            "require(ok) { \"Invalid update interval\" }",
            "val q = \"SELECT 1 FROM t\"",
            "val h = \"EXT-X-DEFINE\"",
            "val s = \"Some words here\" // not UI text",
            "@SuppressLint(\"RestrictedApi\")",
            "Mac.getInstance(\"HmacSHA256\")",
            ".putExtra(EXTRA_NOTE, \"Some hidden words\")",
            "intent.putExtra(\"reminder_title\", \"Some hidden words\")",
            "val a = \"\$a \$b\"",
            "val k = \"EXT\"",
            "val e = \"UTF-8\"",
            "val w = \"\${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?\"",
        )
        for (line in lines) assertEquals(line, emptyList<String>(), flagged(line))
    }

    @Test fun flagsProse() {
        val lines = mapOf(
            "Text(\"Cancel\")" to "Cancel",
            "val e = \"Couldn't save the change\"" to "Couldn't save the change",
            "val l = \"Loading TV guide…\"" to "Loading TV guide…",
            "Row(label = \"Off\")" to "Off",
            "else -> \"\$days days\"" to " days",
            "1 -> \"1 day\"" to "1 day",
            "val f = \"\${decimalText(it)} fps\"" to " fps",
            "return \"\$browser on \$os\"" to " on ",
            "h == 0 -> \"\$m min\"" to " min",
            "\"TVs\"," to "TVs",
            "menu?.name ?: \"TVs\"," to "TVs",
            "SettingsPage.Epg -> \"EPG\"" to "EPG",
            "SectionItem(\"EPG\", requesters.getValue(SettingsPage.Epg))" to "EPG",
            "PillButton(\"OK\", selected = false)" to "OK",
            "internal const val OK_LABEL = \"OK\"" to "OK",
            ".putExtra(RecognizerIntent.EXTRA_PROMPT, \"Say a channel or programme name\")" to "Say a channel or programme name",
        )
        for ((line, text) in lines) assertEquals(line, listOf(text), flagged(line))
        assertEquals(
            listOf("episode", "episodes"),
            flagged("val eps = \"\$episodes \${if (episodes == 1) \"episode\" else \"episodes\"}\"").sorted(),
        )
        assertEquals(emptyList<String>(), flagged("val k = \"\${prefix}_\${if (a) \"live\" else \"vod\"}\""))
    }
}
