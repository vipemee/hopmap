package io.github.vipemee.hopmap.location

import org.junit.Assert.assertEquals
import org.junit.Test

/** A2 of docs/AUDIT-RECORDING.md: a ride that ended leaves nothing behind that could bring it back without a new proof. */
class GhostDriveTest {
    private val t = 1_800_000_000_000L

    private fun MovementStateMachine.see(atS: Int, speed: Float?, provider: String = "gps") = evaluate(
        moving = true, speedMps = speed, speedAgeMs = 0L, nowMs = t + atS * 1000L, vehicleSpeedMps = 4f, walkingSpeedMps = 0.5f, speedMaxAgeMs = 300_000L,
        upgradeConfirmMs = 60_000L, downgradeAfterMs = 300_000L, stepsDelta = 0L, vehicleHoldMs = 900_000L, speedAccM = 5f, speedProvider = provider, gate = VehicleGate(),
        stepsPerS = 0f, stepsDtMs = 60_000L,
    )

    @Test fun `parked, then two positions without a speed indoors, is not a new drive`() {
        val m = MovementStateMachine(state = MovementState.VEHICLE, lastVehicleSpeedAtMs = t)
        m.see(15, 0f); m.see(75, 0f); m.see(140, 0f)
        assertEquals(MovementState.STOPPED, m.state)
        m.see(200, null, "fused"); m.see(265, null, "fused")
        assertEquals(MovementState.STOPPED, m.state)
    }

    @Test fun `the next real drive is seen as before`() {
        val m = MovementStateMachine(state = MovementState.VEHICLE, lastVehicleSpeedAtMs = t)
        m.see(15, 0f); m.see(75, 0f); m.see(140, 0f)
        m.see(200, 9f); m.see(260, 9f); m.see(320, 9f)
        assertEquals(MovementState.VEHICLE, m.state)
    }

    @Test fun `a red light keeps the hold`() {
        val m = MovementStateMachine(state = MovementState.VEHICLE, lastVehicleSpeedAtMs = t)
        m.see(15, 0f); m.see(30, null, "fused")
        assertEquals(MovementState.VEHICLE, m.state)
        assertEquals(t, m.lastVehicleSpeedAtMs)
    }
}
