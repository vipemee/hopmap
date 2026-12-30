package io.github.vipemee.hopmap.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A1 of docs/AUDIT-RECORDING.md: a movement brings the next check forward, it never puts it off. */
class MotionTriggerTest {
    private val t = 1_800_000_000_000L

    @Test fun `only a stopped phone begins to move`() {
        assertTrue(MotionTrigger.counts(MovementState.STOPPED))
        assertFalse(MotionTrigger.counts(MovementState.WALKING))
        assertFalse(MotionTrigger.counts(MovementState.VEHICLE))
    }

    @Test fun `the check comes at the earlier of the pause between two checks and the planned time`() {
        assertEquals(50_000L, MotionTrigger.waitMs(t + 10_000L, t, 60_000L, t + 900_000L)) // just checked: a pause first
        assertEquals(0L, MotionTrigger.waitMs(t + 300_000L, t, 60_000L, t + 900_000L)) // checked long ago: now
        assertEquals(20_000L, MotionTrigger.waitMs(t + 10_000L, t, 60_000L, t + 30_000L)) // a check was planned sooner anyway
        assertEquals(0L, MotionTrigger.waitMs(t + 40_000L, t, 60_000L, t + 30_000L)) // already due
    }
}
