package io.github.vipemee.hopmap.location

import io.github.vipemee.hopmap.days.DayParams
import io.github.vipemee.hopmap.days.DaySegmenter
import io.github.vipemee.hopmap.days.Fix
import io.github.vipemee.hopmap.days.Seg
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * MV9: no walking without evidence. Shapes of 2026-12-15 with invented numbers: a significant-motion trigger plus a coarse or network
 * fix with steps = 0 used to turn "stopped" into "walking" (the accelerometer branch), and a stay with drifting points became a
 * 1h54 "walk" of 249 m. No coordinates of the owner anywhere.
 */
class Mv9Test {

    private val min = 60_000L
    private val t0 = 16L * 3600_000L + 27L * min

    private fun eval(
        m: MovementStateMachine, now: Long, moving: Boolean, speed: Float?, acc: Float?, provider: String?, steps: Long? = 0L,
        gate: VehicleGate = VehicleGate(), implied: Float? = null, pairs: Int = 0,
    ): MovementState = m.evaluate(
        moving = moving, speedMps = speed, speedAgeMs = 0L, nowMs = now, vehicleSpeedMps = 4f, walkingSpeedMps = 0.5f,
        speedMaxAgeMs = 300_000L, upgradeConfirmMs = 60_000L, downgradeAfterMs = 300_000L, vehicleHoldMs = 900_000L,
        stepsDelta = steps, speedAccM = acc, speedProvider = provider, gate = gate, stepsPerS = 0f, impliedSpeedMps = implied, impliedPairs = pairs,
    )

    @Test
    fun `the old rule walked on a motion trigger and a coarse fix with no steps`() {
        val old = VehicleGate(walkNeedsEvidence = false)
        val m = MovementStateMachine(state = MovementState.STOPPED)
        var last = MovementState.STOPPED
        for (k in 0..5) last = eval(m, t0 + k * min, true, null, 900f, "network", gate = old)
        assertEquals(MovementState.WALKING, last)
    }

    @Test
    fun `a motion trigger with a coarse or network fix and 0 steps never leaves stopped`() {
        val m = MovementStateMachine(state = MovementState.STOPPED)
        for (k in 0..30) {
            assertEquals(MovementState.STOPPED, eval(m, t0 + k * min, true, null, if (k % 2 == 0) 900f else 60f, if (k % 2 == 0) "network" else "fused"))
        }
    }

    @Test
    fun `steps are evidence of a walk`() {
        val m = MovementStateMachine(state = MovementState.STOPPED)
        eval(m, t0, true, null, 60f, "network", steps = 25L)
        assertEquals(MovementState.WALKING, eval(m, t0 + 61_000L, true, null, 60f, "network", steps = 30L))
    }

    @Test
    fun `an accurate GPS speed of 1_2 m per s is evidence of a walk`() {
        val m = MovementStateMachine(state = MovementState.STOPPED)
        eval(m, t0, true, 1.2f, 6f, "gps")
        assertEquals(MovementState.WALKING, eval(m, t0 + 61_000L, true, 1.2f, 6f, "gps"))
    }

    @Test
    fun `a GPS walking speed from a coarse fix is not evidence`() {
        val m = MovementStateMachine(state = MovementState.STOPPED)
        for (k in 0..5) assertEquals(MovementState.STOPPED, eval(m, t0 + k * min, true, 1.2f, 80f, "gps"))
    }

    @Test
    fun `the speed of a non-GPS fix is ignored, even 318 m per s with 4 m accuracy`() {
        val m = MovementStateMachine(state = MovementState.STOPPED)
        for (k in 0..5) assertEquals(MovementState.STOPPED, eval(m, t0 + k * min, true, 318f, 4f, "fused"))
        assertEquals("ignored:non_gps", m.lastDecision!!.speedUsed)
        // and a fused 1.2 m/s does not make a walk either
        for (k in 6..10) assertEquals(MovementState.STOPPED, eval(m, t0 + k * min, false, 1.2f, 4f, "fused"))
    }

    @Test
    fun `the speed between good fixes still proves a walk`() {
        val m = MovementStateMachine(state = MovementState.STOPPED)
        eval(m, t0, true, null, 8f, "gps", implied = 1.3f, pairs = 3)
        assertEquals(MovementState.WALKING, eval(m, t0 + 61_000L, true, null, 8f, "gps", implied = 1.3f, pairs = 3))
    }

    @Test
    fun `a walker who stands still goes back to stopped`() {
        val m = MovementStateMachine(state = MovementState.WALKING)
        var s = MovementState.WALKING
        for (k in 0..8) s = eval(m, t0 + k * min, true, null, 60f, "network")
        assertEquals(MovementState.STOPPED, s)
    }

    @Test
    fun `the map icon logic trusts only gps or unknown providers`() {
        assertTrue(SpeedSource.trusted("gps"))
        assertTrue(SpeedSource.trusted(null))
        assertTrue(!SpeedSource.trusted("fused"))
        assertTrue(!SpeedSource.trusted("network"))
    }

    // ---- Days: a stay with drifting points is not a walk or bike trip ----

    private fun drift(minutesTotal: Int, everyS: Int, mv: String, metres: Double): List<Fix> {
        val start = java.time.Instant.parse("2026-12-15T16:27:00Z").toEpochMilli()
        val n = minutesTotal * 60 / everyS
        return (0..n).map { i ->
            // the position creeps north by `metres` over the whole period, in 2 m steps at most
            Fix(start + i * everyS * 1000L, 10.0 + metres * i / n / 111_320.0, -30.0, 8.0, null, mv, null, null, 0L)
        }
    }

    private fun trips(f: List<Fix>) = DaySegmenter.segment(f, DayParams()).filterIsInstance<Seg.TripSeg>()

    @Test
    fun `1h54 of walking points that moved 249 m is a stay, not a trip`() {
        val f = drift(114, 60, "walking", 249.0)
        assertEquals(0, trips(f).size)
    }

    @Test
    fun `the same drift labelled other_vehicle-like vehicle is a stay too`() {
        assertEquals(0, trips(drift(109, 60, "vehicle", 249.0)).size)
    }

    @Test
    fun `a real walk of 300 m in 4 minutes is still a trip`() {
        val f = ArrayList<Fix>()
        val start = java.time.Instant.parse("2026-12-15T16:00:00Z").toEpochMilli()
        for (i in 0..30) f.add(Fix(start + i * 600_000L, 10.0, -30.0, 8.0, null, "stopped", null, null, 0L)) // 5 h still
        for (i in 1..24) f.add(Fix(start + 30 * 600_000L + i * 10_000L, 10.0 + 12.5 * i / 111_320.0, -30.0, 8.0, null, "walking", null, null, 12L))
        for (i in 1..30) f.add(Fix(start + 30 * 600_000L + 240_000L + i * 600_000L, 10.0 + 300.0 / 111_320.0, -30.0, 8.0, null, "stopped", null, null, 0L))
        assertEquals(1, trips(f).size)
    }
}
