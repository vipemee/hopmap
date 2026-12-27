package io.github.vipemee.hopmap.location

import io.github.vipemee.hopmap.days.VehicleWalks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * VE1 to VE3: steps end the vehicle state, a pause does not restart the timer, the walk is dated from its first steps.
 * Cycle sequences shaped like the 2026-12-27 log (times, speeds, steps); invented rides, no coordinates.
 */
class VehicleExitStepsTest {
    private val s = 1_000L
    private val min = 60_000L
    private fun at(h: Int, m: Int, sec: Int = 0) = ((h * 60L + m) * 60L + sec) * 1000L

    /** The older rule: steps never end a vehicle state. */
    private val off = VehicleGate(stepsExitPerS = 0f)

    /** A phone in a car since a while: the last vehicle speed is at [last]. */
    private inner class Phone(last: Long, val gate: VehicleGate = VehicleGate(), var knowsSteps: Boolean = true) {
        val m = MovementStateMachine(state = MovementState.VEHICLE)
        var prev = 0L

        init { for (k in 6 downTo 0) cycle(last - k * 16 * s, 15f, 0) }

        fun cycle(
            now: Long, speed: Float?, steps: Long, implied: Float? = null, spanS: Long = 130, acc: Float = 4f, provider: String = "gps",
            dtMs: Long = if (prev > 0L) now - prev else 0L, ageMs: Long = 0L,
        ): MovementState {
            val st = m.evaluate(
                moving = true, speedMps = speed, speedAgeMs = ageMs, nowMs = now, vehicleSpeedMps = 4f, walkingSpeedMps = 0.5f,
                speedMaxAgeMs = 300_000L, upgradeConfirmMs = 60_000L, downgradeAfterMs = 300_000L, stepsDelta = if (knowsSteps) steps else null, vehicleHoldMs = 900_000L,
                impliedSpeedMps = implied, impliedPairs = if (implied != null) 5 else 0, impliedSpanMs = if (implied != null) spanS * s else 0L,
                speedAccM = acc, speedProvider = provider, gate = gate, stepsPerS = if (knowsSteps && dtMs > 0) steps * 1000f / dtMs else null, stepsDtMs = dtMs,
            )
            prev = now
            return st
        }
    }

    private class Cy(val t: Long, val v: Float, val steps: Long, val implied: Float, val span: Long)

    /** The evaluated cycles of 2026-12-27 after the last fast one at 11:05:00. */
    private val dec27 = listOf(
        Cy(at(11, 5, 16), 0f, 0, 15f, 130), Cy(at(11, 5, 32), 0f, 0, 11f, 130), Cy(at(11, 5, 51), 1.0f, 12, 8.3f, 130), Cy(at(11, 6, 7), 1.1f, 25, 7.1f, 130),
        Cy(at(11, 6, 23), 1.2f, 27, 1.7f, 85), Cy(at(11, 6, 40), 0f, 8, 0.7f, 80), Cy(at(11, 6, 56), 1.4f, 27, 1.1f, 85), Cy(at(11, 7, 56), 1.5f, 106, 1.3f, 121),
    ) + (1..20).map { Cy(at(11, 7, 56) + it * 16 * s, 1.5f, 28, 1.4f, 126) }

    private fun exitOf(p: Phone, cycles: List<Cy>): Long? = cycles.firstOrNull { p.cycle(it.t, it.v, it.steps, it.implied, it.span) != MovementState.VEHICLE }?.t

    @Test fun `the walk of 27 December ends the vehicle at the second walking check`() {
        val p = Phone(at(11, 5, 0))
        assertEquals(at(11, 6, 23), exitOf(p, dec27))
        assertEquals(MovementState.WALKING, p.m.state)
        val w = p.m.vehicleWalk!!
        assertTrue("the walk began at ${w.fromMs}", w.fromMs in at(11, 5, 40)..at(11, 5, 48)) // seen in the trace: about 11:05:45
        assertEquals(at(11, 6, 23), w.endMs)
        // the pause and the rest of the walk leave the state alone
        for (c in dec27.filter { it.t > at(11, 6, 23) }) assertEquals(MovementState.WALKING, p.cycle(c.t, c.v, c.steps, c.implied, c.span))
    }

