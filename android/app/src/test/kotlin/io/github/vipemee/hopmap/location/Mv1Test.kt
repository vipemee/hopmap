package io.github.vipemee.hopmap.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** MV1: probation, bike speed with few steps, coarse fix proven by displacement, GPS teleport limit, station grace. Invented numbers only. */
class Mv1Test {

    private val gate = VehicleGate()

    private fun eval(
        m: MovementStateMachine, now: Long, speed: Float?, acc: Float? = 8f, provider: String? = "gps", stepsPerS: Float? = 0.05f,
        dispM: Float? = null, dispAcc: Float? = null, dispDtMs: Long = 0L, probation: Boolean = false, moving: Boolean = true,
    ): MovementState = m.evaluate(
        moving = moving, speedMps = speed, speedAgeMs = 0L, nowMs = now, vehicleSpeedMps = 4f, walkingSpeedMps = 0.5f,
        speedMaxAgeMs = 300_000L, upgradeConfirmMs = 60_000L, downgradeAfterMs = 300_000L, vehicleHoldMs = 900_000L,
        speedAccM = acc, speedProvider = provider, gate = gate, stepsPerS = stepsPerS,
        displacementM = dispM, displacementAccSumM = dispAcc, displacementDtMs = dispDtMs, probation = probation,
    )

    @Test
    fun `one credible bike reading asks for one extra fix and the second one upgrades at once`() {
        val m = MovementStateMachine(state = MovementState.WALKING)
        assertEquals(MovementState.WALKING, eval(m, 1_000, 5.26f, acc = 9f))
        assertTrue(m.probationWanted)
        assertTrue(m.lastDecision!!.describe().contains("probation=asked"))
        assertEquals(MovementState.VEHICLE, eval(m, 13_000, 5.1f, acc = 7f, probation = true))
        assertFalse(m.probationWanted)
        assertTrue(m.lastDecision!!.describe().contains("probation=agreed"))
    }

    @Test
    fun `an extra fix that disagrees changes nothing and breaks the run`() {
        val m = MovementStateMachine(state = MovementState.WALKING)
        eval(m, 1_000, 6.8f, acc = 10f)
        assertTrue(m.probationWanted)
        assertEquals(MovementState.WALKING, eval(m, 13_000, 0.6f, acc = 8f, probation = true))
        assertEquals(0, m.vehicleHits)
    }

    @Test
    fun `a reading from a fix worse than the probation accuracy does not ask for an extra fix`() {
        val m = MovementStateMachine(state = MovementState.WALKING)
        eval(m, 1_000, 6.8f, acc = 25f)
        assertFalse(m.probationWanted)
    }

    @Test
    fun `probation is off by the setting and never asked inside a vehicle`() {
        val off = MovementStateMachine(state = MovementState.WALKING)
        off.evaluate(moving = true, speedMps = 6f, speedAgeMs = 0, nowMs = 0, vehicleSpeedMps = 4f, walkingSpeedMps = 0.5f, speedMaxAgeMs = 300_000L,
            upgradeConfirmMs = 60_000L, downgradeAfterMs = 300_000L, speedAccM = 8f, speedProvider = "gps", gate = VehicleGate(probation = false))
        assertFalse(off.probationWanted)
        val inVehicle = MovementStateMachine(state = MovementState.VEHICLE)
        eval(inVehicle, 0, 6f)
        assertFalse(inVehicle.probationWanted)
    }

    @Test
    fun `a bike at 3 m per second with few steps counts, a walk or run with steps does not`() {
        val bike = MovementStateMachine(state = MovementState.WALKING)
        eval(bike, 1_000, 3.0f, stepsPerS = 0.0f)
        assertEquals(1, bike.vehicleHits)
        assertEquals(MovementState.VEHICLE, eval(bike, 13_000, 3.1f, stepsPerS = 0.0f, probation = true))
        val run = MovementStateMachine(state = MovementState.WALKING)
        for (i in 0..6) eval(run, i * 20_000L, 3.0f, stepsPerS = 2.5f)
        assertEquals(MovementState.WALKING, run.state)
        assertEquals(0L, run.lastVehicleSpeedAtMs)
        // unknown steps: the 4 m/s threshold stays
        val unknown = MovementStateMachine(state = MovementState.WALKING)
        for (i in 0..6) eval(unknown, i * 20_000L, 3.0f, stepsPerS = null)
        assertEquals(0L, unknown.lastVehicleSpeedAtMs)
    }

