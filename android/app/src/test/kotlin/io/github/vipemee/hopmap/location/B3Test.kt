package io.github.vipemee.hopmap.location

import io.github.vipemee.hopmap.sync.UploadBackoff
import io.github.vipemee.hopmap.util.UsageStats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class B3Test {

    // ---- B3-1: trigger cooldown
    @Test
    fun `three triggers within 40 seconds advance one cycle, the others are suppressed`() {
        val g = TriggerGate { 180_000L }
        assertEquals(TriggerGate.Verdict.ACCEPT, g.onTrigger(1_000_000L))
        assertEquals(TriggerGate.Verdict.SUPPRESS, g.onTrigger(1_018_000L))
        assertEquals(TriggerGate.Verdict.SUPPRESS, g.onTrigger(1_038_000L))
    }

    @Test
    fun `a trigger inside the cooldown is delivered once when the cooldown ends`() {
        val g = TriggerGate { 180_000L }
        g.onTrigger(1_000_000L)
        g.onTrigger(1_050_000L)
        assertEquals(1_180_000L, g.pendingDueAt())
        assertFalse(g.takePending(1_100_000L))
        assertTrue(g.takePending(1_180_000L))
        assertFalse(g.takePending(1_190_000L))     // once
        assertNull(g.pendingDueAt())
    }

    @Test
    fun `a trigger after the cooldown is accepted at once, cooldown 0 means every trigger`() {
        val g = TriggerGate { 180_000L }
        g.onTrigger(1_000_000L)
        assertEquals(TriggerGate.Verdict.ACCEPT, g.onTrigger(1_200_000L))
        val off = TriggerGate { 0L }
        assertEquals(TriggerGate.Verdict.ACCEPT, off.onTrigger(5L))
        assertEquals(TriggerGate.Verdict.ACCEPT, off.onTrigger(6L))
    }

    @Test
    fun `a storm of 100 triggers an hour gives at most 20 early cycles`() {
        val g = TriggerGate { 180_000L }
        var accepted = 0
        var t = 0L
        repeat(100) { t += 36_000L; if (g.onTrigger(t) == TriggerGate.Verdict.ACCEPT) accepted++ }
        assertTrue("accepted=$accepted", accepted <= 20)
    }

    // ---- B3-3: fix wait
    private fun left(now: Long, first: Long, acc: Float?) = FixWait.remainingMs(now, 0L, first, acc, 5_000L, 15_000L, 100f)

    @Test
    fun `without any fix the wait goes to the timeout`() = assertEquals(10_000L, left(5_000L, 0L, null))

    @Test
    fun `a lone coarse fix at 7 seconds ends the wait at once, not after 12 or 15 seconds`() {
        assertTrue(left(7_000L, 7_000L, 7042f) <= 0L)
    }

    @Test
    fun `a coarse fix at 1 second still gets the start plus the maximum wait`() {
        assertEquals(4_000L, left(1_000L, 1_000L, 500f))
        assertTrue(left(5_000L, 1_000L, 500f) <= 0L)
    }

    @Test
    fun `a usable but unqualified fix waits the maximum after the first, never beyond the timeout`() {
        assertEquals(5_000L, left(3_000L, 3_000L, 60f))
        assertEquals(1_000L, FixWait.remainingMs(14_000L, 0L, 13_000L, 60f, 5_000L, 15_000L, 100f))
        assertTrue(FixWait.remainingMs(15_000L, 0L, 13_000L, 60f, 5_000L, 15_000L, 100f) <= 0L)
    }

    // ---- B3-2: network backoff steps
    @Test
    fun `network backoff is 1, 2, 5, 15 minutes by default and resets by the caller`() {
        val s = UploadBackoff.parseNetSteps("")
        assertEquals(listOf(1L, 2L, 5L, 15L), s)
        assertEquals(60_000L, UploadBackoff.delayMs(1, s))
        assertEquals(900_000L, UploadBackoff.delayMs(9, s))
        assertTrue(UploadBackoff.waiting(2, 1_000_000L, 1_060_000L, s))
        assertFalse(UploadBackoff.waiting(2, 1_000_000L, 1_120_000L, s))
        assertFalse(UploadBackoff.waiting(0, 1_000_000L, 1_000_001L, s))
        assertEquals(listOf(3L, 7L), UploadBackoff.parseNetSteps("3, 7"))
    }

    // ---- counters
    @Test
    fun `the hourly line counts triggers, coarse cycles, wasted seconds, skipped slots and failed requests`() {
        val lines = ArrayList<String>()
        var now = 0L
        val u = UsageStats(nowMs = { now }, sink = { lines.add(it) }, intervalMs = 3_600_000L)
        u.motionTrigger(true); u.motionTrigger(false); u.motionTrigger(false)
        u.coarseCycle(12_000L)
        u.backedOffSlot()
        u.httpRequest("PUT:pos(failed)", 100, 0)
        u.httpRequest("GET:hist", 0, 10)
        now = 3_700_000L
        u.flush(now)
        val l = lines.last()
        assertTrue(l, l.contains("motion_triggers=1 motion_suppressed=2"))
        assertTrue(l, l.contains("coarse_fix_cycles=1 wasted_gnss_s=12"))
        assertTrue(l, l.contains("slots_backed_off=1"))
        assertTrue(l, l.contains("http_failed=1"))
    }
}