    @Test fun `one GPS speed of 0 while the steps go on does not break the run`() {
        val p = Phone(at(14, 36)) // cycles of 20 to 85 s, as on 24 December
        p.cycle(at(14, 37, 40), 0f, 0)
        assertEquals(MovementState.VEHICLE, p.cycle(at(14, 39, 5), 1.3f, 84)) // just under one step per second
        assertEquals(MovementState.VEHICLE, p.cycle(at(14, 40, 25), 1.5f, 113))
        assertEquals(MovementState.VEHICLE, p.cycle(at(14, 40, 45), 0f, 27))
        assertEquals(MovementState.WALKING, p.cycle(at(14, 41, 50), 1.0f, 85))
        assertTrue(p.m.vehicleWalk!!.fromMs in at(14, 37, 40)..at(14, 38, 10))
    }

    @Test fun `the older rule needed almost seven minutes`() {
        val t = exitOf(Phone(at(11, 5, 0), off), dec27)
        assertTrue("$t", t != null && t >= at(11, 11, 56))
    }

    @Test fun `steps without a good GPS fix do not end it, the timer runs through a pause`() {
        // every walking fix is coarse (no step exit) but one reading was good: walking steps are known, the pause keeps the timer
        val p = Phone(at(9, 0), VehicleGate(stepsExitFixes = 99))
        val t0 = at(9, 0) + 16 * s
        var exit: Long? = null
        for (k in 0..40) {
            val pause = k % 5 == 4 // 16 s of standing still every 80 s
            val t = t0 + k * 16 * s
            if (p.cycle(t, if (pause) 0f else 1.4f, if (pause) 2 else 27) != MovementState.VEHICLE) { exit = t; break }
        }
        assertTrue("exit ${exit?.let { (it - t0) / s }} s after the first walking check", exit != null && exit - t0 in 300 * s..316 * s)
        assertEquals(MovementState.WALKING, p.m.state)
        assertNotNull(p.m.vehicleWalk)
        // the older rule: every pause restarted it
        val o = Phone(at(9, 0), off)
        for (k in 0..40) { val pause = k % 5 == 4; assertEquals(MovementState.VEHICLE, o.cycle(t0 + k * 16 * s, if (pause) 0f else 1.4f, if (pause) 2 else 27)) }
    }

    @Test fun `standing still when the timer ends is still the walk, standing for minutes is not`() {
        val g = VehicleGate(stepsExitFixes = 99, fastDowngradeMs = 0L, oneSlowDowngradeMs = 0L)
        val a = Phone(at(9, 0), g)
        for (k in 1..19) a.cycle(at(9, 0) + k * 16 * s, 1.4f, 27) // 16 to 304 s
        assertEquals(MovementState.VEHICLE, a.m.state)
        assertEquals(MovementState.WALKING, a.cycle(at(9, 0) + 320 * s, 0f, 0))
        val b = Phone(at(9, 0), g)
        for (k in 1..5) b.cycle(at(9, 0) + k * 16 * s, 1.4f, 27) // until 80 s, then still
        for (k in 6..19) assertEquals(MovementState.VEHICLE, b.cycle(at(9, 0) + k * 16 * s, 0f, 0))
        assertEquals(MovementState.STOPPED, b.cycle(at(9, 0) + 320 * s, 0f, 0))
        val w = b.m.vehicleWalk!!
        assertEquals(at(9, 0) + 80 * s, w.walkToMs)
        assertEquals(MovementState.WALKING, VehicleWalks.stateAt(w, at(9, 0) + 60 * s))
        assertEquals(MovementState.STOPPED, VehicleWalks.stateAt(w, at(9, 0) + 200 * s))
    }

