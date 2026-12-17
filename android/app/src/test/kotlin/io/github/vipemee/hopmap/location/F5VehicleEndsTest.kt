package io.github.vipemee.hopmap.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F5: the vehicle state ends sooner after a slow ride and a lost GPS, and a fast ride (train, car in a tunnel) keeps its long hold.
 * Cycle sequences SHAPED like the 2026-12-17 log (times, speeds, accuracies, satellites) and like the 14 December train: invented, no coordinates.
 */
class F5VehicleEndsTest {
    private val min = 60_000L
    private val s = 1_000L
    private fun at(h: Int, m: Int, sec: Int = 0) = ((h * 60L + m) * 60L + sec) * 1000L

    private val old = VehicleGate(holdShortMs = 0L, lowSatMs = 0L, oneSlowDowngradeMs = 0L)

    private fun eval(
        m: MovementStateMachine, now: Long, speed: Float?, acc: Float?, provider: String?, gate: VehicleGate,
        sats: Int? = null, implied: Float? = null, pairs: Int = 0, span: Long = 0L,
    ): MovementState = m.evaluate(
        moving = true, speedMps = speed, speedAgeMs = 0L, nowMs = now, vehicleSpeedMps = 4f, walkingSpeedMps = 0.5f,
        speedMaxAgeMs = 300_000L, upgradeConfirmMs = 60_000L, downgradeAfterMs = 300_000L, vehicleHoldMs = 900_000L,
        speedAccM = acc, speedProvider = provider, gate = gate, stepsPerS = 0f, satsUsed = sats,
        impliedSpeedMps = implied, impliedPairs = pairs, impliedSpanMs = span,
    )

    /** A bike ride that ends with a reading of 2.8 m/s: speeds 6 to 7.8 m/s before (never 8). */
    private fun slowRide(g: VehicleGate, lastAt: Long): MovementStateMachine {
        val m = MovementStateMachine(state = MovementState.VEHICLE)
        var t = lastAt - 4 * min
        val speeds = listOf(6f, 7f, 7.8f, 6.5f, 2.82f)
        for (v in speeds) { eval(m, t, v, 5f, "gps", g); t += min }
        // the last reading must be at lastAt: shift by evaluating it again at lastAt
        eval(m, lastAt, 2.82f, 5f, "gps", g)
        return m
    }

    private fun firstNotVehicle(m: MovementStateMachine, from: Long, stepMs: Long, n: Int, g: VehicleGate, satsAfter: Int?): Long? {
        for (k in 1..n) {
            val t = from + k * stepMs
            if (eval(m, t, null, 50f, "fused", g, sats = satsAfter) != MovementState.VEHICLE) return t
        }
        return null
    }

    @Test fun `bike ride then GPS lost with 2 satellites ends in about 9 minutes, not 20`() {
        val last = at(12, 33, 8)
        val a = slowRide(VehicleGate(), last)
        val b = slowRide(old, last)
        val tNew = firstNotVehicle(a, last, 180 * s, 12, VehicleGate(), satsAfter = 2)
        val tOld = firstNotVehicle(b, last, 180 * s, 12, old, satsAfter = 2)
        assertTrue("new ${tNew?.let { (it - last) / min }} min", tNew != null && tNew - last <= 10 * min)
        // the old rule needs the 900 s hold plus the 300 s downgrade timer
        assertTrue("old ${tOld?.let { (it - last) / min }} min", tOld == null || tOld - last >= 15 * min)
    }

    @Test fun `without the satellite measure the short hold still ends a slow ride after 5 minutes plus the downgrade timer`() {
        val last = at(12, 33, 8)
        val m = slowRide(VehicleGate(), last)
        val t = firstNotVehicle(m, last, 60 * s, 30, VehicleGate(), satsAfter = null)
        assertTrue("ended ${t?.let { (it - last) / min }} min after", t != null && t - last <= 12 * min)
    }

    @Test fun `a fast ride in a tunnel keeps the long hold, satellites or not (the train and the car cases)`() {
        val last = at(18, 30)
        val g = VehicleGate()
        val m = MovementStateMachine(state = MovementState.VEHICLE)
        var t = last - 3 * min
        while (t <= last) { eval(m, t, 28f, 6f, "gps", g); t += min }
        // the tunnel: no speed, 1 satellite used, cycles every 2 minutes, for 10 minutes
        for (k in 1..5) assertEquals("still vehicle after ${k * 2} min", MovementState.VEHICLE, eval(m, last + k * 2 * min, null, 60f, "fused", g, sats = 1))
    }

    @Test fun `a fast ride loses the hold only after the long hold and the downgrade timer`() {
        val last = at(18, 30)
        val g = VehicleGate()
        val m = MovementStateMachine(state = MovementState.VEHICLE)
        var t = last - 3 * min
        while (t <= last) { eval(m, t, 28f, 6f, "gps", g); t += min }
        val end = firstNotVehicle(m, last, min, 40, g, satsAfter = 1)
        assertTrue("ended ${end?.let { (it - last) / min }} min after", end != null && end - last >= 15 * min && end - last <= 21 * min)
    }

    @Test fun `ONE slow reading and a low speed between good fixes downgrade after one minute`() {
        val last = at(8, 40, 47)
        val m = MovementStateMachine(state = MovementState.VEHICLE)
        var t = last - 3 * min
        while (t <= last) { eval(m, t, 9f, 5f, "gps", VehicleGate()); t += 30 * s }
        val t1 = at(8, 43, 37)
        assertEquals(MovementState.VEHICLE, eval(m, t1, 0.15f, 4.6f, "gps", VehicleGate(), implied = 0.9f, pairs = 5, span = 385 * s))
        val t2 = t1 + 70 * s
        val st2 = eval(m, t2, 0.39f, 3.9f, "gps", VehicleGate(), implied = 0.8f, pairs = 5, span = 385 * s)
        assertNotEquals("the 17 December walk: stopped 1 min 10 s after the first slow reading [slowHits=${m.slowHits} cand=${m.candidate} since=${m.candidateSinceMs} t1=$t1 ${m.lastDecision}]",
            MovementState.VEHICLE, st2)
    }

    @Test fun `the same two readings with the old rule need the 120 s`() {
        val last = at(8, 40, 47)
        val m = MovementStateMachine(state = MovementState.VEHICLE)
        var t = last - 3 * min
        while (t <= last) { eval(m, t, 9f, 5f, "gps", old); t += 30 * s }
        val t1 = at(8, 43, 37)
        eval(m, t1, 0.15f, 4.6f, "gps", old, implied = 0.9f, pairs = 5, span = 385 * s)
        assertEquals(MovementState.VEHICLE, eval(m, t1 + 70 * s, 0.39f, 3.9f, "gps", old, implied = 0.8f, pairs = 5, span = 385 * s))
    }

    @Test fun `a traffic jam crawl of one slow reading with a high implied speed stays vehicle`() {
        val last = at(9, 0)
        val m = MovementStateMachine(state = MovementState.VEHICLE)
        var t = last - 3 * min
        while (t <= last) { eval(m, t, 12f, 5f, "gps", VehicleGate()); t += 30 * s }
        eval(m, last + 20 * s, 0.2f, 5f, "gps", VehicleGate(), implied = 5f, pairs = 4, span = 120 * s)
        assertEquals(MovementState.VEHICLE, eval(m, last + 90 * s, 3f, 5f, "gps", VehicleGate(), implied = 4f, pairs = 4, span = 120 * s))
    }
}
