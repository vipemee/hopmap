package io.github.vipemee.hopmap.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A2-2 (a pending upgrade schedules the next fix at the candidate's pace) and OF-B1/B2 (one target per state, two modes). */
class AdaptiveIntervalTest {

    @Test
    fun pendingUpgradeUsesTheCandidatePace() {
        assertEquals(MovementState.WALKING, AdaptiveInterval.effectiveState(MovementState.STOPPED, MovementState.WALKING))
        assertEquals(MovementState.VEHICLE, AdaptiveInterval.effectiveState(MovementState.STOPPED, MovementState.VEHICLE))
        assertEquals(MovementState.VEHICLE, AdaptiveInterval.effectiveState(MovementState.WALKING, MovementState.VEHICLE))
    }

    @Test
    fun pendingDowngradeOrNoCandidateKeepsTheCurrentPace() {
        assertEquals(MovementState.VEHICLE, AdaptiveInterval.effectiveState(MovementState.VEHICLE, MovementState.STOPPED))
        assertEquals(MovementState.STOPPED, AdaptiveInterval.effectiveState(MovementState.STOPPED, null))
    }

    @Test
    fun aTripStartIsConfirmedInMinutesNotAStoppedInterval() {
        val t = AdaptiveInterval.ACCURATE
        assertEquals(60_000L, AdaptiveInterval.next(AdaptiveInterval.effectiveState(MovementState.STOPPED, MovementState.WALKING), t))
        assertEquals(15 * 60_000L, AdaptiveInterval.next(MovementState.STOPPED, t))
    }

    @Test
    fun theTwoModesHaveTheOwnersValues() {
        val a = AdaptiveInterval.ACCURATE
        assertEquals(listOf(15_000L, 60_000L, 900_000L), listOf(a.vehicleMs, a.walkingMs, a.stoppedMs))
        val e = AdaptiveInterval.ECO
        assertEquals(listOf(120_000L, 300_000L, 3_600_000L), listOf(e.vehicleMs, e.walkingMs, e.stoppedMs))
        assertEquals(AdaptiveInterval.Mode.ACCURATE, AdaptiveInterval.modeOf(a))
        assertEquals(AdaptiveInterval.Mode.ECO, AdaptiveInterval.modeOf(e))
        assertEquals(AdaptiveInterval.Mode.CUSTOM, AdaptiveInterval.modeOf(a.copy(walkingMs = 90_000L)))
        assertEquals(5 * 60_000L, AdaptiveInterval.DEFAULT_STATUS_HEARTBEAT_MS)
    }

    @Test
    fun anInstallLeftOnTheOldDefaultsBecomesAccurate() {
        assertEquals(AdaptiveInterval.ACCURATE, AdaptiveInterval.fromOldPresets(0, 2, 4))
    }

    @Test
    fun anOldRangeTheUserPickedKeepsItsAveragePace() {
        val t = AdaptiveInterval.fromOldPresets(1, 2, 5) // vehicle 30-60 s, walking untouched, stopped 15-30 min
        assertEquals(AdaptiveInterval.Targets(45_000L, 60_000L, 1_350_000L), t)
        assertEquals(AdaptiveInterval.Mode.CUSTOM, AdaptiveInterval.modeOf(t))
        assertEquals(AdaptiveInterval.middleOf(6), AdaptiveInterval.middleOf(99)) // a broken index is clamped
        assertEquals(AdaptiveInterval.middleOf(0), AdaptiveInterval.middleOf(-3))
    }

    // OF-A5/A6: a motion trigger fired five minutes before the car really left; the next look came a stopped interval later.

    @Test
    fun aTriggerThatFindsThePhoneStillIsFollowedByAFewQuickChecks() {
        var d = MotionFollowUp.decide(true, false, MovementState.STOPPED, 0, 3, 90_000L, 450_000L)
        var sinceTrigger = 0L
        var checks = 0
        while (d.followUp) {
            sinceTrigger += d.intervalMs; checks++
            d = MotionFollowUp.decide(false, true, MovementState.STOPPED, d.done, 3, 90_000L, 450_000L)
        }
        assertEquals(3, checks)
        assertEquals(270_000L, sinceTrigger) // looks until 4.5 minutes after the trigger, was: nothing before 7.5 minutes
        assertEquals(450_000L, d.intervalMs) // then the normal pace again
    }

    @Test
    fun noQuickCheckWithoutATriggerNorOnceMovingNorWhenOff() {
        assertFalse(MotionFollowUp.decide(false, false, MovementState.STOPPED, 0, 3, 90_000L, 900_000L).followUp)
        assertFalse(MotionFollowUp.decide(true, false, MovementState.VEHICLE, 0, 3, 90_000L, 15_000L).followUp)
        assertFalse(MotionFollowUp.decide(true, false, MovementState.STOPPED, 0, 0, 90_000L, 900_000L).followUp)
        assertTrue(MotionFollowUp.decide(true, true, MovementState.STOPPED, 3, 3, 90_000L, 900_000L).followUp) // a new trigger starts over
    }
}
