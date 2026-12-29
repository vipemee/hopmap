package io.github.vipemee.hopmap.location

import io.github.vipemee.hopmap.location.StillSince.Fix
import io.github.vipemee.hopmap.location.StillSince.State
import io.github.vipemee.hopmap.sync.StatusReport
import io.github.vipemee.hopmap.sync.UploadSchedule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** R2 and R3 (field cases of 2026-12-29, rebuilt with invented places around 10 N, 30 W: only the shape is kept). */
class StillSinceTest {
    private val p = StillSince.Params()
    private val t0 = 1_800_000_000_000L
    private fun at(min: Double) = t0 + (min * 60_000).toLong()

    /** A fix [north] metres from the first place, measured at minute [min]. */
    private fun fix(min: Double, north: Double, acc: Float = 10f, gps: Boolean = true, speed: Float? = 0f) =
        Fix(10.0 + north / 111_195.0, -30.0, acc, at(min), gps, speed)

    private fun State.see(f: Fix?, readAt: Long = f!!.timeMs) = StillSince.next(this, true, f, readAt, p)
    private fun arrived() = State().see(fix(0.0, 0.0))

    @Test fun `a phone found 2,7 km away is still since the first fix there, by the fix's own time`() {
        var s = arrived()
        assertEquals(at(0.0), s.sinceMs)
        s = s.see(fix(33.0, 2700.0, 2f, speed = null), readAt = at(35.0)) // read two minutes after it was measured
        assertEquals(at(33.0), s.sinceMs)
        s = s.see(fix(43.0, 2725.0, 8f))
        s = s.see(fix(50.0, 2700.0, 5f))
        assertEquals("small moves there change nothing", at(33.0), s.sinceMs)
    }

    @Test fun `jitter indoors does not restart it`() {
        var s = arrived()
        for ((i, d) in listOf(20.0, -15.0, 60.0, 84.0, -40.0, 5.0).withIndex()) s = s.see(fix(15.0 * (i + 1), d, 12f))
        for ((i, d) in listOf(140.0, 137.0, 0.0, 250.0, -120.0).withIndex()) s = s.see(fix(100.0 + 15 * i, d, 25f, gps = false, speed = null))
        s = s.see(fix(200.0, 900.0, 25f, gps = false, speed = null)) // one network position far away...
        s = s.see(fix(215.0, 10.0, 25f, gps = false, speed = null)) // ...taken back by the next one
        s = s.see(fix(230.0, -900.0, 25f, gps = false, speed = null))
        assertEquals(at(0.0), s.sinceMs)
        assertNull(s.moving)
    }

    @Test fun `two network positions that agree restart it, at the first of the two`() {
        var s = arrived().see(fix(20.0, 1500.0, 20f, gps = false, speed = null))
        assertEquals(at(0.0), s.sinceMs)
        s = s.see(fix(25.0, 1530.0, 20f, gps = false, speed = null))
        assertEquals(at(20.0), s.sinceMs)
    }

    @Test fun `a false fused place that the acceptance rule refuses changes nothing, however often it is repeated`() {
        fun wrong(min: Double) = Fix(18.0, -30.0, 3f, at(min), false, 0f, trusted = false) // hundreds of km away, "3 m"
        var s = arrived().see(wrong(100.0)).see(wrong(100.1)).see(wrong(101.0))
        s = s.see(fix(150.0, 12.0))
        assertEquals(at(0.0), s.sinceMs)
        assertNull("nor is it the first place", State().see(wrong(0.0)).place)
        // It may still say that a move has ended.
        s = s.see(fix(160.0, 14.0, speed = 1.3f))
        assertNull(s.see(Fix(10.0 + 14.0 / 111_195.0, -30.0, 12f, at(162.0), false, null, trusted = false)).moving)
    }

