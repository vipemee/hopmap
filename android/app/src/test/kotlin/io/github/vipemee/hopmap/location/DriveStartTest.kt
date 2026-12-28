package io.github.vipemee.hopmap.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** DS1 to DS4: the start of a drive is seen sooner. Shapes only: times, speeds, accuracies, distances; invented numbers, no coordinates. */
class DriveStartTest {
    private val old = VehicleGate(probationMax = 1, twoChecksNow = false, stepStaleMs = 0L, noStepsMps = 0f)
    private val new = VehicleGate()

    /** One reading at [s] seconds; [steps] since the reading [dtS] seconds before, the last one [ageS] seconds ago; [dist] metres since then. */
    private fun MovementStateMachine.see(
        gate: VehicleGate, s: Int, speed: Float, acc: Float = 5f, steps: Long? = 0L, dtS: Int = 60, ageS: Int? = null,
        dist: Float? = null, accSum: Float = 10f, probation: Boolean = false,
    ): MovementState = evaluate(
        moving = true, speedMps = speed, speedAgeMs = 0L, nowMs = 1_000_000_000L + s * 1000L, vehicleSpeedMps = 4f, walkingSpeedMps = 0.5f,
        speedMaxAgeMs = 300_000L, upgradeConfirmMs = 60_000L, downgradeAfterMs = 300_000L, stepsDelta = steps, vehicleHoldMs = 900_000L,
        speedAccM = acc, speedProvider = "gps", gate = gate, stepsPerS = steps?.let { it.toFloat() / dtS }, stepsDtMs = dtS * 1000L,
        displacementM = dist, displacementAccSumM = dist?.let { accSum }, displacementDtMs = if (dist == null) 0L else dtS * 1000L,
        probation = probation, stepAgeMs = ageS?.let { it * 1000L },
    )

    @Test fun `DS1 the extra fix that shows the first vehicle speed asks for one more, which switches`() {
        fun run(g: VehicleGate): MovementStateMachine = MovementStateMachine(state = MovementState.STOPPED).apply {
            see(g, 0, 2.8f, steps = 25, dtS = 55) // walked to the car, pulling out
            assertTrue(probationWanted)
            see(g, 12, 7.5f, dtS = 12, probation = true)
        }
        assertFalse("before: nothing more is asked, the next check is 90 s away", run(old).probationWanted)
        val m = run(new)
        assertEquals(MovementState.STOPPED, m.state)
        assertTrue(m.probationWanted)
        assertEquals(MovementState.VEHICLE, m.see(new, 24, 8f, dtS = 12, probation = true))
    }

    @Test fun `DS2 two checks at a vehicle speed with the distance to match switch at once`() {
        fun run(g: VehicleGate, dist: Float) = MovementStateMachine(state = MovementState.STOPPED).run {
            see(g, 0, 7.5f)
            see(g, 90, 7.4f, dtS = 90, dist = dist)
        }
        assertEquals(MovementState.STOPPED, run(old, 480f))
        assertEquals(MovementState.VEHICLE, run(new, 480f))
        assertEquals("two odd speeds on the spot are no drive", MovementState.STOPPED, run(new, 20f))
    }

    @Test fun `DS3 steps that ended before the car pulled out do not hide it`() {
        val m = MovementStateMachine(state = MovementState.WALKING)
        m.see(old, 0, 2.3f, steps = 49, ageS = 36)
        assertFalse(m.probationWanted)
        m.see(new, 0, 2.3f, steps = 49, ageS = 36)
        assertTrue(m.probationWanted)
        m.see(new, 12, 5f, dtS = 12, probation = true)
        assertEquals(MovementState.VEHICLE, m.see(new, 24, 7f, dtS = 12, probation = true))
    }

    @Test fun `DS4 a distance without steps asks for a fix, even when the speed reads zero`() {
        val m = MovementStateMachine(state = MovementState.WALKING)
        m.see(old, 0, 0f, dist = 100f, accSum = 22f)
        assertFalse(m.probationWanted)
        m.see(new, 0, 0f, dist = 100f, accSum = 22f)
        assertTrue(m.probationWanted)
        assertEquals(MovementState.VEHICLE, m.see(new, 12, 4.5f, dtS = 12, probation = true))
    }

    @Test fun `on foot nothing changes`() {
        for (g in listOf(old, new)) {
            val walk = MovementStateMachine(state = MovementState.WALKING)
            for (i in 0..20) {
                assertEquals(MovementState.WALKING, walk.see(g, i * 60, 1.4f, steps = 105, ageS = 1, dist = 84f))
                assertFalse(walk.probationWanted)
            }
            val run = MovementStateMachine(state = MovementState.WALKING)
            for (i in 0..20) {
                assertEquals(MovementState.WALKING, run.see(g, i * 60, 3.2f, steps = 160, ageS = 0, dist = 192f))
                assertFalse(run.probationWanted)
            }
        }
    }

    @Test fun `a phone at rest asks for nothing, nor does one that cannot count steps`() {
        val still = MovementStateMachine(state = MovementState.WALKING)
        for (i in 0..5) { still.see(new, i * 60, 0.1f, dist = 15f, accSum = 20f); assertFalse(still.probationWanted) }
        val noCounter = MovementStateMachine(state = MovementState.WALKING)
        noCounter.see(new, 0, 1.6f, steps = null, dist = 96f)
        assertFalse(noCounter.probationWanted)
    }
}
