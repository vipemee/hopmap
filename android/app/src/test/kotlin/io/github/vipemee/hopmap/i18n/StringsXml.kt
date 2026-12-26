package io.github.vipemee.hopmap.i18n

import io.github.vipemee.hopmap.R
import io.github.vipemee.hopmap.util.Tr
import org.w3c.dom.Element
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

/** A strings.xml read on the JVM (unit tests run in android/app). */
class StringsXml(folder: String) {
    val strings = LinkedHashMap<String, String>()
    val untranslatable = HashSet<String>()
    val arrays = LinkedHashMap<String, List<String>>()
    val plurals = LinkedHashMap<String, Map<String, String>>()

    init {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/$folder/strings.xml"))
        val nodes = doc.documentElement.childNodes
        for (i in 0 until nodes.length) {
            val e = nodes.item(i) as? Element ?: continue
            val name = e.getAttribute("name")
            when (e.tagName) {
                "string" -> {
                    strings[name] = unescape(e.textContent)
                    if (e.getAttribute("translatable") == "false") untranslatable.add(name)
                }
                "string-array" -> arrays[name] = items(e).map { unescape(it.textContent) }
                "plurals" -> plurals[name] = items(e).associate { it.getAttribute("quantity") to unescape(it.textContent) }
            }
        }
    }

    private fun items(e: Element): List<Element> =
        (0 until e.childNodes.length).mapNotNull { e.childNodes.item(it) as? Element }

    /** The part of Android's resource escaping that these files use. */
    private fun unescape(raw: String): String {
        val s = if (raw.length >= 2 && raw.startsWith("\"") && raw.endsWith("\"")) raw.substring(1, raw.length - 1) else raw
        return Regex("\\\\(.)").replace(s) { if (it.groupValues[1] == "n") "\n" else it.groupValues[1] }
    }
}

/** Plugs values/strings.xml (English, US formats) into [Tr], for the tests that check words. */
object TestStrings {
    private val en by lazy { StringsXml("values") }
    private fun names(c: Class<*>) = c.fields.associate { it.getInt(null) to it.name }
    private val stringNames by lazy { names(R.string::class.java) }
    private val pluralNames by lazy { names(R.plurals::class.java) }

    fun install() {
        Tr.source = object : Tr.Source {
            override val locale: Locale = Locale.US
            override fun text(id: Int, args: Array<out Any>): String {
                val s = en.strings.getValue(stringNames.getValue(id))
                return if (args.isEmpty()) s else String.format(locale, s, *args)
            }
            override fun quantity(id: Int, count: Int, args: Array<out Any>): String {
                val forms = en.plurals.getValue(pluralNames.getValue(id))
                return String.format(locale, forms.getValue(if (count == 1) "one" else "other"), *args)
            }
        }
    }
}
