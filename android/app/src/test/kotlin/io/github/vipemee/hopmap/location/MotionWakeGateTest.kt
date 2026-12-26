package io.github.vipemee.hopmap.location

import io.github.vipemee.hopmap.location.MotionWakeGate.Source.MOTION_DETECT
import io.github.vipemee.hopmap.location.MotionWakeGate.Source.SIGNIFICANT_MOTION
import io.github.vipemee.hopmap.location.TriggerGate.Verdict.ACCEPT
import io.github.vipemee.hopmap.location.TriggerGate.Verdict.SUPPRESS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** AT2: the cooldown of the two wake-up sensors. */
class MotionWakeGateTest {
    private val gate = MotionWakeGate { 180_000L }

    @Test fun `handling the phone gives one cycle per cooldown`() {
        assertEquals(ACCEPT, gate.onTrigger(MOTION_DETECT, 1_000L))
        for (i in 1..10) assertEquals(SUPPRESS, gate.onTrigger(MOTION_DETECT, 1_000L + i * 10_000L))
        assertFalse(gate.takePending(MOTION_DETECT, 180_999L))
        assertTrue(gate.takePending(MOTION_DETECT, 181_000L))
        assertFalse(gate.takePending(MOTION_DETECT, 500_000L))
    }

    @Test fun `a motion detect cycle never delays significant motion`() {
        gate.onTrigger(MOTION_DETECT, 1_000L)
        assertEquals(ACCEPT, gate.onTrigger(SIGNIFICANT_MOTION, 31_000L))
    }

    @Test fun `after a significant motion cycle motion detect waits, and a waiting one is dropped by the newer cycle`() {
        gate.onTrigger(SIGNIFICANT_MOTION, 1_000L)
        assertEquals(SUPPRESS, gate.onTrigger(MOTION_DETECT, 6_000L))
        assertEquals(181_000L, gate.pendingDueAt(MOTION_DETECT))
        assertEquals(ACCEPT, gate.onTrigger(SIGNIFICANT_MOTION, 200_000L))
        assertEquals(null, gate.pendingDueAt(MOTION_DETECT))
    }
}
