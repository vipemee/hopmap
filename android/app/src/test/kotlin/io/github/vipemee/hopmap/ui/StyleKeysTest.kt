package io.github.vipemee.hopmap.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class StyleKeysTest {
    @Test
    fun `a point that names no sender is this phone, alone or in a group`() {
        assertEquals(StyleKeys.SELF, StyleKeys.keyOf(null, null, null, null))
        assertEquals(StyleKeys.SELF, StyleKeys.keyOf(null, null, "alice", "me"))
        assertEquals(StyleKeys.SELF, StyleKeys.keyOf("alice", "ME", "alice", "me"))
        assertEquals("own:tablet", StyleKeys.keyOf("alice", "tablet", "alice", "me"))
        assertEquals("bob", StyleKeys.keyOf("bob", "b1", "alice", "me"))
    }

    @Test
    fun `the map of a group shows its members and this phone only`() {
        val ids = setOf("me", "b1")
        assertEquals(listOf(true, true, false), listOf(null, "B1", "gone").map { StyleKeys.belongs(it, ids) })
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