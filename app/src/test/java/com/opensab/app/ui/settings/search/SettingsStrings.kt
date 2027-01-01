package com.opensab.app.ui.settings.search

import com.opensab.app.R
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

/** The texts of the app in every language, read from its resources without a device. */
internal object SettingsStrings {

    val languages: List<String> = listOf("en", "es", "de", "fr", "it", "pt")

    private val names: Map<Int, String> by lazy {
        R.string::class.java.fields
            .filter { it.type == Int::class.javaPrimitiveType }
            .associate { it.getInt(null) to it.name }
    }

    private val tables: Map<String, Map<String, String>> by lazy { languages.associateWith(::read) }

    fun nameOf(id: Int): String = names.getValue(id)

    /** By name, as Android would hand them out. */
    fun raw(language: String): Map<String, String> = tables.getValue(language)

    fun of(language: String): (Int) -> String = { id ->
        val name = nameOf(id)
        raw(language)[name] ?: error("$language has no $name")
    }

    private fun read(language: String): Map<String, String> {
        val dir = if (language == "en") "values" else "values-$language"
        val resources = listOf(File("src/main/res"), File("app/src/main/res")).first { it.isDirectory }
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File(resources, "$dir/strings.xml")).documentElement
        return (0 until root.childNodes.length).map(root.childNodes::item)
            .filterIsInstance<Element>()
            .filter { it.tagName == "string" }
            .associate { it.getAttribute("name") to unescape(it.textContent) }
    }

    private fun unescape(text: String): String =
        text.replace("\\n", "\n").replace("\\'", "'").replace("\\\"", "\"")
}