    @Test fun `a pause does not make the fast exit start earlier`() {
        val p = Phone(at(9, 0), VehicleGate(stepsExitFixes = 99))
        for (k in 1..10) p.cycle(at(9, 0) + k * 16 * s, 1.4f, 27) // 160 s of walking: longer than the fast delay of 120 s
        // two slow readings: the fast delay counts from the first of them, not from the walk
        assertEquals(MovementState.VEHICLE, p.cycle(at(9, 0) + 176 * s, 0f, 0))
        assertEquals(MovementState.VEHICLE, p.cycle(at(9, 0) + 192 * s, 0f, 0))
        assertEquals(MovementState.VEHICLE, p.cycle(at(9, 0) + 280 * s, 0f, 0))
        assertEquals(MovementState.STOPPED, p.cycle(at(9, 0) + 296 * s, 0f, 0))
    }

    @Test fun `a red light with a few phone movements stays vehicle`() {
        val p = Phone(at(8, 0))
        for (k in 1..6) assertEquals(MovementState.VEHICLE, p.cycle(at(8, 0) + k * 16 * s, 0f, if (k == 3) 6 else 0))
        assertEquals(MovementState.VEHICLE, p.cycle(at(8, 0) + 7 * 16 * s, 9f, 0))
        assertEquals(MovementState.VEHICLE, p.cycle(at(8, 0) + 8 * 16 * s, 12f, 0))
        assertEquals(0L, p.m.offVehicleSinceMs)
        // shaking the phone at a stop: many "steps" at speed 0 are no walk
        val q = Phone(at(8, 0))
        for (k in 1..6) assertEquals(MovementState.VEHICLE, q.cycle(at(8, 0) + k * 16 * s, 0f, 30))
        assertEquals(0L, q.m.walkSinceMs)
    }

    @Test fun `a jam that crawls and stops without steps behaves as before`() {
        val a = Phone(at(8, 0)); val b = Phone(at(8, 0), off)
        for (k in 1..60) { // 16 minutes: 1.5 m/s and standing, in turns
            val v = if (k % 2 == 0) 0f else 1.5f
            val t = at(8, 0) + k * 16 * s
            assertEquals("cycle $k", b.cycle(t, v, 0, 1.2f, 80), a.cycle(t, v, 0, 1.2f, 80))
            assertEquals("cycle $k", MovementState.VEHICLE, a.m.state)
        }
    }

    @Test fun `a passenger who walks in a moving train stays in it`() {
        val p = Phone(at(18, 0))
        for (k in 1..30) assertEquals(MovementState.VEHICLE, p.cycle(at(18, 0) + k * 16 * s, 30f, 28))
        assertEquals(0L, p.m.walkSinceMs)
        // a tunnel: steps, no speed, the hold keeps the vehicle
        for (k in 31..40) assertEquals(MovementState.VEHICLE, p.cycle(at(18, 0) + k * 16 * s, null, 28, provider = "fused", acc = 60f))
        assertEquals(0L, p.m.walkSinceMs)
        // a slow entry into the station (3 m/s) while walking to the door
        for (k in 41..44) assertEquals(MovementState.VEHICLE, p.cycle(at(18, 0) + k * 16 * s, 3f, 28))
    }

    @Test fun `one walking check between two fast ones ends nothing`() {
        val p = Phone(at(8, 0))
        p.cycle(at(8, 0) + 16 * s, 1.2f, 40)
        assertEquals(1, p.m.stepHits)
        assertEquals(MovementState.VEHICLE, p.cycle(at(8, 0) + 32 * s, 6f, 28)) // a single fast reading, not confirmed yet
        assertEquals(0, p.m.stepHits)
        assertEquals(MovementState.VEHICLE, p.cycle(at(8, 0) + 48 * s, 1.2f, 28))
    }