    @Test
    fun `walking speeds up to 1_4 never reach vehicle whatever the steps`() {
        val m = MovementStateMachine(state = MovementState.WALKING)
        for (i in 0..30) eval(m, i * 10_000L, 1.4f, stepsPerS = 0f)
        assertEquals(MovementState.WALKING, m.state)
        assertFalse(m.probationWanted)
    }

    @Test
    fun `a train fix of 90 m accuracy at 37_9 m per second with a 4 km displacement upgrades at once`() {
        val m = MovementStateMachine(state = MovementState.WALKING)
        assertEquals(MovementState.VEHICLE, eval(m, 0, 37.9f, acc = 90f, dispM = 4000f, dispAcc = 120f, dispDtMs = 290_000L, stepsPerS = 0f))
        assertTrue(m.lastDecision!!.describe().contains("probation=far"))
    }

    @Test
    fun `the same coarse fix without a displacement that proves it is ignored`() {
        val m = MovementStateMachine(state = MovementState.WALKING)
        assertEquals(MovementState.WALKING, eval(m, 0, 37.9f, acc = 90f, dispM = 200f, dispAcc = 180f, dispDtMs = 290_000L))
        assertEquals(0L, m.lastVehicleSpeedAtMs)
        // a far displacement over a long time is no vehicle speed either
        assertEquals(MovementState.WALKING, eval(m, 1_000, 37.9f, acc = 90f, dispM = 4000f, dispAcc = 100f, dispDtMs = 7_200_000L))
        // beyond the coarse limit
        assertEquals(MovementState.WALKING, eval(m, 2_000, 37.9f, acc = 150f, dispM = 4000f, dispAcc = 100f, dispDtMs = 290_000L))
        // a fused provider never counts
        assertEquals(MovementState.WALKING, eval(m, 3_000, 37.9f, acc = 90f, provider = "fused", dispM = 4000f, dispAcc = 100f, dispDtMs = 290_000L))
    }

    private val params = PositionAcceptance.Params(
        maxAccuracyM = 100f, maxSpeedMps = 40f, nonGpsMaxSpeedMps = 3f, gpsGuardMs = 120_000L, staleRepeatMs = 600_000L,
        duplicateWindowMs = 10_000L, duplicateDistM = 1.0, outOfOrderToleranceMs = 5_000L,
    )

    private fun fix(lon: Double, t: Long, acc: Float, gps: Boolean = true) = PositionAcceptance.Fix(45.0, lon, t, acc, gps)

    private fun lonAt(metres: Double) = 5.0 + metres / (111_320.0 * Math.cos(Math.toRadians(45.0)))

    @Test
    fun `a good gps fix at 39 m per second is no teleport but a coarse or non gps one still is`() {
        val st = PositionAcceptance.State(last = fix(5.0, 0, 8f), lastGpsMs = 0L)
        val lon2 = lonAt(3900.0) // 39 m/s over 100 s
        val lon45 = lonAt(4500.0) // 45 m/s
        assertEquals(PositionAcceptance.Verdict.ACCEPT, PositionAcceptance.evaluate(st, fix(lon2, 100_000, 10f), MovementState.VEHICLE, params))
        assertEquals(PositionAcceptance.Verdict.REJECT_TELEPORT, PositionAcceptance.evaluate(st, fix(lon45, 100_000, 60f), MovementState.VEHICLE, params))
        assertEquals(PositionAcceptance.Verdict.REJECT_TELEPORT, PositionAcceptance.evaluate(st, fix(lon45, 100_000, 10f, gps = false), MovementState.STOPPED, params.copy(gpsGuardMs = 0L)))
        // the new limit still exists: 200 m/s
        assertEquals(PositionAcceptance.Verdict.REJECT_TELEPORT, PositionAcceptance.evaluate(st, fix(lonAt(20_000.0), 100_000, 10f), MovementState.VEHICLE, params))
    }

    @Test
    fun `a station dwell right after a fast stretch does not close the continuous request`() {
        val p = GnssDutyCycle.Params()
        val t = 10_000_000L
        assertTrue(GnssDutyCycle.shouldStopStationary(t - 70_000, t, p, lastFastAtMs = 0L))
        assertFalse(GnssDutyCycle.shouldStopStationary(t - 70_000, t, p, lastFastAtMs = t - 80_000))
        assertTrue(GnssDutyCycle.shouldStopStationary(t - 70_000, t, p, lastFastAtMs = t - 400_000))
        assertTrue(GnssDutyCycle.shouldStopStationary(t - 70_000, t, GnssDutyCycle.Params(stationGraceMs = 0L), lastFastAtMs = t - 80_000))
    }
}
