package io.github.vipemee.hopmap.location

import io.github.vipemee.hopmap.sync.AlarmPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** AT1: the after-trip watch. */
class AfterTripWatchTest {
    private val p = AfterTripWatch.Params()
    private val t0 = 1_000_000_000L
    private val stopped = MovementState.STOPPED
    private val vehicle = 15_000L
    private fun started() = AfterTripWatch.onStateChange(AfterTripWatch.State(), MovementState.VEHICLE, stopped, t0, p)

    @Test fun `a trip that ends starts 20 minutes of checks, from a vehicle and from walking`() {
        assertEquals(t0 + 20 * 60_000L, started().untilMs)
        assertEquals(t0 + 20 * 60_000L, AfterTripWatch.onStateChange(AfterTripWatch.State(), MovementState.WALKING, stopped, t0, p).untilMs)
    }

    @Test fun `no trip, no watch`() {
        assertEquals(AfterTripWatch.State(), AfterTripWatch.onStateChange(AfterTripWatch.State(), stopped, stopped, t0, p))
        assertEquals(AfterTripWatch.State(), AfterTripWatch.onStateChange(AfterTripWatch.State(), null, stopped, t0, p))
    }

    @Test fun `staying stopped does not extend it, moving again ends it`() {
        val s = started()
        assertEquals(s, AfterTripWatch.onStateChange(s, stopped, stopped, t0 + 60_000L, p))
        assertEquals(AfterTripWatch.State(), AfterTripWatch.onStateChange(s, stopped, MovementState.VEHICLE, t0 + 60_000L, p))
    }

    @Test fun `checks every 90 s during the watch, the stopped interval afterwards`() {
        val s = started()
        assertEquals(90_000L, AfterTripWatch.cap(900_000L, stopped, s, t0, p, vehicle))
        assertEquals(90_000L, AfterTripWatch.cap(900_000L, stopped, s, t0 + 20 * 60_000L - 1, p, vehicle))
        assertEquals(900_000L, AfterTripWatch.cap(900_000L, stopped, s, t0 + 20 * 60_000L, p, vehicle))
    }

    @Test fun `it never lengthens a delay and does not apply while moving`() {
        val s = started()
        assertEquals(45_000L, AfterTripWatch.cap(45_000L, stopped, s, t0, p, vehicle))
        assertEquals(300_000L, AfterTripWatch.cap(300_000L, MovementState.WALKING, s, t0, p, vehicle))
    }

    @Test fun `eco checks at its vehicle delay, not faster`() {
        assertEquals(120_000L, AfterTripWatch.cap(AdaptiveInterval.ECO.stoppedMs, stopped, started(), t0, p, AdaptiveInterval.ECO.vehicleMs))
    }

    @Test fun `indoors it slows down after three checks without a fix, one fix restores the pace`() {
        var s = started()
        repeat(2) { s = AfterTripWatch.onCheck(s, true) }
        assertEquals(90_000L, AfterTripWatch.cap(900_000L, stopped, s, t0, p, vehicle))
        s = AfterTripWatch.onCheck(s, true)
        assertEquals(180_000L, AfterTripWatch.cap(900_000L, stopped, s, t0, p, vehicle))
        s = AfterTripWatch.onCheck(s, false)
        assertEquals(90_000L, AfterTripWatch.cap(900_000L, stopped, s, t0, p, vehicle))
    }

    @Test fun `off by setting, and a clock set back does not keep it alive`() {
        assertFalse(AfterTripWatch.active(started(), t0, AfterTripWatch.Params(durationMs = 0L)))
        assertFalse(AfterTripWatch.active(started(), t0 - 3_600_000L, p))
        assertTrue(AfterTripWatch.active(started(), t0, p))
        assertEquals(AfterTripWatch.State(), AfterTripWatch.onCheck(AfterTripWatch.State(), true))
    }

    @Test fun `the watch uses the alarm clock although stopped`() {
        assertTrue(AlarmPolicy.decide(stopped, true, afterTrip = true).alarmClock)
        assertFalse(AlarmPolicy.decide(stopped, true).alarmClock)
        assertFalse(AlarmPolicy.decide(stopped, false, afterTrip = true).alarmClock)
    }
}
