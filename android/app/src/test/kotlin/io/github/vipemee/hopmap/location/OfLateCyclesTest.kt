package io.github.vipemee.hopmap.location

import io.github.vipemee.hopmap.sync.AlarmPolicy
import io.github.vipemee.hopmap.sync.CycleDecision
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** OF-A1, OF-A3, OF-A6: late cycles, the "stopped" point inside a walk, the double first point. Invented numbers only. */
class OfLateCyclesTest {

    @Test fun `a due cycle of a living service is woken by the alarm at once, not after the grace`() {
        val due = 1_000_000_000L
        assertEquals(CycleDecision.Action.LEAVE_TO_SERVICE, CycleDecision.decide(true, false, due, due + 500, 120_000L)) // the old outcome: nothing until the grace passed
        assertTrue(CycleDecision.wakeService(true, due, due + 500))
        assertTrue(CycleDecision.wakeService(true, due, due - 900)) // a second early is on time
        assertFalse(CycleDecision.wakeService(true, due, due - 60_000)) // an upload slot in between leaves it alone
        assertFalse(CycleDecision.wakeService(false, due, due + 500))
        assertFalse(CycleDecision.wakeService(true, 0L, due))
    }

    @Test fun `the sleeping loop answers a poke with a cycle`() {
        runBlocking {
            val c = ServiceCycles()
            val loop = launch { c.wake.receive(); c.cycleBegins(); delay(50); c.cycleEnds() }
            val ticket = c.poke()
            assertTrue(c.answered(ticket, 2_000L))
            c.idle(2_000L)
            loop.join()
            // no loop any more: the alarm learns it and does the cycle itself
            assertFalse(c.answered(c.poke(), 50L))
        }
    }

    @Test fun `a cycle uses up the wake-up that asked for it`() {
        val c = ServiceCycles()
        c.poke(); c.poke()
        c.cycleBegins()
        assertTrue(c.wake.tryReceive().isFailure)
    }

    @Test fun `the stopped alarm is exact while idle when allowed, inexact otherwise`() {
        assertTrue(AlarmPolicy.decide(MovementState.STOPPED, true, exactIdleAllowed = true).exactIdle)
        assertFalse(AlarmPolicy.decide(MovementState.STOPPED, true, exactIdleAllowed = true).alarmClock)
        assertFalse(AlarmPolicy.decide(MovementState.STOPPED, true, exactIdleAllowed = false).exactIdle)
        assertTrue(AlarmPolicy.decide(MovementState.VEHICLE, true, exactIdleAllowed = true).alarmClock)
    }

    private fun walker(gate: VehicleGate, stepsPerS: Float, metres: Float): String {
        val m = MovementStateMachine(state = MovementState.WALKING)
        m.evaluate(
            moving = true, speedMps = 0f, speedAgeMs = 0L, nowMs = 1_000_000L, vehicleSpeedMps = 4f, walkingSpeedMps = 0.5f,
            speedMaxAgeMs = 300_000L, upgradeConfirmMs = 60_000L, downgradeAfterMs = 300_000L, vehicleHoldMs = 900_000L,
            speedAccM = 6f, speedProvider = "gps", gate = gate, stepsPerS = stepsPerS,
            displacementM = metres, displacementAccSumM = 14f, displacementDtMs = 190_000L,
        )
        return m.lastDecision!!.candidate
    }

    @Test fun `a walker whose GPS speed reads zero once is still walking when the steps and the ground covered say so`() {
        // The older "displacement" rule (zeroDisp) is switched off here, to look at the steps alone.
        val noDisp = 99f
        assertEquals("walking", walker(VehicleGate(zeroDispMinMps = noDisp), 1.4f, 100f)) // 0.5 m/s over ground
        assertEquals("stopped", walker(VehicleGate(zeroDispMinMps = noDisp, walkStepsPerS = 0f), 1.4f, 100f)) // the rule off = the old answer
        assertEquals("stopped", walker(VehicleGate(zeroDispMinMps = noDisp), 1.4f, 10f)) // steps on the spot
        assertEquals("stopped", walker(VehicleGate(zeroDispMinMps = noDisp), 0f, 100f)) // no step: no walk
        // With every rule at its default, the same slow walk of 25-12:
        assertEquals("stopped", walker(VehicleGate(walkStepsPerS = 0f), 1.4f, 100f))
        assertEquals("walking", walker(VehicleGate(), 1.4f, 100f))
    }

    @Test fun `two fixes a second apart at the start of a ride are one point`() {
        fun p(near: Long) = PositionAcceptance.Params(
            maxAccuracyM = 100f, maxSpeedMps = 60f, nonGpsMaxSpeedMps = 10f, gpsGuardMs = 600_000L, staleRepeatMs = 120_000L,
            duplicateWindowMs = 2_000L, duplicateDistM = 1.0, outOfOrderToleranceMs = 5_000L, nearDuplicateMs = near,
        )
        fun fix(north: Double, ms: Long, gps: Boolean = true) = PositionAcceptance.Fix(10.0 + north / 111_195.0, 20.0, 1_800_000_000_000L + ms, 5f, gps)
        val s = PositionAcceptance.State(last = fix(0.0, 0), lastGpsMs = 1_800_000_000_000L)
        assertEquals(PositionAcceptance.Verdict.ACCEPT, PositionAcceptance.evaluate(s, fix(25.0, 1_100), MovementState.VEHICLE, p(0)))
        assertEquals(PositionAcceptance.Verdict.REJECT_DUPLICATE, PositionAcceptance.evaluate(s, fix(25.0, 1_100), MovementState.VEHICLE, p(2_000)))
        assertEquals(PositionAcceptance.Verdict.ACCEPT, PositionAcceptance.evaluate(s, fix(340.0, 15_000), MovementState.VEHICLE, p(2_000)))
        // a GPS fix still replaces a coarse one taken just before
        val coarse = PositionAcceptance.State(last = fix(0.0, 0, gps = false), lastGpsMs = 0L)
        assertEquals(PositionAcceptance.Verdict.ACCEPT, PositionAcceptance.evaluate(coarse, fix(5.0, 1_100), MovementState.VEHICLE, p(2_000)))
    }
}