    @Test fun `unknown steps change nothing`() {
        val a = Phone(at(11, 5, 0), knowsSteps = false); val b = Phone(at(11, 5, 0), off, knowsSteps = false)
        for (c in dec27) assertEquals(b.cycle(c.t, c.v, c.steps, c.implied, c.span), a.cycle(c.t, c.v, c.steps, c.implied, c.span))
        assertEquals(b.m.state, a.m.state)
        assertEquals(b.m.candidateSinceMs, a.m.candidateSinceMs)
        assertNull(a.m.vehicleWalk)
    }

    @Test fun `a few steps a second are needed over the real time between two readings`() {
        // 60 s cycles: 40 steps are a stroll across the car park at most, 100 steps are a walk
        val p = Phone(at(8, 0))
        for (k in 1..3) assertEquals(MovementState.VEHICLE, p.cycle(at(8, 0) + k * min, 1.2f, 40))
        val q = Phone(at(8, 0))
        assertEquals(MovementState.VEHICLE, q.cycle(at(8, 0) + 1 * min, 1.2f, 100))
        assertEquals(MovementState.WALKING, q.cycle(at(8, 0) + 2 * min, 1.2f, 100))
        assertEquals(at(8, 0), q.m.vehicleWalk!!.fromMs) // never before the last vehicle speed
    }

    @Test fun `a batch delivered late is not a walk of this moment`() {
        // 300 steps from before the ride arrive in one 16 s cycle at a red light crawl, then nothing
        val p = Phone(at(8, 0))
        assertEquals(MovementState.VEHICLE, p.cycle(at(8, 0) + 16 * s, 1.0f, 300))
        assertEquals(0, p.m.stepHits)
        assertEquals(MovementState.VEHICLE, p.cycle(at(8, 0) + 32 * s, 1.0f, 0))
        // a reading that covers ten minutes says nothing about now, however many steps it holds
        val q = Phone(at(8, 0))
        q.cycle(at(8, 0) + 16 * s, 1.0f, 900, dtMs = 10 * min)
        assertEquals(0, q.m.stepHits)
        // another reader took the steps in between: the short real time still gives the right pace
        val r = Phone(at(8, 0))
        r.cycle(at(8, 0) + 16 * s, 1.2f, 9, dtMs = 5 * s)
        assertEquals(MovementState.WALKING, r.cycle(at(8, 0) + 32 * s, 1.2f, 27))
    }

    @Test fun `a speed from before the steps does not count`() {
        val p = Phone(at(8, 0))
        for (k in 1..4) assertEquals(MovementState.VEHICLE, p.cycle(at(8, 0) + k * 16 * s, 1.2f, 27, ageMs = 40 * s))
        assertEquals(0, p.m.stepHits)
    }

    @Test fun `after the exit neither the hold nor the old window brings the vehicle back`() {
        val p = Phone(at(11, 5, 0))
        for (c in dec27.take(5)) p.cycle(c.t, c.v, c.steps, c.implied, c.span)
        assertEquals(MovementState.WALKING, p.m.state)
        for (k in 1..6) assertEquals(MovementState.WALKING, p.cycle(at(11, 6, 23) + k * 16 * s, null, 20, provider = "fused", acc = 60f))
        // a new ride is seen as before: two good fast readings
        val t = at(11, 20)
        p.cycle(t, 12f, 0); p.cycle(t + 16 * s, 12f, 0); p.cycle(t + 80 * s, 12f, 0)
        assertEquals(MovementState.VEHICLE, p.m.state)
        assertEquals(0L, p.m.walkSinceMs)
    }

    @Test fun `a phone put down after the walk leaves the walk dated`() {
        val p = Phone(at(9, 0), VehicleGate(stepsExitFixes = 99))
        for (k in 1..3) p.cycle(at(9, 0) + k * 16 * s, 1.4f, 27)
        p.m.forceStopped(at(9, 5))
        assertEquals(VehicleWalk(at(9, 0), at(9, 0) + 48 * s, at(9, 5)), p.m.vehicleWalk)
        // nothing to date after a ride that simply stopped
        val q = Phone(at(9, 0))
        q.m.forceStopped(at(9, 5))
        assertNull(q.m.vehicleWalk)
    }
}
