package io.github.vipemee.hopmap.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class StyleKeysTest {
    @Test
    fun `in solo mode my own point is own self, never pt`() {
        assertEquals("own:self", StyleKeys.keyOf(null, null, null, "me", solo = true, i = 3))
        assertEquals("pt:3", StyleKeys.keyOf(null, null, null, "me", solo = false, i = 3))
    }

    @Test
    fun `leftover styles of earlier group tests do not change the solo frog`() {
        val leftovers = mapOf("pt" to 0, "abc123" to 1, "own:self" to 3, "own:other" to 2)
        assertEquals(0, StyleKeys.styleFor("own:self", leftovers, solo = true, count = 8))
        assertEquals(0, StyleKeys.styleFor("own:self", emptyMap(), solo = true, count = 8))
    }

    @Test
    fun `in a group a stored style is kept and a new device takes the first free one`() {
        val stored = mapOf("own:self" to 0, "x" to 1)
        assertEquals(1, StyleKeys.styleFor("x", stored, solo = false, count = 8))
        assertEquals(2, StyleKeys.styleFor("y", stored, solo = false, count = 8))
        assertEquals(0, StyleKeys.styleFor("own:self", emptyMap(), solo = false, count = 8))
    }
}