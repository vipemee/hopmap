package io.github.vipemee.hopmap.location

import io.github.vipemee.hopmap.sync.CycleDecision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** F7: shorter holes and a quicker car stream. Pure rules only; the device behaviour is in the report. */
class F7HolesTest {
    @Test fun `the 12 s fix wait applies while stopped when the satellites are many (the coarse hole cycles, 26 to 28 used)`() {
        // MV12 as built: not while stopped
        assertEquals(5_000L, FixWait.effectiveMaxWaitMs(5_000L, 12_000L, 28, 8, stopped = true, enabled = true))
        // F7: the call site now passes stopped = false for the extension when the setting allows it
        assertEquals(12_000L, FixWait.effectiveMaxWaitMs(5_000L, 12_000L, 28, 8, stopped = false, enabled = true))
        assertEquals(5_000L, FixWait.effectiveMaxWaitMs(5_000L, 12_000L, 5, 8, stopped = false, enabled = true)) // fewer than 8 satellites
    }

    @Test fun `a GPS fix that needs 10 s is no longer cut at 5 s when 12 s apply`() {
        // the first (coarse) fix comes at 1 s; the best accuracy is coarse: the wait ends maxWait after the START
        assertTrue(FixWait.remainingMs(nowMs = 6_000L, startMs = 0L, firstFixMs = 1_000L, bestAccuracyM = 120f, maxWaitMs = 12_000L, timeoutMs = 15_000L, maxAccuracyM = 50f) > 0L)
        assertTrue(FixWait.remainingMs(nowMs = 6_000L, startMs = 0L, firstFixMs = 1_000L, bestAccuracyM = 120f, maxWaitMs = 5_000L, timeoutMs = 15_000L, maxAccuracyM = 50f) <= 0L)
    }

    @Test fun `stationary jump rule is off in the vehicle state and above the bike speed, on otherwise`() {
        assertTrue(PositionPolicy.movingForJump(false, vehicleState = true, speedMps = null, rejectInVehicle = false, bikeMps = 2.5f))
        assertTrue(PositionPolicy.movingForJump(false, false, 3.0f, false, 2.5f))
        assertFalse(PositionPolicy.movingForJump(false, false, 1.0f, false, 2.5f))
        assertFalse(PositionPolicy.movingForJump(false, true, 9f, true, 2.5f)) // the setting asks for the old rule
        assertTrue(PositionPolicy.movingForJump(true, false, null, true, 2.5f))
    }

    @Test fun `the takeover grace in vehicle is 25 to 45 s`() {
        // factor 1.5, minimum 25 s, fixed 120 s as the ceiling
        assertEquals(25_000L, CycleDecision.graceFor(15_000L, 1.5f, 25_000L, 120_000L))
        assertEquals(30_000L, CycleDecision.graceFor(20_000L, 1.5f, 25_000L, 120_000L))
        assertEquals(45_000L, CycleDecision.graceFor(30_000L, 1.5f, 25_000L, 120_000L))
    }
}
