package io.github.vipemee.hopmap.location

import org.junit.Assert.assertEquals
import org.junit.Test

/** MV12: the fix wait is 10 s instead of 5 s only with 8 or more satellites used and a state that is not stopped. */
class Mv12Test {
    private fun eff(sats: Int, stopped: Boolean = false, enabled: Boolean = true) = FixWait.effectiveMaxWaitMs(5_000L, 10_000L, sats, 8, stopped, enabled)

    @Test fun `8 or more satellites and not stopped extends the wait`() {
        assertEquals(10_000L, eff(8))
        assertEquals(10_000L, eff(17))
    }

    @Test fun `fewer satellites, unknown count, stopped state or switched off keep 5 s`() {
        assertEquals(5_000L, eff(7))
        assertEquals(5_000L, eff(-1))
        assertEquals(5_000L, eff(12, stopped = true))
        assertEquals(5_000L, eff(12, enabled = false))
    }

    @Test fun `the extension never shortens the base wait`() {
        assertEquals(8_000L, FixWait.effectiveMaxWaitMs(8_000L, 3_000L, 12, 8, false, true))
    }

    @Test fun `a coarse fix at 2 s ends the wait at 5 s with 7 satellites and at 10 s with 9`() {
        val start = 0L; val first = 2_000L
        // best fix coarse: the wait ends maxWait after the START (FixWait rule), so the extension matters
        assertEquals(3_000L, FixWait.remainingMs(2_000L, start, first, 300f, eff(7), 15_000L, 100f))
        assertEquals(8_000L, FixWait.remainingMs(2_000L, start, first, 300f, eff(9), 15_000L, 100f))
    }

    @Test fun `the 15 s timeout still caps the extended wait`() {
        assertEquals(1_000L, FixWait.remainingMs(14_000L, 0L, 6_000L, 5f, 20_000L, 15_000L, 100f))
    }
}
