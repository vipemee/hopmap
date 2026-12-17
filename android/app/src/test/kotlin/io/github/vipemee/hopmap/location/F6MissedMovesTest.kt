package io.github.vipemee.hopmap.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F6: a ride and a walk that the state machine missed on 2026-12-17 (19 minutes of a car ride labelled stopped; a walk labelled stopped for 6 to 9 minutes).
 * Shapes only: times, speeds, accuracies, displacements. Invented numbers, no coordinates.
 */
class F6MissedMovesTest {
    private fun at(h: Int, m: Int, s: Int = 0) = ((h * 60L + m) * 60L + s) * 1000L

    private val off = VehicleGate(dispMinDtMs = 0L, walkProbation = false)

    private fun eval(
        m: MovementStateMachine, now: Long, speed: Float?, acc: Float?, provider: String?, gate: VehicleGate,
        dispM: Float? = null, dispAcc: Float? = null, dispDtS: Long = 0L, probation: Boolean = false, moving: Boolean = true,
    ): MovementState = m.evaluate(
        moving = moving, speedMps = speed, speedAgeMs = 0L, nowMs = now, vehicleSpeedMps = 4f, walkingSpeedMps = 0.5f,
        speedMaxAgeMs = 300_000L, upgradeConfirmMs = 60_000L, downgradeAfterMs = 300_000L, vehicleHoldMs = 900_000L,
        speedAccM = acc, speedProvider = provider, gate = gate, stepsPerS = 0f,
        displacementM = dispM, displacementAccSumM = dispAcc, displacementDtMs = dispDtS * 1000L, probation = probation,
    )

    @Test fun `a borrowed fused fix with a 2_9 m per s displacement asks for a vehicle probation, the own GPS fix upgrades at once`() {
        val m = MovementStateMachine(state = MovementState.STOPPED)
        // 17:49:30: the cycle's fix is a borrowed fused one (speed ignored), 511 m from the previous accepted fix, 178 s earlier, accuracy sum 7.6 m
        assertEquals(MovementState.STOPPED, eval(m, at(17, 49, 30), 0.0f, 3.8f, "fused", VehicleGate(), 511f, 7.6f, 178))
        assertTrue("probation asked", m.probationWanted)
        assertEquals("disp", m.lastDecision?.probation)
        // the own GPS fix 12 s later reads 10 m/s with 4 m accuracy
        assertEquals(MovementState.VEHICLE, eval(m, at(17, 49, 42), 10f, 4f, "gps", VehicleGate(), 540f, 8f, 190, probation = true))
    }

    @Test fun `the same cycle without the rule stays stopped and asks nothing (the old behaviour, 19 minutes)`() {
        val m = MovementStateMachine(state = MovementState.STOPPED)
        eval(m, at(17, 49, 30), 0.0f, 3.8f, "fused", off, 511f, 7.6f, 178)
        assertFalse(m.probationWanted)
        assertEquals(MovementState.STOPPED, eval(m, at(17, 49, 42), 10f, 4f, "gps", off, 540f, 8f, 190, probation = true))
    }

    @Test fun `a probation fix that does not confirm the ride leaves the state alone`() {
        val m = MovementStateMachine(state = MovementState.STOPPED)
        eval(m, at(17, 49, 30), null, 3.8f, "fused", VehicleGate(), 511f, 7.6f, 178)
        assertTrue(m.probationWanted)
        assertEquals(MovementState.STOPPED, eval(m, at(17, 49, 42), 0.2f, 4f, "gps", VehicleGate(), probation = true))
    }

    @Test fun `zero doppler with 1_5 m per s displacement - walking probation, then walking at once (13_01 shape)`() {
        val m = MovementStateMachine(state = MovementState.STOPPED)
        assertEquals(MovementState.STOPPED, eval(m, at(13, 1, 28), 0.0f, 7.2f, "gps", VehicleGate(), 263f, 12f, 178, moving = false))
        assertTrue(m.probationWanted)
        assertEquals("walk", m.lastDecision?.probation)
        assertEquals(MovementState.WALKING, eval(m, at(13, 1, 41), 0.0f, 6.5f, "gps", VehicleGate(), 270f, 11f, 191, probation = true, moving = false))
    }

