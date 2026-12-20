package io.github.vipemee.hopmap.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** CR-I4: the watchdog must not run in a process that never shows a screen (release builds). */
class MainWatchdogTest {
    @Test fun `release build with no visible activity does not run`() = assertFalse(MainWatchdog.shouldRun(0, false))
    @Test fun `release build with a visible activity runs`() = assertTrue(MainWatchdog.shouldRun(1, false))
    @Test fun `debug build always runs`() = assertTrue(MainWatchdog.shouldRun(0, true))
}
