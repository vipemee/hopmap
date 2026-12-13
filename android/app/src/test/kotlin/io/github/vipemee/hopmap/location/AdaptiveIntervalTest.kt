package io.github.vipemee.hopmap.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A2-2: a pending upgrade schedules the next fix at the candidate's (faster) pace. */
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
        val r = AdaptiveInterval.DEFAULT_RANGES
        val d = AdaptiveInterval.next(AdaptiveInterval.effectiveState(MovementState.STOPPED, MovementState.WALKING), r)
        assertTrue("next fix in $d ms", d <= r.walking().third)
        assertTrue(d < r.stopped().second)
    }

    /** OD-1: the default check interval while still is 5 minutes, both the heartbeat preset and the status renewal. */
    @Test
    fun theDefaultCheckIntervalWhileStillIsFiveMinutes() {
        assertEquals(300_000L to 300_000L, AdaptiveInterval.heartbeatRange(AdaptiveInterval.DEFAULT_HEARTBEAT_IDX))
        assertEquals(5 * 60_000L, AdaptiveInterval.DEFAULT_STATUS_HEARTBEAT_MS)
    }

    /** OD-1: the old default (15-30 min) is still a selectable preset, at the same index as before, so a stored choice keeps its meaning. */
    @Test
    fun theOldDefaultStaysSelectableAtTheSameIndex() {
        assertEquals(900_000L to 1_800_000L, AdaptiveInterval.heartbeatRange(AdaptiveInterval.OLD_DEFAULT_HEARTBEAT_IDX))
        assertEquals(5, AdaptiveInterval.OLD_DEFAULT_HEARTBEAT_IDX)
        assertEquals(300_000L to 900_000L, AdaptiveInterval.heartbeatRange(4))
        assertEquals(30 * 60_000L, AdaptiveInterval.OLD_DEFAULT_STATUS_HEARTBEAT_MS)
    }

    @Test
    fun anOutOfRangeStoredIndexIsClamped() {
        assertEquals(AdaptiveInterval.heartbeatRange(AdaptiveInterval.PRESETS.lastIndex), AdaptiveInterval.heartbeatRange(99))
        assertEquals(AdaptiveInterval.heartbeatRange(0), AdaptiveInterval.heartbeatRange(-3))
    }
}
