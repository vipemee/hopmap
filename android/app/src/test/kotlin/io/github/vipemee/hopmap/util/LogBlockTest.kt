package io.github.vipemee.hopmap.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** CR-B13: a crash stack keeps a larger cap than the 400-character line cap, also in the export. */
class LogBlockTest {
    private val stack = (1..60).joinToString("\n") { "at some.pkg.Class$it.method(File.kt:$it)" } // about 2,000 characters

    @Test fun `an ordinary line is cut at the line cap`() {
        assertTrue(LogFile.capLine("Tag: " + stack.replace("\n", " "), 400).length < 450)
    }

    @Test fun `a block line survives the export tail up to the block cap`() {
        val line = "2026-12-20 10:00:00 Crash: ${LogFile.BLOCK_MARK}" + LogFile.capLine(stack, 4000)
        val out = LogFile.lastLines(line + "\n" + "2026-12-20 10:00:01 Other: " + "x".repeat(900), 10, 400, 4000)
        val lines = out.lines()
        assertEquals(2, lines.size)
        assertTrue(lines[0].length > 1500) // the stack is kept
        assertTrue(lines[1].length < 450) // the ordinary long line is cut
    }
}
