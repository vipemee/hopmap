package io.github.vipemee.hopmap.i18n

import io.github.vipemee.hopmap.ui.NumRowRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** values-fr must say everything values says, with the same arguments. */
class I18nTest {
    private val en = StringsXml("values")
    private val fr = StringsXml("values-fr")

    /** Format arguments as "position:conversion", sorted: "%1$s", "%2$,d" -> [1:s, 2:d]. */
    private fun args(s: String): List<String> {
        var next = 0
        return Regex("%(%|(?:(\\d+)\\$)?[-#+ 0,(]*\\d*(?:\\.\\d+)?([a-zA-Z]))").findAll(s)
            .filter { it.groupValues[1] != "%" }
            .map { "${it.groupValues[2].ifEmpty { (++next).toString() }}:${it.groupValues[3]}" }
            .sorted().toList()
    }

    @Test fun sameNames() {
        assertEquals("strings", en.strings.keys - en.untranslatable, fr.strings.keys.toSet())
        assertEquals("arrays", en.arrays.keys.toSet(), fr.arrays.keys.toSet())
        assertEquals("plurals", en.plurals.keys.toSet(), fr.plurals.keys.toSet())
    }

    @Test fun sameFormatArguments() {
        for ((name, s) in fr.strings) assertEquals(name, args(en.strings.getValue(name)), args(s))
        for ((name, items) in fr.arrays) {
            assertEquals(name, en.arrays.getValue(name).map { args(it) }, items.map { args(it) })
        }
        for ((name, forms) in fr.plurals) {
            val expected = args(en.plurals.getValue(name).getValue("other"))
            assertTrue("$name needs one and other", forms.keys.containsAll(listOf("one", "other")))
            for ((q, s) in forms) assertEquals("$name/$q", expected, args(s))
        }
    }

    @Test fun nothingIsEmpty() {
        for ((name, s) in fr.strings) assertTrue(name, s.isNotBlank())
    }

    /** The numeric settings find out from their label whether 0 is allowed: French must give the same answer. */
    @Test fun numericSettingsAcceptZeroAlike() {
        for ((name, s) in en.strings) {
            if (name.startsWith("set_")) assertEquals(name, NumRowRule.acceptsZero(s), NumRowRule.acceptsZero(fr.strings.getValue(name)))
        }
    }
}
