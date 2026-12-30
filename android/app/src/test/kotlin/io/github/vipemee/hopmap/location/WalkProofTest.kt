package io.github.vipemee.hopmap.location

import org.junit.Assert.assertEquals
import org.junit.Test

/** A3 of docs/AUDIT-RECORDING.md: the extra position that turns "stopped" into "walking" at once. */
class WalkProofTest {
    private val t = 1_800_000_000_000L

    /** A check that asks for an extra position (a distance at a walking pace, or a walking speed), then that position. */
    private fun state(provider: String, speed: Float?, steps: Long?, extraSteps: Long?, first: Float? = 0f): MovementState {
        val m = MovementStateMachine(state = MovementState.STOPPED)
        fun see(atS: Int, p: String, v: Float?, n: Long?, probation: Boolean, distM: Float) = m.evaluate(
            moving = true, speedMps = v, speedAgeMs = 0L, nowMs = t + atS * 1000L, vehicleSpeedMps = 4f, walkingSpeedMps = 0.5f, speedMaxAgeMs = 300_000L,
            upgradeConfirmMs = 60_000L, downgradeAfterMs = 300_000L, stepsDelta = n, vehicleHoldMs = 900_000L, speedAccM = 8f, speedProvider = p, gate = VehicleGate(),
            stepsPerS = n?.let { it / 60f }, displacementM = distM, displacementAccSumM = 16f, displacementDtMs = 250_000L, probation = probation, stepsDtMs = 60_000L,
        )
        see(0, "gps", first, steps, false, 300f)
        assertEquals("walk", m.lastDecision?.probation)
        see(12, provider, speed, extraSteps, true, 310f)
        return m.state
    }

    @Test fun `a position that is not of the GPS confirms no walk`() = assertEquals(MovementState.STOPPED, state("fused", 9.4f, null, null))

    @Test fun `no step since the last check, none during the wait, is no walk`() = assertEquals(MovementState.STOPPED, state("gps", 1.2f, 0L, 0L, first = 1.2f))

    @Test fun `steps, at either moment, confirm it`() {
        assertEquals(MovementState.WALKING, state("gps", 1.2f, 80L, 0L, first = 1.2f))
        assertEquals(MovementState.WALKING, state("gps", 1.2f, 0L, 15L, first = 1.2f))
    }

    @Test fun `without a step counter the GPS alone decides, as before`() {
        assertEquals(MovementState.WALKING, state("gps", 1.2f, null, null, first = 1.2f))
        assertEquals(MovementState.WALKING, state("gps", 0f, null, null))
    }
}
