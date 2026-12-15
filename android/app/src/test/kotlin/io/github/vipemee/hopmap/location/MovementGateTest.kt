package io.github.vipemee.hopmap.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** B2-2 / B2-3: vehicle evidence gating, the hold override, the decision text. Invented numbers only. */
class MovementGateTest {

    private val gate = VehicleGate()
    /** MV9 made the accelerometer alone no evidence of a walk; the vehicle-gating tests below check the vehicle rules with the older walking rule. */
    private val oldWalk = VehicleGate(walkNeedsEvidence = false)

    private fun eval(
        m: MovementStateMachine, now: Long, speed: Float?, acc: Float? = 8f, provider: String? = "gps",
        implied: Float? = null, pairs: Int = 0, span: Long = 0L, gate: VehicleGate? = this.gate, moving: Boolean = true,
    ): MovementState = m.evaluate(
        moving = moving, speedMps = speed, speedAgeMs = 0L, nowMs = now, vehicleSpeedMps = 4f, walkingSpeedMps = 0.5f,
        speedMaxAgeMs = 300_000L, upgradeConfirmMs = 60_000L, downgradeAfterMs = 300_000L, vehicleHoldMs = 900_000L,
        impliedSpeedMps = implied, impliedPairs = pairs, impliedSpanMs = span, speedAccM = acc, speedProvider = provider, gate = gate,
    )

    @Test
    fun `one coarse fused reading at vehicle speed neither upgrades nor arms the hold`() {
        val m = MovementStateMachine(state = MovementState.WALKING)
        eval(m, 0, 3.5f.let { 5f }, acc = 49f, provider = "fused", gate = oldWalk)
        assertEquals(0L, m.lastVehicleSpeedAtMs)
        // the cycles after it have no speed: nothing is held, the phone stays walking
        for (i in 1..10) assertEquals(MovementState.WALKING, eval(m, i * 30_000L, null, acc = 100f, provider = "gps", gate = oldWalk))
        assertTrue(m.lastDecision!!.describe().contains("cand=walking"))
    }

    @Test
    fun `the old rule (no gate) still takes the same fused reading as vehicle evidence`() {
        val m = MovementStateMachine(state = MovementState.WALKING)
        eval(m, 1_000, 5f, acc = 49f, provider = "fused", gate = null)
        assertEquals(1_000L, m.lastVehicleSpeedAtMs)
    }

    @Test
    fun `a good gps reading must be confirmed by a second one`() {
        val m = MovementStateMachine(state = MovementState.WALKING)
        eval(m, 1_000, 6f)
        assertEquals(0L, m.lastVehicleSpeedAtMs)           // first hit alone: unconfirmed
        assertEquals(1, m.vehicleHits)
        eval(m, 31_000, 6f)
        assertEquals(31_000L, m.lastVehicleSpeedAtMs)      // second within the window: confirmed
        eval(m, 61_000, 6f)
        assertEquals(MovementState.VEHICLE, eval(m, 92_000, 6f))
    }

    @Test
    fun `two hits too far apart are two single hits`() {
        val m = MovementStateMachine(state = MovementState.WALKING)
        eval(m, 1_000, 6f)
        eval(m, 400_000, 6f)
        assertEquals(0L, m.lastVehicleSpeedAtMs)
        assertEquals(1, m.vehicleHits)
    }

    @Test
    fun `a single good hit is confirmed when the speed between good fixes agrees`() {
        val m = MovementStateMachine(state = MovementState.WALKING)
        eval(m, 1_000, 6f, implied = 5.5f, pairs = 4, span = 120_000L)
        assertEquals(1_000L, m.lastVehicleSpeedAtMs)
    }

    @Test
    fun `implied speed over a short burst is not evidence`() {
        val m = MovementStateMachine(state = MovementState.WALKING)
        eval(m, 1_000, null, acc = null, provider = "network", implied = 9f, pairs = 3, span = 5_000L)
        assertEquals(0L, m.lastVehicleSpeedAtMs)
        eval(m, 31_000, null, acc = null, provider = "network", implied = 9f, pairs = 3, span = 60_000L)
        assertEquals(31_000L, m.lastVehicleSpeedAtMs)
    }

    @Test
    fun `a slow reading breaks a run of hits`() {
        val m = MovementStateMachine(state = MovementState.WALKING)
        eval(m, 1_000, 6f)
        eval(m, 20_000, 1f)
        eval(m, 40_000, 6f)
        assertEquals(1, m.vehicleHits)
        assertEquals(0L, m.lastVehicleSpeedAtMs)
    }

    @Test
    fun `a real ride is still found and held through a gps loss`() {
        val m = MovementStateMachine(state = MovementState.WALKING)
        var t = 0L
        repeat(10) { eval(m, t, 12f); t += 15_000L }
        assertEquals(MovementState.VEHICLE, m.state)
        // gps lost (tunnel): no speed for ten minutes, the hold keeps the vehicle state
        repeat(40) { assertEquals(MovementState.VEHICLE, eval(m, t, null, acc = null, provider = "network")); t += 15_000L }
    }

    @Test
    fun `walking speed between good fixes ends the hold after the override time`() {
        val m = MovementStateMachine(state = MovementState.VEHICLE, lastVehicleSpeedAtMs = 1L)
        var t = 10_000L
        m.lastVehicleSpeedAtMs = t
        // 10 minutes in, GPS gives no speed but the good fixes say walking pace for two minutes
        var last = MovementState.VEHICLE
        repeat(40) { last = eval(m, t, null, acc = null, provider = "network", implied = 1.2f, pairs = 5, span = 90_000L); t += 15_000L }
        assertEquals(0L, m.lastVehicleSpeedAtMs)           // the hold was cancelled
        assertEquals(MovementState.WALKING, last)           // and the 5-minute downgrade then completed
    }

    @Test
    fun `without the override setting the hold keeps the vehicle state`() {
        val g = VehicleGate(holdOverrideMs = 0L)
        val m = MovementStateMachine(state = MovementState.VEHICLE, lastVehicleSpeedAtMs = 10_000L)
        var t = 10_000L
        repeat(40) { eval(m, t, null, acc = null, provider = "network", implied = 1.2f, pairs = 5, span = 90_000L, gate = g); t += 15_000L }
        assertEquals(MovementState.VEHICLE, m.state)
    }

    @Test
    fun `the decision text names the evidence and has no coordinates`() {
        val m = MovementStateMachine(state = MovementState.WALKING)
        eval(m, 1_000, 6f, acc = 12f)
        val d = m.lastDecision
        assertNotNull(d)
        val s = d!!.describe()
        assertTrue(s, s.contains("gps_speed=6.0@gps/12m(unconfirmed)"))
        assertTrue(s, s.contains("hits=1"))
    }
}