    @Test fun `a first reading of 1_24 m per s from a good fix asks one extra fix, the second agreeing makes it walking (13_04 shape)`() {
        val m = MovementStateMachine(state = MovementState.STOPPED)
        eval(m, at(13, 4, 29), 1.24f, 4.0f, "gps", VehicleGate(), 240f, 8f, 181)
        assertTrue(m.probationWanted)
        assertEquals(MovementState.WALKING, eval(m, at(13, 4, 41), 1.3f, 4.0f, "gps", VehicleGate(), probation = true))
    }

    @Test fun `without the walking probation the 60 s timer applies and the next cycle came 179 s later`() {
        val m = MovementStateMachine(state = MovementState.STOPPED)
        eval(m, at(13, 4, 29), 1.24f, 4.0f, "gps", off)
        assertFalse(m.probationWanted)
        assertEquals(MovementState.STOPPED, eval(m, at(13, 4, 41), 1.3f, 4.0f, "gps", off, probation = true))
    }

    @Test fun `a stay with GPS drift does not trigger anything`() {
        val m = MovementStateMachine(state = MovementState.STOPPED)
        // 100 m apart with 40 m of accuracy sum (2.5 times, not 5) over 20 minutes
        eval(m, at(10, 0), 0.0f, 20f, "gps", VehicleGate(), 100f, 40f, 1200, moving = false)
        assertFalse(m.probationWanted); assertFalse(m.displacementSeen)
        // 40 m apart with 10 m accuracy sum (4 times) over 20 minutes
        eval(m, at(10, 20), 0.0f, 5f, "gps", VehicleGate(), 40f, 10f, 1200, moving = false)
        assertFalse(m.probationWanted)
    }

    @Test fun `a stay of 20 minutes that really moved 300 m (0_25 m per s) asks for a quick next check but no probation`() {
        val m = MovementStateMachine(state = MovementState.STOPPED)
        eval(m, at(10, 0), 0.0f, 5f, "gps", VehicleGate(), 300f, 10f, 1200, moving = false)
        assertFalse(m.probationWanted)
        assertTrue(m.displacementSeen)
    }

    @Test fun `next check cap and the single coarse retry`() {
        // displacement seen while stopped: within 60 s instead of 15 minutes
        assertEquals(60_000L, NextCycle.cap(900_000L, MovementState.STOPPED, true, 60_000L, NextCycle.RETRY_NONE, 60_000L, 90_000L, 0.5))
        // not stopped: the planned interval stays
        assertEquals(30_000L, NextCycle.cap(30_000L, MovementState.VEHICLE, true, 60_000L, NextCycle.RETRY_NONE, 60_000L, 90_000L, 0.5))
        // a coarse cycle arms one retry at 60 to 90 s, a second coarse one spends it, a usable one clears it
        var r = NextCycle.retryAfter(NextCycle.RETRY_NONE, true)
        assertEquals(NextCycle.RETRY_ARMED, r)
        assertEquals(75_000L, NextCycle.cap(1_200_000L, MovementState.STOPPED, false, 60_000L, r, 60_000L, 90_000L, 0.5))
        r = NextCycle.retryAfter(r, true)
        assertEquals(NextCycle.RETRY_SPENT, r)
        assertEquals(1_200_000L, NextCycle.cap(1_200_000L, MovementState.STOPPED, false, 60_000L, r, 60_000L, 90_000L, 0.5))
        assertEquals(NextCycle.RETRY_NONE, NextCycle.retryAfter(r, false))
        // off (0) keeps the plan
        assertEquals(1_200_000L, NextCycle.cap(1_200_000L, MovementState.STOPPED, false, 60_000L, NextCycle.RETRY_ARMED, 0L, 0L, 0.5))
    }
}
