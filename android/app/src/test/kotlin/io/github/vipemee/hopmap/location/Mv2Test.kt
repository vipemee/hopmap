package io.github.vipemee.hopmap.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * MV2: the downgrade lag. Cycle sequences SHAPED like the two rides of the beta32 log (a ride ending at 08:31, one at 18:47) but
 * invented: only times, speeds and accuracies, no coordinates. The old behaviour was: a speedless fused fix keeps the 15 min hold
 * AND resets the downgrade timer, so the state stayed "vehicle" until the hold ran out (18 and 10 minutes late).
 */
class Mv2Test {

    private val min = 60_000L
    private fun at(h: Int, m: Int, s: Int = 0) = ((h * 60L + m) * 60L + s) * 1000L

    private fun eval(m: MovementStateMachine, now: Long, speed: Float?, acc: Float?, provider: String?, gate: VehicleGate = VehicleGate()): MovementState =
        m.evaluate(
            moving = true, speedMps = speed, speedAgeMs = 0L, nowMs = now, vehicleSpeedMps = 4f, walkingSpeedMps = 0.5f,
            speedMaxAgeMs = 300_000L, upgradeConfirmMs = 60_000L, downgradeAfterMs = 300_000L, vehicleHoldMs = 900_000L,
            speedAccM = acc, speedProvider = provider, gate = gate, stepsPerS = 0f,
        )

    /** A ride: the machine is in vehicle state with a fresh vehicle speed at [lastFast]. */
    private fun rideUntil(lastFast: Long): MovementStateMachine {
        val m = MovementStateMachine(state = MovementState.VEHICLE)
        var t = lastFast - 5 * min
        while (t <= lastFast) { eval(m, t, 12f, 6f, "gps"); t += min }
        return m
    }

    /** The first moment (ms) from [from] at which [m] is no longer a vehicle, feeding [feed] one cycle at a time. */
    private fun firstNotVehicle(m: MovementStateMachine, cycles: List<Triple<Long, Float?, String>>, gate: VehicleGate = VehicleGate()): Long? {
        for ((t, speed, provider) in cycles) {
            val acc = if (provider == "gps") 8f else 60f
            if (eval(m, t, speed, acc, provider, gate) != MovementState.VEHICLE) return t
        }
        return null
    }

    @Test
    fun `morning shape, GPS and fused fixes alternate after the ride, stopped within 4 minutes`() {
        val end = at(8, 31)
        val m = rideUntil(end)
        // a cycle every minute: a good GPS fix at 0.1 m/s, then a fused fix without speed, and so on
        val cycles = (1..20).map { k -> Triple(end + k * min, if (k % 2 == 1) 0.1f else null, if (k % 2 == 1) "gps" else "fused") }
        val t = firstNotVehicle(m, cycles)
        assertTrue("downgrade expected", t != null)
        assertTrue("stopped at ${(t!! - end) / min} min after the ride", t - end <= 4 * min) // owner expectation about 08:38, far earlier than 08:49
    }

    @Test
    fun `the same morning shape with the old rule needed the whole hold`() {
        val end = at(8, 31)
        val m = rideUntil(end)
        // the old rule: no gate (a speedless fix resets the timer and keeps the hold); the hold ends 15 minutes after the last fast speed
        val cycles = (1..30).map { k -> Triple(end + k * min, if (k % 2 == 1) 0.1f else null, if (k % 2 == 1) "gps" else "fused") }
        var first: Long? = null
        for ((t, s, p) in cycles) {
            val st = m.evaluate(moving = true, speedMps = s, speedAgeMs = 0, nowMs = t, vehicleSpeedMps = 4f, walkingSpeedMps = 0.5f, speedMaxAgeMs = 300_000L,
                upgradeConfirmMs = 60_000L, downgradeAfterMs = 300_000L, vehicleHoldMs = 900_000L, speedAccM = if (p == "gps") 8f else 60f, speedProvider = p, gate = null)
            if (st != MovementState.VEHICLE) { first = t; break }
        }
        assertTrue("the old rule held the vehicle for at least 15 minutes (${first?.let { (it - end) / min }})", first == null || first - end >= 15 * min)
    }

    @Test
    fun `evening shape, readings two minutes apart with a speedless fix between, stopped at the second slow reading`() {
        val end = at(18, 47)
        val m = rideUntil(end)
        val cycles = listOf(
            Triple(end + 1 * min, 0.0f, "gps"), Triple(end + 2 * min, null, "fused"), Triple(end + 3 * min, 0.2f, "gps"),
            Triple(end + 4 * min, null, "fused"), Triple(end + 5 * min, 0.0f, "gps"), Triple(end + 6 * min, null, "fused"),
        )
        val t = firstNotVehicle(m, cycles)
        assertEquals(end + 3 * min, t) // the second good slow reading, two minutes after the first: about 18:50
    }

    @Test
    fun `a speedless fix inside the hold neither resets nor counts the pending downgrade`() {
        val end = at(8, 31)
        val m = rideUntil(end)
        val g = VehicleGate(fastDowngradeMs = 0L) // normal 300 s delay: only the freeze is tested
        eval(m, end + 1 * min, 0.0f, 8f, "gps", g)   // candidate stopped starts
        assertEquals(MovementState.STOPPED, m.candidate)
        assertEquals(MovementState.VEHICLE, eval(m, end + 2 * min, null, 60f, "fused", g))
        assertEquals(MovementState.STOPPED, m.candidate) // still pending, not reset
        assertEquals(end + 1 * min, m.candidateSinceMs)
        assertEquals(MovementState.VEHICLE, eval(m, end + 5 * min, 0.0f, 8f, "gps", g))
        assertEquals(MovementState.STOPPED, eval(m, end + 7 * min, 0.0f, 8f, "gps", g)) // 6 minutes after the first slow reading, with the speedless fix in between
    }

    @Test
    fun `a red light is not a downgrade, one slow reading does not shorten the delay`() {
        val m = rideUntil(at(9, 0))
        assertEquals(MovementState.VEHICLE, eval(m, at(9, 0) + 1 * min, 0.0f, 8f, "gps"))
        assertEquals(MovementState.VEHICLE, eval(m, at(9, 0) + 2 * min + 30_000L, 9f, 6f, "gps")) // moving again: pending downgrade reset
        assertEquals(MovementState.VEHICLE, eval(m, at(9, 0) + 3 * min, 9f, 6f, "gps")) // the second moving reading confirms: the pending downgrade is reset
        assertEquals(null, m.candidate)
        assertEquals(0, m.slowHits)
    }

    @Test
    fun `a poor slow reading is not a slow reading`() {
        val m = rideUntil(at(9, 0))
        eval(m, at(9, 0) + 1 * min, 0.0f, 80f, "gps")
        eval(m, at(9, 0) + 2 * min, 0.0f, 80f, "gps")
        assertEquals(0, m.slowHits)
    }
}
