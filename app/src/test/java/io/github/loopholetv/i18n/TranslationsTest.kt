package io.github.loopholetv.i18n

import io.github.loopholetv.ui.guide.GuideFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.ceil

/**
 * Every translation has English's strings and plurals, the same placeholders, its language's plural
 * forms, nothing left in English by mistake, short labels that fit, date patterns that parse, and
 * (in Arabic) arrows that point back.
 */
class TranslationsTest {
    private val english = StringsXml.english()

    private val translations: Map<String, StringsFile> =
        LANGUAGES.mapNotNull { lang -> StringsXml.file("values-$lang").takeIf { it.isFile }?.let { lang to StringsXml.parse(it) } }.toMap()

    /** English as [lang] is held to: every text, except the pending ones that language does not have yet. */
    private fun englishFor(lang: String): StringsFile {
        val tr = translations[lang] ?: return english
        val notYet = TranslationExceptions.PENDING_TRANSLATION - tr.strings.keys - tr.plurals.keys
        return StringsFile(english.strings - notYet, english.plurals - notYet, english.untranslatable)
    }

    private fun assertComplete(vararg languages: String) {
        for (lang in languages) {
            val tr = translations[lang] ?: error("values-$lang/strings.xml is missing")
            val en = englishFor(lang)
            assertEquals("$lang: ${tr.strings.size} strings", en.strings.keys, tr.strings.keys)
            assertEquals("$lang: plurals", en.plurals.keys, tr.plurals.keys)
        }
    }

    /** The texts of linked TVs and pause live, held to every rule in each of [languages]. */
    private fun newTextProblems(vararg languages: String): List<String> = newTextProblems(LINKED_TVS_AND_PAUSE_LIVE, *languages)

    /** The texts in [names], held to every rule in each of [languages]. */
    private fun newTextProblems(names: Set<String>, vararg languages: String): List<String> = buildList {
        val missingInEnglish = names.filter { it !in english.strings && it !in english.plurals }
        missingInEnglish.forEach { add("$it is not in English") }
        for (lang in languages) {
            val tr = translations[lang] ?: error("values-$lang/strings.xml is missing")
            fun only(file: StringsFile) = StringsFile(
                file.strings.filterKeys { it in names },
                file.plurals.filterKeys { it in names },
                file.untranslatable,
            )
            val en = only(english)
            val own = only(tr)
            addAll(sameKeys(en, own).map { "$lang: $it" })
            addAll(samePlaceholders(lang, en, own).map { "$lang: $it" })
            addAll(pluralQuantities(lang, own))
            addAll(noEnglishLeft(lang, en, own).map { "$lang: $it" })
            addAll(tightStringsFit(en, own, TranslationExceptions.LONGER_THAN_BUDGET[lang].orEmpty()).map { "$lang: $it" })
        }
    }

    @Test fun spanishPortugueseItalianHaveTheNewStrings() = assertEquals("", newTextProblems("es", "pt", "it").joinToString("\n"))

    @Test fun frenchGermanDutchHaveTheNewStrings() = assertEquals("", newTextProblems("fr", "de", "nl").joinToString("\n"))

    @Test fun polishTurkishArabicHaveTheNewStrings() = assertEquals("", newTextProblems("pl", "tr", "ar").joinToString("\n"))

    @Test fun spanishPortugueseItalianHaveTheMultiviewStrings() = assertEquals("", newTextProblems(MULTIVIEW, "es", "pt", "it").joinToString("\n"))

    @Test fun frenchGermanDutchHaveTheMultiviewStrings() = assertEquals("", newTextProblems(MULTIVIEW, "fr", "de", "nl").joinToString("\n"))

    @Test fun polishTurkishArabicHaveTheMultiviewStrings() = assertEquals("", newTextProblems(MULTIVIEW, "pl", "tr", "ar").joinToString("\n"))

    @Test fun spanishPortugueseItalianHaveTheProfileStrings() = assertEquals("", newTextProblems(PROFILES, "es", "pt", "it").joinToString("\n"))

    @Test fun frenchGermanDutchHaveTheProfileStrings() = assertEquals("", newTextProblems(PROFILES, "fr", "de", "nl").joinToString("\n"))

    @Test fun polishTurkishArabicHaveTheProfileStrings() = assertEquals("", newTextProblems(PROFILES, "pl", "tr", "ar").joinToString("\n"))

    @Test fun allNineLanguagesCompleteNoPendingNames() {
        assertComplete(*LANGUAGES.toTypedArray())
        assertEquals(emptySet<String>(), TranslationExceptions.PENDING_TRANSLATION)
        assertEquals("", newTextProblems(LINKED_TVS_AND_PAUSE_LIVE + MULTIVIEW + PROFILES, *LANGUAGES.toTypedArray()).joinToString("\n"))
    }

    @Test fun pendingListHoldsOnlyRealEnglishNames() {
        val main = StringsXml.parse(StringsXml.file()).let { it.strings.keys + it.plurals.keys }
        val listed = TranslationExceptions.PENDING_TRANSLATION
        assertEquals("listed but not in English", emptySet<String>(), listed - english.strings.keys - english.plurals.keys)
        assertEquals("listed but already in strings.xml", emptySet<String>(), listed.intersect(main))
    }

    @Test fun pendingListIsEmptyForTheRelease() {
        assertEquals(emptySet<String>(), TranslationExceptions.PENDING_TRANSLATION)
        val otherFiles = StringsXml.file().parentFile.listFiles().orEmpty().map { it.name }.filter { it.startsWith("strings") && it != "strings.xml" }
        assertEquals("English has one file", emptyList<String>(), otherFiles)
    }

    @Test fun spanishPortugueseItalianArePresent() = assertComplete("es", "pt", "it")

    @Test fun frenchGermanDutchArePresent() = assertComplete("fr", "de", "nl")

    @Test fun polishTurkishArabicArePresent() = assertComplete("pl", "tr", "ar")

