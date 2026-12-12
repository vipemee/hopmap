package io.github.vipemee.hopmap.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** D9: the plain error line of a failed task (the dialog itself is checked on the device). */
class TaskProgressTest {
    @Test
    fun `the error line carries the reason or says unknown, never an empty reason`() {
        val t = "That did not work: %1\$s"
        assertEquals("That did not work: timeout", progressErrorLine(t, "timeout"))
        assertEquals("That did not work: unknown error", progressErrorLine(t, null))
        assertEquals("That did not work: unknown error", progressErrorLine(t, "  "))
    }
}
