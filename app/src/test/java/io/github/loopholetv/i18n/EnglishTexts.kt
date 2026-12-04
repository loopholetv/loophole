package io.github.loopholetv.i18n

import android.content.Context
import android.content.res.Resources
import android.os.LocaleList
import androidx.test.core.app.ApplicationProvider
import org.w3c.dom.Element
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

/** One `strings.xml`: translatable strings and plurals (text as Android reads it), and the names marked not translatable. */
data class StringsFile(
    val strings: Map<String, String>,
    val plurals: Map<String, Map<String, String>>,
    val untranslatable: Set<String>,
)

object StringsXml {
    /** `src/main/res/<dir>/<name>`, from the module or the project directory. */
    fun file(dir: String = "values", name: String = "strings.xml"): File =
        listOf("src/main/res/$dir/$name", "app/src/main/res/$dir/$name").map(::File).firstOrNull { it.isFile }
            ?: File("src/main/res/$dir/$name")

    /** All of English: `values/strings.xml`. */
    fun english(): StringsFile = parse(file())

    /** Every English string's text, translatable or not. */
    fun englishStrings(): Map<String, String> = allStrings(file().readText())

    fun parse(file: File): StringsFile = parse(file.readText())

    fun parse(xml: String): StringsFile {
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml.byteInputStream()).documentElement
        val strings = LinkedHashMap<String, String>()
        val plurals = LinkedHashMap<String, Map<String, String>>()
        val untranslatable = LinkedHashSet<String>()
        root.children().forEach { e ->
            val name = e.getAttribute("name")
            if (e.getAttribute("translatable") == "false") {
                untranslatable += name
                return@forEach
            }
            when (e.tagName) {
                "string" -> strings[name] = unescape(e.textContent)
                "plurals" -> plurals[name] = e.children().filter { it.tagName == "item" }
                    .associate { it.getAttribute("quantity") to unescape(it.textContent) }
            }
        }
        return StringsFile(strings, plurals, untranslatable)
    }

    /** Every string's text, translatable or not. */
    fun allStrings(xml: String): Map<String, String> {
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml.byteInputStream()).documentElement
        return root.children().filter { it.tagName == "string" }.associate { it.getAttribute("name") to unescape(it.textContent) }
    }

    /** Each string and plural item as written in the file, before any unescaping: `name` or `name/quantity`. */
    fun rawTexts(xml: String): Map<String, String> {
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml.byteInputStream()).documentElement
        val out = LinkedHashMap<String, String>()
        root.children().forEach { e ->
            val name = e.getAttribute("name")
            when (e.tagName) {
                "string" -> out[name] = e.textContent
                "plurals" -> e.children().filter { it.tagName == "item" }.forEach { out["$name/${it.getAttribute("quantity")}"] = it.textContent }
            }
        }
        return out
    }

    private fun Element.children(): List<Element> =
        (0 until childNodes.length).map { childNodes.item(it) }.filterIsInstance<Element>()

    /**
     * What aapt makes of a resource's text: `\'`, `\"`, `\n`, `\t`, `\uXXXX` and `\\` escapes; double
     * quotes keep the whitespace between them; elsewhere whitespace runs become one space and the ends are trimmed.
     */
    fun unescape(raw: String): String {
        val out = StringBuilder()
        var quoted = false
        var pendingSpace = false
        var i = 0
        fun put(c: Char) {
            if (pendingSpace && out.isNotEmpty()) out.append(' ')
            pendingSpace = false
            out.append(c)
        }
        while (i < raw.length) {
            val c = raw[i]
            when {
                c == '\\' && i + 1 < raw.length -> {
                    val n = raw[i + 1]
                    i += 2
                    when (n) {
                        'n' -> put('\n')
                        't' -> put('\t')
                        'u' -> { put(raw.substring(i, i + 4).toInt(16).toChar()); i += 4 }
                        else -> put(n)
                    }
                    continue
                }
                c == '"' -> quoted = !quoted
                c.isWhitespace() && !quoted -> pendingSpace = true
                else -> put(c)
            }
            i++
        }
        return out.toString()
    }
}

/**
 * The app's English text without Android: `values/strings.xml` read from disk, ids mapped to names
 * through `R`. Plurals use English's rule (1 is `one`, anything else `other`).
 */
object EnglishTexts : Texts {
    private val file = StringsXml.english()
    private val all: Map<String, String> = StringsXml.englishStrings()
    private val stringNames = names("string")
    private val pluralNames = names("plurals")

    override val locale: Locale = Locale.US

    override fun get(id: Int, vararg args: Any): String {
        val name = stringNames[id] ?: error("No string with id $id")
        val text = all[name] ?: error("No string named $name in the English strings")
        return if (args.isEmpty()) text else String.format(Locale.ENGLISH, text, *args)
    }

    override fun plural(id: Int, count: Int, vararg args: Any): String {
        val name = pluralNames[id] ?: error("No plurals with id $id")
        val forms = file.plurals[name] ?: error("No plurals named $name in the English strings")
        val text = forms[if (count == 1) "one" else "other"] ?: forms.getValue("other")
        return String.format(Locale.ENGLISH, text, *(if (args.isEmpty()) arrayOf<Any>(count) else args))
    }

    private fun names(type: String): Map<Int, String> {
        val r = runCatching { Class.forName("io.github.loopholetv.R\$$type") }.getOrNull() ?: return emptyMap()
        return r.fields.filter { it.type == Int::class.javaPrimitiveType }.associate { it.getInt(null) to it.name }
    }
}

/** English text that writes numbers, dates and language names the way [locale] does. */
fun EnglishTexts.inLocale(locale: Locale): Texts = object : Texts by this {
    override val locale: Locale = locale
}

/** The app's resources in [tag]'s language (Robolectric). */
fun resourcesFor(tag: String): Resources =
    ApplicationProvider.getApplicationContext<Context>().localized(LocaleList.forLanguageTags(tag)).resources
