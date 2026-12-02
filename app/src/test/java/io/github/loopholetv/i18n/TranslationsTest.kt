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
    private val english = StringsXml.parse(StringsXml.file())

    private val translations: Map<String, StringsFile> =
        LANGUAGES.mapNotNull { lang -> StringsXml.file("values-$lang").takeIf { it.isFile }?.let { lang to StringsXml.parse(it) } }.toMap()

    private fun assertComplete(vararg languages: String) {
        for (lang in languages) {
            val tr = translations[lang] ?: error("values-$lang/strings.xml is missing")
            assertEquals("$lang: ${tr.strings.size} strings", english.strings.keys, tr.strings.keys)
            assertEquals("$lang: plurals", english.plurals.keys, tr.plurals.keys)
        }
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
                addAll(sameKeys(english, tr).map { "$lang: $it" })
                addAll(samePlaceholders(lang, english, tr).map { "$lang: $it" })
                addAll(pluralQuantities(lang, tr))
                addAll(noEnglishLeft(lang, english, tr).map { "$lang: $it" })
                addAll(tightStringsFit(english, tr, TranslationExceptions.LONGER_THAN_BUDGET[lang].orEmpty()).map { "$lang: $it" })
                addAll(datePatternsParse(lang, english, tr).map { "$lang: $it" })
                val raw = StringsXml.rawTexts(StringsXml.file("values-$lang").readText())
                addAll(unescapedApostrophes(raw).map { "$lang: $it" })
                addAll(strayBidiMarks(raw, if (lang == "ar") TranslationExceptions.ARABIC_BIDI_MARKS else emptySet()).map { "$lang: $it" })
                if (lang == "ar") addAll(arrowsPointBack(english, tr).map { "ar: $it" })
            }
        }
        assertEquals("", problems.joinToString("\n"))
    }

    @Test fun theExceptionListsAreTight() {
        val problems = buildList {
            for (lang in LANGUAGES) {
                val tr = translations[lang] ?: continue
                for (name in TranslationExceptions.SAME_AS_ENGLISH[lang].orEmpty()) {
                    if (!matchesEnglish(english, tr, name)) add("$lang: $name is allowed to match English but does not")
                }
                for (name in staleLongerExceptions(english, tr, TranslationExceptions.LONGER_THAN_BUDGET[lang].orEmpty())) {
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

    // Each check catches its fault.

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