    @Test fun `a fix with a driving speed is not still, whatever the state says`() {
        var s = arrived().see(fix(87.0, 350.0, 10f, speed = 11.6f))
        assertEquals(at(87.0), s.sinceMs)
        assertEquals("vehicle", StatusReport.movementNow("stopped", s.moving?.let { s.movingMps }, 4f))
        s = s.see(fix(87.1, 411.0, 5f, gps = false, speed = 8.5f)) // the fused fix 6 s later says nothing by its speed, but it went on
        assertNotNull(s.moving)
        s = s.see(fix(90.3, 850.0, 8f, speed = null)) // read minutes later: its speed is not known now, its place is
        assertEquals(at(90.3), s.sinceMs)
        assertNotNull(s.moving)
        s = s.see(fix(98.0, 851.0, 12f, gps = false, speed = null))
        assertNull("it has not gone on", s.moving)
        assertEquals(at(90.3), s.sinceMs)
        assertEquals("stopped", StatusReport.movementNow("stopped", null, 4f))
    }

    @Test fun `a walking speed is not still either, and a zero ends it without a restart`() {
        var s = arrived().see(fix(5.0, 8.0, 10f, speed = 1.2f))
        assertEquals("walking", StatusReport.movementNow("stopped", s.movingMps, 4f))
        s = s.see(fix(5.2, 10.0, 10f, speed = 0f))
        assertNull(s.moving)
        assertEquals(at(0.0), s.sinceMs)
        // Not the speed of a fused or of a coarse GPS fix.
        assertNull(arrived().see(fix(5.0, 8.0, 5f, gps = false, speed = 40f)).moving)
        assertNull(arrived().see(fix(5.0, 8.0, 60f, speed = 3f)).moving)
    }

    @Test fun `the same fix read again changes nothing, moving ends it, stopping starts it now`() {
        val s = arrived().see(fix(33.0, 2700.0))
        assertEquals(s, s.see(fix(33.0, 2700.0), readAt = at(60.0)))
        assertEquals(State(), StillSince.next(s, false, fix(40.0, 5000.0), at(40.0), p))
        assertEquals(at(70.0), StillSince.next(State(), true, null, at(70.0), p).sinceMs)
    }

    @Test fun `the value of an older version is kept until a place contradicts it`() {
        val s = StillSince.decode(at(-600.0), null).see(fix(0.0, 0.0))
        assertEquals(at(-600.0), s.sinceMs)
        assertEquals(at(5.0), s.see(fix(5.0, 2000.0)).sinceMs)
    }

    @Test fun `it survives the end of the process`() {
        val s = arrived().see(fix(20.0, 1500.0, 20f, gps = false, speed = null)).see(fix(21.0, 12.0, speed = 2f))
        assertEquals(s, StillSince.decode(s.sinceMs, StillSince.encode(s)))
    }

    @Test fun `night mode counts from the corrected time`() {
        val night = UploadSchedule.Params(300_000L, nightEnabled = true)
        val s = arrived().see(fix(70.0, 2700.0))
        assertEquals(900_000L, UploadSchedule.effectiveIntervalMs(night, true, false, at(0.0), at(75.0)))
        assertEquals(300_000L, UploadSchedule.effectiveIntervalMs(night, true, false, s.sinceMs, at(75.0)))
    }

    // --- R3: the age of a fix

    @Test fun `a cached fix is old by the clock that does not jump`() {
        assertEquals(351_000L, FixAge.ageMs(1_351_000_000_000L, 1_000_000_000_000L, t0, t0)) // wall time says "now"
        assertEquals(351_000L, FixAge.ageMs(0L, 0L, t0, t0 - 351_000L))
        assertEquals(0L, FixAge.ageMs(0L, 0L, t0, t0 + 5_000L))
    }

    @Test fun `old means older than the setting, 0 means never`() {
        assertEquals(listOf(false, false, true), listOf(1_000L, 30_000L, 351_000L).map { FixAge.isOld(it, 30_000L) })
        assertEquals(false, FixAge.isOld(351_000L, 0L))
    }

