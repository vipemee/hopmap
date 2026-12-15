package io.github.vipemee.hopmap.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * MV8: vehicle hold. The cycle shapes of 2026-12-15 (a car stops, then only coarse or non-GPS fixes arrive for 25 to 40 minutes while the
 * accelerometer says "still"), rebuilt with invented numbers: times, accuracies and states only, no coordinates. The loop below does what
 * LocationForegroundService does per cycle: the no-GPS tracker first, the state machine only when a fix is usable, then the still-stop rule.
 */
class Mv8Test {

    private val min = 60_000L
    private val t0 = 12L * 3600_000L + 34L * min

    private class Cycle(val t: Long, val provider: String, val acc: Float, val speed: Float?, val moving: Boolean)

    private class Sim(val rule: StillStop.Params?) {
        val m = MovementStateMachine(state = MovementState.VEHICLE)
        var nf = NoGpsFix.State()
        var stoppedAt: Long? = null
        var unusableCycles = 0
        fun run(c: Cycle) {
            val usable = StillStop.goodGps(c.provider, c.acc, 30f) // coarse and non-GPS fixes are unusable here
            val minCycles = if (rule == null) 3 else StillStop.noFixCycles(3, m.state, !c.moving, rule)
            val step = NoGpsFix.advance(nf, usable, c.t, minCycles)
            nf = step.state
            if (!usable) unusableCycles++
            if (!step.inNoFix) {
                m.evaluate(
                    moving = c.moving, speedMps = c.speed, speedAgeMs = 0L, nowMs = c.t, vehicleSpeedMps = 4f, walkingSpeedMps = 0.5f,
                    speedMaxAgeMs = 300_000L, upgradeConfirmMs = 60_000L, downgradeAfterMs = 300_000L, vehicleHoldMs = 900_000L,
                    speedAccM = c.acc, speedProvider = c.provider, gate = VehicleGate(), stepsPerS = 0f,
                )
            }
            if (rule != null && StillStop.shouldStop(m.state, !c.moving, StillStop.goodGps(c.provider, c.acc, 30f), rule)) m.forceStopped(c.t)
            if (m.state != MovementState.VEHICLE && stoppedAt == null) stoppedAt = c.t
        }
    }

    /** The car came to rest at t0 (last good GPS speed 0); then a coarse or non-GPS fix every [stepS] seconds, the phone lying still. */
    private fun coarseTail(minutes: Int, stepS: Int, moving: Boolean = false): List<Cycle> =
        (1..(minutes * 60 / stepS)).map { k ->
            val net = k % 3 != 0
            Cycle(t0 + k * stepS * 1000L, if (net) "network" else "gps", if (net) 471f + k else 9960f, null, moving)
        }

    @Test
    fun `old behaviour, the no-GPS mode froze the vehicle state for the whole 40 minutes`() {
        val sim = Sim(null)
        sim.run(Cycle(t0, "gps", 6f, 0f, true))
        for (c in coarseTail(40, 20)) sim.run(c)
        assertEquals(MovementState.VEHICLE, sim.m.state)
        assertEquals(null, sim.stoppedAt)
    }

    @Test
    fun `first shape, 40 minutes of coarse fixes every 20 s with the phone still, stopped at the first cycle`() {
        val sim = Sim(StillStop.Params())
        sim.run(Cycle(t0, "gps", 6f, 0f, true)) // last good fix: speed 0
        for (c in coarseTail(40, 20)) sim.run(c)
        assertEquals(MovementState.STOPPED, sim.m.state)
        val after = sim.stoppedAt!! - t0
        assertTrue("stopped $after ms after the last good fix", after <= 2 * min)
    }

    @Test
    fun `second shape, 25 minutes of coarse fixes every 30 s, stopped within 2 minutes`() {
        val sim = Sim(StillStop.Params())
        sim.run(Cycle(t0, "gps", 8f, 0.2f, true))
        for (c in coarseTail(25, 30)) sim.run(c)
        assertEquals(MovementState.STOPPED, sim.m.state)
        assertTrue(sim.stoppedAt!! - t0 <= 2 * min)
    }

    @Test
    fun `a moving phone is never stopped by the rule (a tunnel, a train)`() {
        val sim = Sim(StillStop.Params())
        sim.run(Cycle(t0, "gps", 6f, 20f, true))
        for (c in coarseTail(10, 20, moving = true)) sim.run(c)
        assertEquals(MovementState.VEHICLE, sim.m.state)
    }

    @Test
    fun `a good GPS fix is not overruled, the normal slow downgrade applies`() {
        val p = StillStop.Params()
        assertFalse(StillStop.shouldStop(MovementState.VEHICLE, stillDetected = true, goodGpsNow = true, p = p))
        assertTrue(StillStop.shouldStop(MovementState.VEHICLE, stillDetected = true, goodGpsNow = false, p = p))
        assertFalse(StillStop.shouldStop(MovementState.WALKING, stillDetected = true, goodGpsNow = false, p = p))
        assertFalse(StillStop.shouldStop(MovementState.VEHICLE, stillDetected = false, goodGpsNow = false, p = p))
    }

    @Test
    fun `the rule can be switched off`() {
        val off = StillStop.Params(enabled = false)
        assertFalse(StillStop.shouldStop(MovementState.VEHICLE, true, false, off))
        assertEquals(3, StillStop.noFixCycles(3, MovementState.VEHICLE, true, off))
    }

    @Test
    fun `the no GPS mode starts at the first coarse cycle only for a still phone in vehicle state`() {
        val p = StillStop.Params()
        assertEquals(1, StillStop.noFixCycles(3, MovementState.VEHICLE, true, p))
        assertEquals(3, StillStop.noFixCycles(3, MovementState.VEHICLE, false, p))
        assertEquals(3, StillStop.noFixCycles(3, MovementState.WALKING, true, p))
        assertEquals(3, StillStop.noFixCycles(3, MovementState.VEHICLE, true, StillStop.Params(firstCoarseCycle = false)))
    }

    @Test
    fun `forceStopped clears the hold and the pending evidence`() {
        val m = MovementStateMachine(state = MovementState.VEHICLE, lastVehicleSpeedAtMs = 5L, vehicleHits = 2, slowHits = 1)
        m.forceStopped(1000L)
        assertEquals(MovementState.STOPPED, m.state)
        assertEquals(0L, m.lastVehicleSpeedAtMs)
        assertEquals(0, m.vehicleHits)
        assertEquals(null, m.candidate)
    }

    @Test
    fun `goodGps wants the gps provider and a good accuracy`() {
        assertTrue(StillStop.goodGps("gps", 8f, 30f))
        assertFalse(StillStop.goodGps("fused", 3f, 30f))
        assertFalse(StillStop.goodGps("gps", 471f, 30f))
        assertFalse(StillStop.goodGps("gps", null, 30f))
    }
}
