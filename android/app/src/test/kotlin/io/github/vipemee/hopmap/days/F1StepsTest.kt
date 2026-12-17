package io.github.vipemee.hopmap.days

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/** F1: a zero from a counter that never proved itself is unknown, not "no steps"; reboot and day total stay right. */
class F1StepsTest {
    private val h = 3_600_000L

    @Test fun `a counter that never gave steps is not alive, its zero is unknown`() {
        assertFalse(StepEvidence.alive(0L, 1_000_000L, 48 * h))
        assertNull(StepEvidence.known(0L, false))
    }

    @Test fun `a counter alive within the window keeps its zero as a real zero`() {
        val now = 100 * h
        assertTrue(StepEvidence.alive(now - 47 * h, now, 48 * h))
        assertEquals(0L, StepEvidence.known(0L, true))
        assertFalse(StepEvidence.alive(now - 49 * h, now, 48 * h))
    }

    @Test fun `a non-zero delta is always kept`() {
        assertEquals(12L, StepEvidence.known(12L, false))
    }

    @Test fun `first read and reboot give no per point delta`() {
        assertNull(StepEvidence.rawDelta(-1L, 500L))
        assertNull(StepEvidence.rawDelta(9000L, 40L))
        assertEquals(30L, StepEvidence.rawDelta(100L, 130L))
    }

    @Test fun `reboot counts the new value in the day total once`() {
        val z = ZoneId.of("UTC")
        val noon = 1_800_000_000_000L
        val r = StepLedger.add(9000L, noon - 600_000L, 40L, noon, z)
        assertTrue(r.reboot)
        assertEquals(40L, r.perDate.values.sum())
    }

    @Test fun `the log line has no coordinates and shows unknown`() {
        val line = StepEvidence.diagLine("listener", 12345L, 800L, 1500L, 61_000L, null, 0L, false, true)
        assertTrue(line, "delta=unknown" in line && "counter=12345" in line && "baseline_age=61.0s" in line)
    }

    @Test fun `log only the interesting reads`() {
        assertTrue(StepEvidence.shouldLog(5L, true, true, 0L, 600_000L))
        assertFalse(StepEvidence.shouldLog(0L, true, true, 1_000L, 600_000L))
        assertTrue(StepEvidence.shouldLog(0L, false, true, 1_000L, 600_000L))
        assertTrue(StepEvidence.shouldLog(null, false, false, 700_000L, 600_000L))
    }
}
