package io.github.vipemee.hopmap.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** OC2: the decisions of the shared cycle, without Android. */
class CycleRulesTest {
    private val s = CycleSettings()
    private val t = 1_800_000_000_000L
    private val none = ImpliedSpeed.Evidence()

    private fun fix(provider: String = "gps", acc: Float? = 5f, speed: Float? = null, old: Boolean = false) = SeenFix(provider, acc, speed, t, old)

    private fun evaluate(fix: SeenFix, streamed: SeenFix? = null, steps: Long? = null, probation: Boolean = false): MovementStateMachine {
        val m = MovementStateMachine(state = MovementState.STOPPED)
        CycleRules.evaluate(m, s, fix, streamed, true, StepCounter.Sample(steps, 60_000L), t - 60_000L, none, null, null, probation, null, t)
        return m
    }

    @Test fun `steps per second need a known count, and the time since the last check`() {
        assertNull(CycleRules.stepsPerS(null, t - 60_000L, t))
        assertEquals(1f, CycleRules.stepsPerS(60L, t - 60_000L, t)!!, 0.01f)
        assertEquals(2f, CycleRules.stepsPerS(2L, t, t)!!, 0.01f) // never over less than a second
        assertEquals(t - 60_000L, CycleRules.stepsSince(0L, t))
        assertEquals(t - 5L, CycleRules.stepsSince(t - 5L, t))
    }

    @Test fun `3 m per second is a slow vehicle when no step is counted, a walk when the steps are unknown`() {
        assertEquals("asked", evaluate(fix(speed = 3f), steps = 0L).lastDecision?.probation)
        assertEquals("walk", evaluate(fix(speed = 3f), steps = null).lastDecision?.probation)
    }

    @Test fun `the continuous GPS speaks for a position without a GPS speed, never against one`() {
        val stream = fix(speed = 12f)
        assertEquals(12f, evaluate(fix("fused"), stream).lastDecision?.speedMps)
        assertEquals(12f, evaluate(fix(speed = null), stream).lastDecision?.speedMps)
        assertEquals(0f, evaluate(fix(speed = 0f), stream).lastDecision?.speedMps)
    }

    @Test fun `an old position says nothing about the speed of now`() {
        assertNull(evaluate(fix(speed = 12f, old = true)).lastDecision?.speedMps)
        assertFalse(CycleRules.usable(fix(old = true), PositionAcceptance.Verdict.ACCEPT))
        assertTrue(CycleRules.coarse(fix(old = true), s))
        assertNull(CycleRules.rideFix(fix("fused", speed = 12f, old = true), 10.0, 20.0))
    }

    @Test fun `extra positions stop at the limit and when the caller takes none`() {
        val m = evaluate(fix(speed = 12f))
        assertTrue(CycleRules.extraFix(m, s, 0, true))
        assertFalse(CycleRules.extraFix(m, s, 0, false))
        assertFalse(CycleRules.extraFix(m, s, s.gate.probationMax, true))
        assertTrue(CycleRules.streamForExtraFix(m))
    }

    @Test fun `the continuous GPS stays on only for a caller that can keep it`() {
        assertTrue(CycleRules.continuousGps(MovementState.VEHICLE, false, true))
        assertTrue(CycleRules.continuousGps(MovementState.WALKING, true, true))
        assertFalse(CycleRules.continuousGps(MovementState.WALKING, false, true))
        assertFalse(CycleRules.continuousGps(MovementState.VEHICLE, true, false))
    }

    @Test fun `a still phone leaves the vehicle state unless a good GPS position speaks, its own or a streamed one`() {
        fun stop(f: SeenFix, v: PositionAcceptance.Verdict?, stream: SeenFix? = null, still: Boolean = true) = CycleRules.stillStop(MovementState.VEHICLE, still, f, v, stream, s)
        val refused = PositionAcceptance.Verdict.REJECT_NON_GPS_MOVING
        assertTrue(stop(fix("network", 60f), refused))
        assertFalse(stop(fix(), PositionAcceptance.Verdict.ACCEPT))
        assertFalse(stop(fix("network", 60f), refused, stream = fix(speed = 0f)))
        assertFalse(stop(fix("network", 60f), refused, still = false))
    }

    @Test fun `one still look proves nothing, still looks for the whole delay do`() {
        val delay = 90_000L
        var since = SampledMotion.stillSince(0L, movedNow = false, nowMs = t)
        assertTrue(SampledMotion.moving(since, t, delay))
        since = SampledMotion.stillSince(since, movedNow = false, nowMs = t + 120_000L)
        assertFalse(SampledMotion.moving(since, t + 120_000L, delay))
        since = SampledMotion.stillSince(since, movedNow = true, nowMs = t + 180_000L)
        assertTrue(SampledMotion.moving(since, t + 180_000L, delay))
        assertEquals(t, SampledMotion.stillSince(t + 500_000L, movedNow = false, nowMs = t)) // the clock was set back
    }
}
