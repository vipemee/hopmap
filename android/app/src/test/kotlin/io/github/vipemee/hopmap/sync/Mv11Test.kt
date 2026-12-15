package io.github.vipemee.hopmap.sync

import org.junit.Assert.assertEquals
import org.junit.Test

/** MV11: the alarm takes over a late cycle after about twice the planned interval, not after a fixed 120 s. */
class Mv11Test {
    private val fixed = 120_000L

    @Test fun `a vehicle cycle planned at 15 to 30 s is taken over after 30 to 60 s`() {
        assertEquals(30_000L, CycleDecision.graceFor(15_000L, 2f, 30_000L, fixed)) // 2 x 15 = 30
        assertEquals(46_000L, CycleDecision.graceFor(23_000L, 2f, 30_000L, fixed))
        assertEquals(60_000L, CycleDecision.graceFor(30_000L, 2f, 30_000L, fixed))
    }

    @Test fun `never below the minimum and never above the old fixed grace`() {
        assertEquals(30_000L, CycleDecision.graceFor(5_000L, 2f, 30_000L, fixed))
        assertEquals(120_000L, CycleDecision.graceFor(900_000L, 2f, 30_000L, fixed))
    }

    @Test fun `factor 0 or unknown interval keeps the fixed grace`() {
        assertEquals(120_000L, CycleDecision.graceFor(20_000L, 0f, 30_000L, fixed))
        assertEquals(120_000L, CycleDecision.graceFor(0L, 2f, 30_000L, fixed))
    }

    @Test fun `a cycle 55 s late is now taken over, it was left to the service before`() {
        val due = 1_000_000L
        val now = due + 55_000L
        val g = CycleDecision.graceFor(23_000L, 2f, 30_000L, fixed)
        assertEquals(CycleDecision.Action.RUN_SERVICE_OVERDUE, CycleDecision.decide(true, false, due, now, g))
        assertEquals(CycleDecision.Action.LEAVE_TO_SERVICE, CycleDecision.decide(true, false, due, now, fixed))
        // on time: still left to the service
        assertEquals(CycleDecision.Action.LEAVE_TO_SERVICE, CycleDecision.decide(true, false, due, due + 20_000L, g))
    }
}