    @Test fun allNineLanguagesPresent() {
        val config = listOf("src/main/res/xml/locales_config.xml", "app/src/main/res/xml/locales_config.xml").map(::File).first { it.isFile }
        val tags = Regex("""android:name="([a-z]{2,3})"""").findAll(config.readText()).map { it.groupValues[1] }.toList()
        assertEquals("en", tags.first())
        val folders = StringsXml.file().parentFile.parentFile.listFiles().orEmpty()
            .filter { it.isDirectory && Regex("""values-[a-z]{2,3}""").matches(it.name) && File(it, "strings.xml").isFile }
            .map { it.name.removePrefix("values-") }
        assertEquals(tags.drop(1).sorted(), folders.sorted())
        assertEquals(LANGUAGES.sorted(), folders.sorted())
    }

    @Test fun theDefaultDayDatePatternIsTheEnglishResource() {
        assertEquals(english.strings["format_day_date"], GuideFormat.DEFAULT_DAY_DATE_PATTERN)
    }

    @Test fun everyTranslationPasses() {
        val problems = buildList {
            addAll(pluralQuantities("en", english))
            addAll(datePatternsParse("en", english, english))
            for ((lang, tr) in translations) {
                val en = englishFor(lang)
                addAll(sameKeys(en, tr).map { "$lang: $it" })
                addAll(samePlaceholders(lang, en, tr).map { "$lang: $it" })
                addAll(pluralQuantities(lang, tr))
                addAll(noEnglishLeft(lang, en, tr).map { "$lang: $it" })
                addAll(tightStringsFit(en, tr, TranslationExceptions.LONGER_THAN_BUDGET[lang].orEmpty()).map { "$lang: $it" })
                addAll(datePatternsParse(lang, en, tr).map { "$lang: $it" })
                val raw = StringsXml.rawTexts(StringsXml.file("values-$lang").readText())
                addAll(unescapedApostrophes(raw).map { "$lang: $it" })
                addAll(strayBidiMarks(raw, if (lang == "ar") TranslationExceptions.ARABIC_BIDI_MARKS else emptySet()).map { "$lang: $it" })
                if (lang == "ar") addAll(arrowsPointBack(en, tr).map { "ar: $it" })
            }
        }
        assertEquals("", problems.joinToString("\n"))
    }

    @Test fun theExceptionListsAreTight() {
        val problems = buildList {
            for (lang in LANGUAGES) {
                val tr = translations[lang] ?: continue
                val en = englishFor(lang)
                for (name in TranslationExceptions.SAME_AS_ENGLISH[lang].orEmpty()) {
                    if (!matchesEnglish(en, tr, name)) add("$lang: $name is allowed to match English but does not")
                }
                for (name in staleLongerExceptions(en, tr, TranslationExceptions.LONGER_THAN_BUDGET[lang].orEmpty())) {
                    add("$lang: $name is allowed to be long but fits")
                }
            }
            val arabic = StringsXml.file("values-ar").takeIf { it.isFile }
            for (name in TranslationExceptions.ARABIC_BIDI_MARKS.takeIf { arabic != null }.orEmpty()) {
                val ar = StringsXml.rawTexts(arabic!!.readText())
                if (ar.entries.none { it.key.substringBefore('/') == name && it.value.any(BIDI_MARKS::contains) }) add("ar: $name is allowed a bidi mark but has none")
            }
        }
        assertEquals("", problems.joinToString("\n"))
    }

    /**
     * The rules the new English texts follow: an area prefix, plurals for counts, the name's suffix
     * for buttons, tabs and short values, plain text, positional placeholders, every name used, one
     * section each, and one wording per meaning.
     */
    private fun englishRuleProblems(pendingXml: String, mainXml: String, sources: String): List<String> = buildList {
        val raw = StringsXml.rawTexts(pendingXml)
        val names = Regex("""<(?:string|plurals) name="([^"]+)"""").findAll(pendingXml).map { it.groupValues[1] }.toList()
        val mainNames = Regex("""<(?:string|plurals) name="([^"]+)"""").findAll(mainXml).map { it.groupValues[1] }.toSet()
        val prefixes = listOf("link_", "sync_", "pause_", "settings_")
        for (name in names.groupBy { it }.filterValues { it.size > 1 }.keys) add("$name appears twice in its section")
        for (name in names.filter { it in mainNames }) add("$name is in both English files")
        for (name in names) {
            if (prefixes.none { name.startsWith(it) }) add("$name has no area prefix")
            if (!Regex("""R\.(string|plurals)\.$name\b""").containsMatchIn(sources)) add("$name is not used in src/main")
            for (word in listOf("action", "tab", "value")) {
                if (Regex("""(^|_)$word(_|${'$'})""").containsMatchIn(name) && !name.endsWith("_$word")) add("$name has `$word` inside, not at the end")
            }
        }
        if (Regex("""<(?:string|item)[^>]*>[^<]*<(?!/)""").containsMatchIn(pendingXml) || "CDATA" in pendingXml) add("markup inside a text")
        val area = names.indexOfFirst { it.startsWith("pause_") }
        names.forEachIndexed { i, n -> if (area in 0 until i && !n.startsWith("pause_")) add("$n sits in the pause section") }
        for ((key, text) in raw) {
            val name = key.substringBefore('/')
            val isPlural = '/' in key
            if (!isPlural && Regex("""%\d+\${'$'}\d*d""").containsMatchIn(text)) add("$name counts but is not a plural")
            if (isPlural && key.endsWith("/other") && !Regex("""%\d+\${'$'}d""").containsMatchIn(text)) add("$name has no count in its other form")
            if (Regex("""%(?!\d+\${'$'}[sd]|%)""").containsMatchIn(text)) add("$name has a placeholder without a position")
            if ('<' in text || '>' in text || '&' in text) add("$name has markup characters")
            val lower = text.lowercase()
            val banned = if (name.startsWith("pause_")) listOf("copy", "record") else listOf("pair", "join")
            for (word in banned) if (word in lower) add("$name says `$word`, another feature's word")
        }
    }

    @Test fun newEnglishStringsFollowTheRules() {
        val main = StringsXml.file().parentFile.parentFile.parentFile
        val sources = File(main, "java").walkTopDown().filter { it.extension == "kt" }.joinToString("\n") { it.readText() }
        val all = StringsXml.file().readText()
        val start = all.indexOf(NEW_TEXTS_START)
        assertTrue("the section of linked TVs and pause live is missing", start >= 0)
        val end = all.indexOf("<!-- Multiview -->").takeIf { it > start } ?: all.length
        val section = "<resources>" + all.substring(start, end) + "</resources>"
        val problems = englishRuleProblems(section, all.substring(0, start) + "</resources>", sources)
        assertEquals("", problems.joinToString("\n"))
    }

    /**
     * The rules the English texts of Multiview follow: its area prefix, plurals for counts, the
     * name's suffix for buttons and short values, plain text, positional placeholders, every name
     * used, one wording per meaning (no text repeated, here or in strings.xml), and the feature's
     * own words (a picture is never a window; the name is always written Multiview).
     */
    private fun multiviewRuleProblems(pendingXml: String, mainXml: String, sources: String, pluralNames: Set<String>): List<String> = buildList {
        val raw = StringsXml.rawTexts(pendingXml)
        val names = Regex("""<(?:string|plurals) name="([^"]+)"""").findAll(pendingXml).map { it.groupValues[1] }.toList()
        val mainNames = Regex("""<(?:string|plurals) name="([^"]+)"""").findAll(mainXml).map { it.groupValues[1] }.toSet()
        val mainTexts = StringsXml.rawTexts(mainXml).values.map { it.trim() }.toSet()
        for (name in names.groupBy { it }.filterValues { it.size > 1 }.keys) add("$name appears twice")
        for (name in names.filter { it in mainNames }) add("$name is in both English files")
        for (name in names) {
            if (!name.startsWith("multiview_") && name != "record_stops_multiview") add("$name has no area prefix")
            if (!Regex("""R\.(string|plurals)\.$name\b""").containsMatchIn(sources)) add("$name is not used in src/main")
            for (word in listOf("action", "tab", "value", "cd")) {
                if (Regex("""(^|_)$word(_|${'$'})""").containsMatchIn(name) && !name.endsWith("_$word")) add("$name has `$word` inside, not at the end")
            }
        }
        for (name in pluralNames) if (raw.keys.none { it.startsWith("$name/") }) add("$name counts and must be a plural")
        if (Regex("""<(?:string|item)[^>]*>[^<]*<(?!/)""").containsMatchIn(pendingXml) || "CDATA" in pendingXml) add("markup inside a text")
        val byText = raw.entries.groupBy { it.value.trim() }
        for ((text, entries) in byText) {
            if (entries.size > 1) add("one text, two names: ${entries.joinToString { it.key }}")
            if (text in mainTexts) add("${entries.first().key} repeats a text of strings.xml")
        }
        for ((key, text) in raw) {
            val name = key.substringBefore('/')
            val isPlural = '/' in key
            val isPosition = Regex("""%\d+\${'$'}d of %\d+\${'$'}d""").containsMatchIn(text)
            if (!isPlural && !isPosition && Regex("""%\d+\${'$'}\d*d""").containsMatchIn(text)) add("$name counts but is not a plural")
            if (isPlural && key.endsWith("/other") && !Regex("""%\d+\${'$'}d""").containsMatchIn(text)) add("$name has no count in its other form")
            if (Regex("""%(?!\d+\${'$'}[sd]|%)""").containsMatchIn(text)) add("$name has a placeholder without a position")
            if ('<' in text || '>' in text || '&' in text) add("$name has markup characters")
            val lower = text.lowercase()
            for (word in listOf("window", "tile", "multi-view", "multi view")) if (word in lower) add("$name says `$word`, not the feature's word")
            if (Regex("""(?i)multiview""").findAll(text).any { it.value != "Multiview" }) add("$name does not write Multiview as a name")
        }
    }

    @Test fun newMultiviewStringsFollowTheRules() {
        val marker = "<!-- Multiview -->"
        val xml = StringsXml.file().readText()
        assertTrue("the Multiview section is missing", marker in xml)
        val section = "<resources>" + xml.substringAfter(marker).substringBefore("<!-- Profiles -->") + "</resources>"
        val rest = xml.substringBefore(marker) + "</resources>"
        val main = StringsXml.file().parentFile.parentFile.parentFile
        val sources = File(main, "java").walkTopDown().filter { it.extension == "kt" }.joinToString("\n") { it.readText() }
        val problems = multiviewRuleProblems(
            section,
            rest,
            sources,
            setOf("multiview_limit_reached", "multiview_limit_recordings", "multiview_up_to_pictures"),
        )
        assertEquals("", problems.joinToString("\n"))
    }

    @Test fun multiviewRulesCatchEachFault() {
        fun problems(vararg items: String, plurals: Set<String> = emptySet()) = multiviewRuleProblems(
            "<resources>${items.joinToString("")}</resources>",
            "<resources><string name=\"player_recording\">Recording</string></resources>",
            "R.string.multiview_ok R.string.record_stops_multiview R.string.multiview_other",
            plurals,
        )
        assertEquals(emptyList<String>(), problems("""<string name="multiview_ok">Leave Multiview</string>""", """<string name="record_stops_multiview">Closes a picture.</string>"""))
        assertTrue(problems("""<string name="odd_ok">x</string>""").any { "area prefix" in it })
        assertTrue(problems("""<string name="multiview_unused">x</string>""").any { "not used" in it })
        assertTrue(problems("""<string name="multiview_ok">%1${'$'}d tries</string>""").any { "not a plural" in it })
        assertTrue(problems("""<string name="multiview_ok">x</string>""", plurals = setOf("multiview_ok")).any { "must be a plural" in it })
        assertEquals(emptyList<String>(), problems("""<string name="multiview_ok">Picture %1${'$'}d of %2${'$'}d</string>"""))
        assertTrue(problems("""<string name="multiview_ok">%s</string>""").any { "without a position" in it })
        assertTrue(problems("""<string name="multiview_ok_action_x">x</string>""").any { "inside" in it })
        assertTrue(problems("""<string name="multiview_ok"><b>x</b></string>""").any { "markup" in it })
        assertTrue(problems("""<string name="multiview_ok">Recording</string>""").any { "repeats a text" in it })
        assertTrue(problems("""<string name="multiview_ok">Same</string><string name="multiview_other">Same</string>""").any { "two names" in it })
        assertTrue(problems("""<string name="multiview_ok">Close this window</string>""").any { "not the feature's word" in it })
        assertTrue(problems("""<string name="multiview_ok">Leave multiview</string>""").any { "as a name" in it })
    }

    /**
     * The rules the English texts of profiles follow: the `profile_` or `kids_` prefix, plurals for
     * counts, the name's suffix for buttons and short values, plain text, positional placeholders,
     * every name used, one wording per meaning (no text repeated, here or in strings.xml) and no
     * name in two files.
     */
    private fun profileRuleProblems(pendingXml: String, mainXml: String, sources: String): List<String> = buildList {
        val raw = StringsXml.rawTexts(pendingXml)
        val names = Regex("""<(?:string|plurals) name="([^"]+)"""").findAll(pendingXml).map { it.groupValues[1] }.toList()
        val mainNames = Regex("""<(?:string|plurals) name="([^"]+)"""").findAll(mainXml).map { it.groupValues[1] }.toSet()
        val mainTexts = StringsXml.rawTexts(mainXml).values.map { it.trim() }.toSet()
        for (name in names.groupBy { it }.filterValues { it.size > 1 }.keys) add("$name appears twice")
        for (name in names.filter { it in mainNames }) add("$name is in both English files")
        for (name in names) {
            if (!name.startsWith("profile_") && !name.startsWith("kids_")) add("$name has no area prefix")
            if (!Regex("""R\.(string|plurals)\.$name\b""").containsMatchIn(sources)) add("$name is not used in src/main")
            for (word in listOf("action", "tab", "value")) {
                if (Regex("""(^|_)$word(_|${'$'})""").containsMatchIn(name) && !name.endsWith("_$word")) add("$name has `$word` inside, not at the end")
            }
        }
        if (Regex("""<(?:string|item)[^>]*>[^<]*<(?!/)""").containsMatchIn(pendingXml) || "CDATA" in pendingXml) add("markup inside a text")
        for ((text, entries) in raw.entries.groupBy { it.value.trim() }) {
            if (entries.size > 1) add("one text, two names: ${entries.joinToString { it.key }}")
            if (text in mainTexts && entries.none { it.key in SAME_TEXT_OTHER_MEANING }) add("${entries.first().key} repeats a text of strings.xml")
        }
        for ((key, text) in raw) {
            val name = key.substringBefore('/')
            val isPlural = '/' in key
            if (!isPlural && Regex("""%\d+\${'$'}\d*d""").containsMatchIn(text)) add("$name counts but is not a plural")
            if (isPlural && key.endsWith("/other") && !Regex("""%\d+\${'$'}d""").containsMatchIn(text)) add("$name has no count in its other form")
            if (Regex("""%(?!\d+\${'$'}[sd]|%)""").containsMatchIn(text)) add("$name has a placeholder without a position")
            if ('<' in text || '>' in text || '&' in text) add("$name has markup characters")
        }
    }

    @Test fun newProfileStringsFollowTheRules() {
        val marker = "<!-- Profiles -->"
        val xml = StringsXml.file().readText()
        assertTrue("the Profiles section is missing", marker in xml)
        val section = "<resources>" + xml.substringAfter(marker)
        val rest = xml.substringBefore(marker) + "</resources>"
        val main = StringsXml.file().parentFile.parentFile.parentFile
        val sources = File(main, "java").walkTopDown().filter { it.extension == "kt" }.joinToString("\n") { it.readText() }
        val problems = profileRuleProblems(section, rest, sources)
        assertEquals("", problems.joinToString("\n"))
        val names = StringsXml.parse(section).let { it.strings.keys + it.plurals.keys }
        assertEquals("the Profiles section holds every name of PROFILES", PROFILES, names)
    }

    @Test fun profileRulesCatchEachFault() {
        fun problems(vararg items: String) = profileRuleProblems(
            "<resources>${items.joinToString("")}</resources>",
            "<resources><string name=\"common_name\">Name</string></resources>",
            "R.string.profile_ok R.string.kids_ok R.string.profile_other",
        )
        assertEquals(emptyList<String>(), problems("""<string name="profile_ok">Switch</string>""", """<string name="kids_ok">Kids</string>"""))
        assertTrue(problems("""<string name="odd_ok">x</string>""").any { "area prefix" in it })
        assertTrue(problems("""<string name="profile_unused">x</string>""").any { "not used" in it })
        assertTrue(problems("""<string name="profile_ok">%1${'$'}d tries</string>""").any { "not a plural" in it })
        assertTrue(problems("""<string name="profile_ok">%s</string>""").any { "without a position" in it })
        assertTrue(problems("""<string name="profile_ok_action_x">x</string>""").any { "inside" in it })
        assertTrue(problems("""<string name="profile_ok"><b>x</b></string>""").any { "markup" in it })
        assertTrue(problems("""<string name="profile_ok">Name</string>""").any { "repeats a text" in it })
        assertTrue(problems("""<string name="profile_ok">Same</string><string name="profile_other">Same</string>""").any { "two names" in it })
        assertTrue(problems("""<string name="common_name">x</string>""").any { "both English files" in it })
    }

    @Test fun englishRulesCatchEachFault() {
        fun problems(vararg items: String) = englishRuleProblems(
            "<resources>${items.joinToString("")}</resources>",
            "<resources><string name=\"settings_title\">Settings</string></resources>",
            "R.string.link_ok R.string.pause_ok",
        )
        assertEquals(emptyList<String>(), problems("""<string name="link_ok">Linked</string>""", """<string name="pause_ok">Pause</string>"""))
        assertTrue(problems("""<string name="odd_ok">x</string>""").any { "area prefix" in it })
        assertTrue(problems("""<string name="link_unused">x</string>""").any { "not used" in it })
        assertTrue(problems("""<string name="link_ok">%1${'$'}d tries</string>""").any { "not a plural" in it })
        assertTrue(problems("""<string name="link_ok">%s</string>""").any { "without a position" in it })
        assertTrue(problems("""<string name="link_ok_action_x">x</string>""").any { "inside" in it })
        assertTrue(problems("""<string name="link_ok">Paired</string>""").any { "another feature" in it })
        assertTrue(problems("""<string name="pause_ok">Keeps a copy</string>""").any { "another feature" in it })
        assertTrue(problems("""<string name="link_ok"><b>x</b></string>""").any { "markup" in it })
        assertTrue(problems("""<string name="settings_title">x</string>""").any { "both English files" in it })
        assertTrue(problems("""<string name="pause_ok">x</string><string name="link_ok">y</string>""").any { "pause section" in it })
    }

    private val base = xml(
        """<string name="settings_title">Settings</string>""",
        """<string name="settings_save_action">Save</string>""",
        """<string name="guide_next">Next %1${'$'}s</string>""",
        """<string name="guide_later">Later → now</string>""",
        """<string name="format_day_date">EEE d MMM</string>""",
        """<plurals name="guide_hours"><item quantity="one">%d hour</item><item quantity="other">%d hours</item></plurals>""",
        """<string name="language_name_en" translatable="false">English</string>""",
    )

    private fun good(vararg replace: Pair<String, String>): StringsFile {
        var text = xml(
            """<string name="settings_title">Einstellungen</string>""",
            """<string name="settings_save_action">Sichern</string>""",
            """<string name="guide_next">Weiter %1${'$'}s</string>""",
            """<string name="guide_later">Später ← jetzt</string>""",
            """<string name="format_day_date">EEE d. MMM</string>""",
            """<plurals name="guide_hours"><item quantity="one">%d Stunde</item><item quantity="other">%d Stunden</item></plurals>""",
        )
        replace.forEach { (from, to) -> text = text.replace(from, to) }
        return StringsXml.parse(text)
    }

    private val en get() = StringsXml.parse(base)

    @Test fun theFixtureIsClean() {
        val tr = good()
        assertEquals(emptyList<String>(), sameKeys(en, tr) + samePlaceholders("de", en, tr) + pluralQuantities("de", tr) +
            noEnglishLeft("de", en, tr) + tightStringsFit(en, tr) + datePatternsParse("de", en, tr))
    }

    @Test fun sameKeysCatchesAMissingKey() {
        assertTrue(sameKeys(en, good("""<string name="settings_title">Einstellungen</string>""" to "")).any { "settings_title" in it })
        val extraUntranslatable = good("</resources>" to """<string name="language_name_en">English</string></resources>""")
        assertTrue(sameKeys(en, extraUntranslatable).any { "language_name_en" in it })
    }

    @Test fun samePlaceholdersCatchesAChangedType() {
        assertTrue(samePlaceholders("de", en, good("Weiter %1\$s" to "Weiter %1\$d")).any { "guide_next" in it })
        assertTrue(samePlaceholders("de", en, good("%d Stunden" to "Stunden")).any { "guide_hours" in it })
    }

    @Test fun aCountMayBeLeftOutOfAnExactQuantity() {
        assertEquals(emptyList<String>(), samePlaceholders("de", en, good("<item quantity=\"one\">%d Stunde" to "<item quantity=\"one\">Eine Stunde")))
        // Not in languages where "one" also covers 0, and not in "other".
        assertTrue(samePlaceholders("fr", en, good("<item quantity=\"one\">%d Stunde" to "<item quantity=\"one\">Une heure")).any { "guide_hours/one" in it })
        assertTrue(samePlaceholders("de", en, good("%d Stunden" to "Stunden")).any { "guide_hours/other" in it })
        // Other placeholders must stay.
        val twoValues = xml("""<plurals name="guide_hours"><item quantity="one">%1${'$'}d of %2${'$'}d</item><item quantity="other">%1${'$'}d of %2${'$'}d</item></plurals>""")
        val dropsBoth = xml("""<plurals name="guide_hours"><item quantity="one">eine</item><item quantity="other">%1${'$'}d von %2${'$'}d</item></plurals>""")
        val dropsCount = xml("""<plurals name="guide_hours"><item quantity="one">einer von %2${'$'}d</item><item quantity="other">%1${'$'}d von %2${'$'}d</item></plurals>""")
        assertTrue(samePlaceholders("de", StringsXml.parse(twoValues), StringsXml.parse(dropsBoth)).any { "guide_hours/one" in it })
        assertEquals(emptyList<String>(), samePlaceholders("de", StringsXml.parse(twoValues), StringsXml.parse(dropsCount)))
    }

    @Test fun pluralQuantitiesCatchesAMissingForm() {
        val polish = StringsXml.parse(
            xml("""<plurals name="guide_hours"><item quantity="one">%d godzina</item><item quantity="many">%d godzin</item><item quantity="other">%d godziny</item></plurals>"""),
        )
        assertTrue(pluralQuantities("pl", polish).any { "guide_hours" in it && "few" in it })
    }

    @Test fun noEnglishLeftCatchesAnUntranslatedString() {
        assertTrue(noEnglishLeft("de", en, good("Einstellungen" to "Settings")).any { "settings_title" in it })
        assertEquals(emptyList<String>(), noEnglishLeft("de", en, good("Einstellungen" to "Settings"), allow = setOf("settings_title")))
    }

    @Test fun tightStringsFitCatchesALongAction() {
        assertTrue(tightStringsFit(en, good("Sichern" to "Speichernspeich")).any { "settings_save_action" in it })
        assertEquals(emptyList<String>(), tightStringsFit(en, good("Sichern" to "Speichernspeich"), allow = setOf("settings_save_action")))
    }

    @Test fun aPluralQuantityLeftInEnglishFailsUnlessAllowed() {
        val enPlural = xml(
            """<plurals name="guide_hours"><item quantity="one">%d hour</item><item quantity="other">%d hours</item></plurals>""",
        )
        val oneLeft = xml(
            """<plurals name="guide_hours"><item quantity="one">%d hour</item><item quantity="other">%d Stunden</item></plurals>""",
        )
        val failures = noEnglishLeft("de", StringsXml.parse(enPlural), StringsXml.parse(oneLeft), allow = emptySet())
        assertTrue(failures.single().startsWith("guide_hours/one"))
        // The whole plural's name does not cover its quantities: each is allowed by name.
        assertTrue(noEnglishLeft("de", StringsXml.parse(enPlural), StringsXml.parse(oneLeft), allow = setOf("guide_hours")).isNotEmpty())
        assertEquals(emptyList<String>(), noEnglishLeft("de", StringsXml.parse(enPlural), StringsXml.parse(oneLeft), allow = setOf("guide_hours/one")))
        assertTrue(matchesEnglish(StringsXml.parse(enPlural), StringsXml.parse(oneLeft), "guide_hours/one"))
        assertTrue(!matchesEnglish(StringsXml.parse(enPlural), StringsXml.parse(oneLeft), "guide_hours/other"))
    }

    @Test fun placeholdersKeepTheirFlagsWidthAndPrecision() {
        assertTrue(samePlaceholders("de", en, good("Weiter %1\$s" to "Weiter %1\$-5s")).any { "guide_next" in it })
        val fmt = xml("""<string name="a">%1${'$'}02d:%.1f of %,d</string>""")
        assertEquals(emptyList<String>(), samePlaceholders("de", StringsXml.parse(fmt), StringsXml.parse(xml("""<string name="a">%,d von %1${'$'}02d:%.1f</string>"""))))
        for (changed in listOf("%1${'$'}d:%.1f of %,d", "%1${'$'}02d:%.2f of %,d", "%1${'$'}02d:%.1f of %d")) {
            val tr = StringsXml.parse(xml("""<string name="a">$changed</string>"""))
            assertTrue(changed, samePlaceholders("de", StringsXml.parse(fmt), tr).any { "a has" in it })
        }
        assertEquals(listOf("%%", "%1${'$'}02d"), placeholders("100%% in %1${'$'}02d"))
    }

    @Test fun aLongerExceptionIsNotMatchedByAnotherNamesTail() {
        val enTwo = xml("""<string name="a_action">Save</string>""", """<string name="aa_action">Save</string>""")
        val trTwo = xml("""<string name="a_action">Sichern</string>""", """<string name="aa_action">Speichernspeich</string>""")
        assertEquals(listOf("a_action"), staleLongerExceptions(StringsXml.parse(enTwo), StringsXml.parse(trTwo), setOf("a_action", "aa_action")))
    }

    @Test fun formatOnlyStringsMayMatchEnglish() {
        val units = xml("""<string name="player_info_hz_value">%1${'$'}s Hz</string>""", """<string name="common_dot_join">%1${'$'}s · %2${'$'}s</string>""")
        assertEquals(emptyList<String>(), noEnglishLeft("de", StringsXml.parse(units), StringsXml.parse(units)))
    }

    @Test fun datePatternsParseCatchesABrokenPattern() {
        assertTrue(datePatternsParse("de", en, good("EEE d. MMM" to "EEE d. 'MMM")).any { "format_day_date" in it })
        assertTrue(datePatternsParse("de", en, good("EEE d. MMM" to "EEE d. MMM yyyy")).any { "format_day_date" in it })
        assertTrue(datePatternsParse("de", en, good("EEE d. MMM" to "EEE d. MMMM zzz")).any { "format_day_date" in it })
        assertEquals(emptyList<String>(), datePatternsParse("de", en, good("EEE d. MMM" to "d. MMM EEE")))
    }

    @Test fun aTwelveHourPatternMayBecomeTwentyFourHour() {
        val clock = xml("""<string name="format_backup_time">d/M/yy h:mm a</string>""")
        assertEquals(emptyList<String>(), datePatternsParse("de", StringsXml.parse(clock), StringsXml.parse(xml("""<string name="format_backup_time">dd.MM.yy HH:mm</string>"""))))
    }

    @Test fun sizeAndJoinFormatsAreNotDatePatterns() {
        val sizes = xml("""<string name="format_size_gb">%1${'$'}s GB</string>""", """<string name="format_day_time">%1${'$'}s, %2${'$'}s</string>""")
        assertEquals(emptyList<String>(), datePatternsParse("fr", StringsXml.parse(sizes), StringsXml.parse(sizes)))
    }

    @Test fun unescapedApostrophesAreCaught() {
        fun raw(text: String) = StringsXml.rawTexts(xml("""<string name="a">$text</string>"""))
        assertTrue(unescapedApostrophes(raw("L'heure")).any { "a:" in it })
        assertEquals(emptyList<String>(), unescapedApostrophes(raw("L\\'heure")))
        assertEquals(emptyList<String>(), unescapedApostrophes(raw("L’heure")))
        assertEquals(emptyList<String>(), unescapedApostrophes(raw("\"L'heure\"")))
    }

    @Test fun strayBidiMarksAreCaughtOutsideTheirKeys() {
        val raw = mapOf("a" to "x\u200fy", "b" to "plain", "c/one" to "\u200e1")
        assertEquals(listOf("a has a bidi mark: U+200F", "c/one has a bidi mark: U+200E"), strayBidiMarks(raw, emptySet()))
        assertEquals(listOf("c/one has a bidi mark: U+200E"), strayBidiMarks(raw, setOf("a")))
        assertEquals(emptyList<String>(), strayBidiMarks(raw, setOf("a", "c")))
    }

    @Test fun arrowsPointBackCatchesAnEnglishArrow() {
        assertTrue(arrowsPointBack(en, good("Später ← jetzt" to "لاحقا → الآن")).any { "guide_later" in it })
        assertEquals(emptyList<String>(), arrowsPointBack(en, good("Später ← jetzt" to "لاحقا ← الآن")))
        val hint = xml("""<string name="hint">Key at a.org → Settings → API</string>""")
        val arabicHint = xml("""<string name="hint">المفتاح a.org → Settings → API</string>""")
        assertEquals(emptyList<String>(), arrowsPointBack(StringsXml.parse(hint), StringsXml.parse(arabicHint)))
    }

    private companion object {
        /** Where the English texts of linked TVs and pause live begin in `values/strings.xml`. */
        /** Same words as a text of strings.xml but another meaning (the colour of an avatar, not of the video), so it keeps its own name. */
        val SAME_TEXT_OTHER_MEANING = setOf("profile_colour_label")

        const val NEW_TEXTS_START = "<!-- Linked TVs -->"

        /** The texts of linked TVs and pause live, which every language translates. */
        val LINKED_TVS_AND_PAUSE_LIVE: Set<String> = setOf(
            "link_this_tv_action",
            "link_update_other_tv",
            "link_linked_value",
            "link_prompt",
            "link_leave_group",
            "link_enter_code",
            "link_wrong_code",
            "link_working",
            "link_done",
            "link_failed_cancelled",
            "link_failed_expired",
            "link_failed_wrong_codes",
            "link_failed_offline",
            "link_failed_older_version",
            "link_failed_busy",
            "link_wants_to_link",
            "link_show_code_action",
            "link_not_now_action",
            "link_other_will_leave",
            "link_failed_declined",
            "link_failed_throttled",
            "link_waiting_other_tv",
            "settings_section_linked_tvs",
            "sync_switch_label",
            "sync_state_in_step",
            "sync_state_offline",
            "sync_state_off",
            "sync_state_checking",
            "sync_state_needs_update",
            "sync_just_now",
            "sync_minutes_ago",
            "sync_hours_ago",
            "sync_days_ago",
            "link_another_action",
            "link_unlink_action",
            "link_unlink_confirm_action",
            "link_unlink_prompt",
            "link_unlink_failed",
            "link_not_linked_hint",
            "pause_live",
            "pause_live_hint",
            "pause_how_far",
            "pause_where",
            "pause_window_ten_value",
            "pause_window_twenty_value",
            "pause_window_thirty_value",
            "pause_where_tv_value",
            "pause_where_usb_value",
            "pause_minutes_value",
            "pause_cost_line",
            "pause_cost_line_free",
            "pause_not_enough_space",
            "pause_off_for_now",
            "pause_limit_reached",
            "pause_unavailable_here",
            "pause_quick_tile",
            "pause_unavailable_value",
            "pause_off_value",
            "pause_behind_live",
        )

        /** The texts of profiles, which every language translates. */
        val PROFILES: Set<String> = setOf(
            "profile_picker_title",
            "profile_main_name",
            "profile_avatar_description",
            "profile_colour_0_value",
            "profile_colour_1_value",
            "profile_colour_2_value",
            "profile_colour_3_value",
            "profile_colour_4_value",
            "profile_colour_6_value",
            "profile_colour_7_value",
            "profile_name_duplicate_value",
            "profile_this_profile_value",
            "profile_switch_action",
            "profile_leave_kids_prompt",
            "profile_peer_update_line",
            "kids_settings_unavailable_message",
            "kids_no_playlist_hint",
            "profile_settings_title",
            "profile_add_action",
            "profile_add_limit_value",
            "profile_colour_label",
            "profile_kids_label",
            "profile_kids_hint",
            "profile_kids_needs_pin_value",
            "profile_kids_set_pin_first_value",
            "profile_kids_last_nonkids_value",
            "profile_delete_action",
            "profile_delete_confirm",
            "profile_first_hint",
            "profile_name_taken_value",
            "profile_name_invalid_value",
            "profile_name_empty_value",
            "profile_delete_unavailable_value",
            "profile_name_characters_value",
        )

        /** The texts of Multiview, which every language translates. */
        val MULTIVIEW: Set<String> = setOf(
            "record_stops_multiview",
            "multiview_limit_reached",
            "multiview_limit_default_hint",
            "multiview_limit_recordings",
            "multiview_provider_refused",
            "multiview_picture_not_started",
            "multiview_error_denied",
            "multiview_error_not_found",
            "multiview_error_unreachable",
            "multiview_error_cant_open",
            "multiview_error_portal_limit",
            "multiview_error_portal_login",
            "multiview_no_more_pictures",
            "multiview_up_to_pictures",
            "multiview_one_picture_only",
            "multiview_channel_not_supported",
            "multiview_format_unsupported",
            "multiview_recording_finished",
            "multiview_recording_gone",
            "multiview_add_tile",
            "multiview_hint",
            "multiview_picture_cd",
            "multiview_sound_on_cd",
            "multiview_add_title",
            "multiview_already_in",
            "multiview_rec_marker_value",
            "multiview_picker_empty",
            "multiview_quick_tile",
            "multiview_stop_casting_value",
            "multiview_full_screen_action",
            "multiview_change_picture_action",
            "multiview_remove_picture_action",
            "multiview_add_picture_action",
            "multiview_leave_action",
            "multiview_closed_for_recording",
            "multiview_locked_closed",
        )

        /** Every translation the app ships, as `values-<tag>`. */
        val LANGUAGES = listOf("es", "fr", "de", "it", "pt", "nl", "pl", "tr", "ar")

        /** The plural forms each language uses (lint's MissingQuantity). */
        val QUANTITIES = mapOf(
            "en" to setOf("one", "other"),
            "es" to setOf("one", "many", "other"),
            "fr" to setOf("one", "many", "other"),
            "it" to setOf("one", "many", "other"),
            "pt" to setOf("one", "many", "other"),
            "de" to setOf("one", "other"),
            "nl" to setOf("one", "other"),
            "tr" to setOf("one", "other"),
            "pl" to setOf("one", "few", "many", "other"),
            "ar" to setOf("zero", "one", "two", "few", "many", "other"),
        )

        /** Languages where a plural's `zero`, `one` and `two` mean exactly that number, so the count may be written out in words. */
        val EXACT_COUNT_LANGUAGES = setOf("de", "es", "it", "nl", "pl", "tr", "ar")
        val EXACT_QUANTITIES = setOf("zero", "one", "two")

        /** Units, symbols and acronyms that read the same in every language. */
        val UNIVERSAL = setOf(
            "min", "h", "s", "ms", "Hz", "kHz", "fps", "FPS", "Mbps", "kbps", "Mbit", "GB", "MB", "KB", "dp", "p",
            "OK", "HDR", "REC", "MONO", "EPG", "Gamma", "E", "S",
        )

        val BIDI_MARKS = setOf('\u200E', '\u200F', '\u061C') + ('\u202A'..'\u202E') + ('\u2066'..'\u2069')

        /** The `format_*` strings that are not date patterns. */
        fun isDatePattern(name: String) = name.startsWith("format_") && !name.startsWith("format_size_") && name != "format_day_time"

        val TIGHT_SUFFIXES = listOf("_action", "_tab", "_value")

        /** `%%`, or a format specifier with its optional argument index, flags, width and precision (`%1$02d`, `%.1f`, `%,d`). */
        private val placeholder = Regex("""%%|%(\d+\$)?[-#+ 0,(]*\d*(\.\d+)?[a-zA-Z]""")

        fun xml(vararg entries: String) = "<resources>${entries.joinToString("")}</resources>"

        fun placeholders(text: String): List<String> = placeholder.findAll(text).map { it.value }.sorted().toList()

        fun sameKeys(en: StringsFile, tr: StringsFile): List<String> = buildList {
            (en.strings.keys - tr.strings.keys).forEach { add("missing string $it") }
            (tr.strings.keys - en.strings.keys).forEach { add("string $it is not in English") }
            (en.plurals.keys - tr.plurals.keys).forEach { add("missing plurals $it") }
            (tr.plurals.keys - en.plurals.keys).forEach { add("plurals $it is not in English") }
            (tr.strings.keys + tr.plurals.keys + tr.untranslatable).filter { it in en.untranslatable }
                .forEach { add("$it is not translatable") }
        }

        private val countPlaceholder = Regex("""%(\d+\$)?[-#+ 0,(]*\d*d""")

        /** [got] is [want] without at most one count (a whole-number placeholder). */
        private fun leavesOutOnlyTheCount(got: List<String>, want: List<String>): Boolean =
            want.filter { countPlaceholder.matches(it) }.distinct().any { count -> want.toMutableList().apply { remove(count) }.sorted() == got }

        fun samePlaceholders(lang: String, en: StringsFile, tr: StringsFile): List<String> = buildList {
            for ((name, text) in tr.strings) {
                val want = en.strings[name] ?: continue
                if (placeholders(text) != placeholders(want)) add("$name has ${placeholders(text)}, English ${placeholders(want)}")
            }
            for ((name, forms) in tr.plurals) {
                val enForms = en.plurals[name] ?: continue
                for ((quantity, text) in forms) {
                    val want = enForms[quantity] ?: enForms["other"] ?: continue
                    val got = placeholders(text)
                    if (got == placeholders(want)) continue
                    val countMayGo = lang in EXACT_COUNT_LANGUAGES && quantity in EXACT_QUANTITIES && leavesOutOnlyTheCount(got, placeholders(want))
                    if (!countMayGo) add("$name/$quantity has $got, English ${placeholders(want)}")
                }
            }
        }

        fun pluralQuantities(lang: String, file: StringsFile): List<String> {
            val want = QUANTITIES.getValue(lang)
            return file.plurals.filter { it.value.keys != want }.map { (name, forms) -> "$lang: $name has ${forms.keys.sorted()}, needs ${want.sorted()}" }
        }

        /** Nothing but placeholders, symbols and universal units: the same in every language. */
        private fun isFormatOnly(text: String): Boolean =
            Regex("""\p{L}+""").findAll(placeholder.replace(text, "")).all { it.value in UNIVERSAL }

        fun noEnglishLeft(lang: String, en: StringsFile, tr: StringsFile, allow: Set<String> = TranslationExceptions.SAME_AS_ENGLISH[lang].orEmpty()): List<String> = buildList {
            for ((name, text) in tr.strings) {
                if (name in allow || name.startsWith("format_") || text != en.strings[name] || isFormatOnly(text)) continue
                add("$name is still English: $text")
            }
            for ((name, forms) in tr.plurals) {
                val enForms = en.plurals[name] ?: continue
                for ((quantity, text) in forms) {
                    if ("$name/$quantity" in allow) continue
                    if (text == (enForms[quantity] ?: enForms["other"]) && !isFormatOnly(text)) add("$name/$quantity is still English: $text")
                }
            }
        }

        /**
         * Whether [name] is the same as English in [tr]: a string equal to English's, or, for a plural
         * written `name/quantity`, that quantity equal to English's (its `other` where English has no such form).
         */
        fun matchesEnglish(en: StringsFile, tr: StringsFile, name: String): Boolean {
            tr.strings[name]?.let { return it == en.strings[name] }
            val plural = name.substringBeforeLast('/')
            val quantity = name.substringAfterLast('/', "")
            val forms = tr.plurals[plural] ?: return false
            val enForms = en.plurals[plural] ?: return false
            val text = forms[quantity] ?: return false
            return text == (enForms[quantity] ?: enForms["other"])
        }

        /** Names in [allow] that are no longer over the length budget (or are not strings at all). */
        fun staleLongerExceptions(en: StringsFile, tr: StringsFile, allow: Set<String>): List<String> {
            val tight = tightStringsFit(en, tr).map { it.substringBefore(' ') }.toSet()
            return allow.filter { it !in tr.strings || it !in tight }
        }

        fun tightStringsFit(en: StringsFile, tr: StringsFile, allow: Set<String> = emptySet()): List<String> = buildList {
            for ((name, text) in tr.strings) {
                if (name in allow || TIGHT_SUFFIXES.none { name.endsWith(it) }) continue
                val english = en.strings[name] ?: continue
                val n = english.codePointCount(0, english.length)
                val budget = maxOf(ceil(1.5 * n).toInt(), n + 6)
                val length = text.codePointCount(0, text.length)
                if (length > budget) add("$name is $length characters, at most $budget: $text")
            }
        }

        /** The letters a pattern uses outside quotes; a 12-hour clock (`h`, `a`) and a 24-hour one (`H`) count as the same. */
        private fun patternLetters(pattern: String): Set<Char> =
            pattern.split('\'').filterIndexed { i, _ -> i % 2 == 0 }.joinToString("").filter { it.isLetter() && it != 'a' }
                .map { if (it == 'h') 'H' else it }.toSet()

        private val sampleDay = ZonedDateTime.of(2026, 12, 2, 20, 5, 0, 0, ZoneOffset.UTC)

        fun datePatternsParse(lang: String, en: StringsFile, tr: StringsFile): List<String> = buildList {
            val locale = Locale.forLanguageTag(lang)
            for ((name, text) in tr.strings) {
                if (!isDatePattern(name)) continue
                val formatted = runCatching { DateTimeFormatter.ofPattern(text, locale).format(sampleDay) }
                if (formatted.isFailure) { add("$name does not format: $text (${formatted.exceptionOrNull()?.message})"); continue }
                val english = en.strings[name] ?: continue
                if (patternLetters(text) != patternLetters(english)) {
                    add("$name uses ${patternLetters(text).sorted()}, English ${patternLetters(english).sorted()}")
                }
            }
        }

        private val quoted = Regex(""""[^"]*"""")

        /** An apostrophe aapt would reject: not escaped and not inside double quotes. */
        fun unescapedApostrophes(raw: Map<String, String>): List<String> =
            raw.filter { (_, text) -> Regex("""(?<!\\)'""").containsMatchIn(quoted.replace(text, "")) }.map { (name, text) -> "$name: unescaped apostrophe in $text" }

        fun strayBidiMarks(raw: Map<String, String>, allowedKeys: Set<String>): List<String> = buildList {
            for ((name, text) in raw) {
                if (name.substringBefore('/') in allowedKeys) continue
                text.firstOrNull { it in BIDI_MARKS }?.let { add("$name has a bidi mark: U+%04X".format(it.code)) }
            }
        }

        /** An arrow between two Latin words (a path on a website) reads left to right even inside Arabic. */
        private fun latinArrows(text: String): Int = text.indices.count { i ->
            text[i] == '→' &&
                text.take(i).trimEnd().lastOrNull()?.let { it in 'a'..'z' || it in 'A'..'Z' || it.isDigit() } == true &&
                text.drop(i + 1).trimStart().firstOrNull()?.let { it in 'a'..'z' || it in 'A'..'Z' || it.isDigit() } == true
        }

        fun arrowsPointBack(en: StringsFile, ar: StringsFile): List<String> = buildList {
            for ((name, text) in ar.strings) {
                val english = en.strings[name] ?: continue
                val arrows = english.count { it == '→' }
                if (arrows == 0) continue
                val latin = latinArrows(text)
                if (text.count { it == '→' } != latin || text.count { it == '←' } != arrows - latin) add("$name should point back (←): $text")
            }
        }
    }
}