    @Test fun `an old fix is a check at its own time, and never moves the last check back`() {
        assertEquals(t0 to "gps", FixAge.lastCheck(t0 - 900_000L, "coarse", t0 - 1_000L, "gps", false, t0))
        assertEquals(t0 - 351_000L to "gps", FixAge.lastCheck(t0 - 900_000L, "coarse", t0 - 351_000L, "gps", true, t0))
        assertEquals(t0 - 60_000L to "coarse", FixAge.lastCheck(t0 - 60_000L, "coarse", t0 - 351_000L, "gps", true, t0))
    }

    // --- R2: one GPS reading at a vehicle speed, then a fused fix

    private fun MovementStateMachine.see(s: Int, speed: Float?, provider: String, acc: Float, dist: Float?, accSum: Float, dtS: Int, fromHit: Float? = dist, hitAccSum: Float = accSum, hitDtS: Int = dtS, probation: Boolean = false, gate: VehicleGate = VehicleGate()) = evaluate(
        moving = true, speedMps = speed, speedAgeMs = 0L, nowMs = t0 + s * 1000L, vehicleSpeedMps = 4f, walkingSpeedMps = 0.5f, speedMaxAgeMs = 300_000L,
        upgradeConfirmMs = 60_000L, downgradeAfterMs = 300_000L, vehicleHoldMs = 900_000L, speedAccM = acc, speedProvider = provider, gate = gate,
        displacementM = dist, displacementAccSumM = accSum, displacementDtMs = dtS * 1000L,
        fromHitM = fromHit, fromHitAccSumM = hitAccSum, fromHitDtMs = hitDtS * 1000L, probation = probation,
    )

    private fun oneReading() = MovementStateMachine(state = MovementState.STOPPED).apply {
        assertEquals(MovementState.STOPPED, see(0, 11.6f, "gps", 10f, 350f, 26f, 900))
        assertEquals(true, probationWanted)
    }

    @Test fun `the distance to a fused fix confirms the one fast GPS reading`() {
        // As the extra fix of the same check: the distance to the last accepted fix covers 15 minutes, the one to the reading 6 s.
        assertEquals(MovementState.VEHICLE, oneReading().see(12, 8.5f, "fused", 5f, 410f, 21f, 906, 61f, 15f, 6, probation = true))
        // Or as the next check.
        assertEquals(MovementState.VEHICLE, oneReading().see(60, null, "network", 12f, 500f, 22f, 58))
        assertEquals("0 = off", MovementState.STOPPED, oneReading().see(12, 8.5f, "fused", 5f, 410f, 21f, 906, 61f, 15f, 6, probation = true, gate = VehicleGate(confirmDistFactor = 0f)))
    }

    @Test fun `a false reading on the spot, a jump alone and an old reading are no drive`() {
        assertEquals("no distance", MovementState.STOPPED, oneReading().see(12, 8.5f, "fused", 5f, 8f, 15f, 12))
        assertEquals("inside the accuracies", MovementState.STOPPED, oneReading().see(12, null, "network", 60f, 100f, 70f, 12))
        assertEquals("too slow", MovementState.STOPPED, oneReading().see(60, null, "network", 12f, 90f, 22f, 60))
        assertEquals("too late", MovementState.STOPPED, oneReading().see(400, null, "network", 12f, 5000f, 22f, 390))
        val still = oneReading().apply { see(12, 0f, "gps", 5f, 5f, 15f, 12) } // the next GPS reading says 0: it was a spike
        assertEquals(MovementState.STOPPED, still.see(30, null, "network", 12f, 300f, 22f, 18))
        val jump = MovementStateMachine(state = MovementState.STOPPED)
        jump.see(0, null, "network", 12f, 800f, 22f, 150)
        assertEquals("two network positions prove nothing", MovementState.STOPPED, jump.see(12, null, "network", 12f, 800f, 22f, 12))
    }
}
