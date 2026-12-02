package io.github.loopholetv.i18n

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class LocaleConfigTest {
    private fun source(path: String): File = listOf("src/main/$path", "app/src/main/$path").map(::File).first { it.isFile }

    private fun parse(path: String): Element = DocumentBuilderFactory.newInstance()
        .apply { isNamespaceAware = true }
        .newDocumentBuilder()
        .parse(source(path))
        .documentElement

    private fun Element.children(tag: String): List<Element> =
        getElementsByTagName(tag).let { nodes -> (0 until nodes.length).map { nodes.item(it) as Element } }

    @Test
    fun localesConfigListsTheStarterSet() {
        val tags = parse("res/xml/locales_config.xml").children("locale").map { it.getAttributeNS(ANDROID, "name") }
        assertEquals(listOf("en", "es", "fr", "de", "it", "pt", "nl", "pl", "tr", "ar"), tags)
    }

    @Test
    fun manifestDeclaresIt() {
        val manifest = parse("AndroidManifest.xml")
        val application = manifest.children("application").single()
        assertEquals("@xml/locales_config", application.getAttributeNS(ANDROID, "localeConfig"))
        val main = manifest.children("activity").single { it.getAttributeNS(ANDROID, "name") == ".MainActivity" }
        val changes = main.getAttributeNS(ANDROID, "configChanges").split('|')
        assertTrue(changes.toString(), "locale" in changes && "layoutDirection" in changes)
    }

    private companion object {
        const val ANDROID = "http://schemas.android.com/apk/res/android"
    }
}
