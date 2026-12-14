package io.github.vipemee.hopmap.days

import io.github.vipemee.hopmap.location.GapReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * MV3 on synthetic rides SHAPED like the two rides of the beta32 log (rest at 08:31 and at 18:48): a false F5 gap reason on the
 * first stopped point, and a wait of 1641 s or 2929 s before the walk. Invented coordinates, no real data.
 */
class Mv3Test {

    private val p = ParkingParams()

    /** A drive of 20 minutes, then [waitS] seconds at rest (state "stopped", the first point carries [gap]), then a walk of 3 minutes. */
    private fun ride(waitS: Int, gap: String? = "timer_late", gapGapS: Int = 60, walkKmh: Double = 4.5): Sim {
        val s = Sim("2026-12-10T07:00:00Z")
        s.still(30)
        s.move(1, 4.5, "walking")
        s.move(20, 50.0, "vehicle")
        s.move(1, 0.0, "vehicle")
        if (gap != null) s.gap(gapGapS / 60 + if (gapGapS % 60 > 0) 0 else 0, gap) // the first stopped point carries the reason
        s.move((waitS / 60), 0.0, "stopped")
        s.move(3, walkKmh, "walking")
        return s
    }

    @Test
    fun `morning shape, a false timer_late on the first stopped point and a wait of 1641 s still give a parking`() {
        val s = ride(waitS = 1641)
        val r = ParkingRule.find(s.fixes, p)
        assertNotNull("the owner's first ride must give a record", r)
    }

    @Test
    fun `evening shape, a wait of 2929 s near the car gives a parking`() {
        val s = ride(waitS = 2929, gap = "service_overdue")
        assertNotNull(ParkingRule.find(s.fixes, p))
    }

    @Test
    fun `the same rides gave nothing with the old rule values`() {
        val old = ParkingParams(walkNearS = 0, denseGapS = 0, stoppedConfirmS = 0)
        assertNull(ParkingRule.find(ride(1641).fixes, old))
        assertNull(ParkingRule.find(ride(2929, "service_overdue").fixes, old))
    }

    @Test
    fun `a real gap between the drive and the walk is still no parking`() {
        // a timer_late that really was a hole (15 minutes between stored points) and a location_off
        assertNull(ParkingRule.find(ride(waitS = 600, gap = "timer_late", gapGapS = 900).fixes, p))
        assertNull(ParkingRule.find(ride(waitS = 600, gap = "location_off", gapGapS = 60).fixes, p))
        assertNull(ParkingRule.find(ride(waitS = 600, gap = "process_restarted", gapGapS = 60).fixes, p))
    }

    @Test
    fun `a wait beyond an hour, or a walk that starts far from the rest point after 20 minutes, is no parking`() {
        assertNull(ParkingRule.find(ride(waitS = 4200).fixes, ParkingParams(stoppedConfirmS = 0))) // a walk after more than an hour is not tied to the drive
        assertNotNull("with a still stop of 3 minutes or more the car is parked anyway", ParkingRule.find(ride(waitS = 4200).fixes, p))
        // the first walking point is more than 150 m from the rest point: the 10 minute allowance applies
        assertNull(ParkingRule.find(ride(waitS = 1200, walkKmh = 150.0).fixes, p.let { ParkingParams(stoppedConfirmS = 0) }))
    }

    @Test
    fun `a walk labelled vehicle and a drive that never was are no parking`() {
        val s = Sim("2026-12-10T07:00:00Z")
        s.still(30)
        s.move(20, 4.5, "vehicle") // a walk wrongly labelled vehicle (B2-4)
        s.move(2, 0.0, "stopped")
        s.move(3, 4.5, "walking")
        assertNull(ParkingRule.find(s.fixes, p))
        val still = Sim("2026-12-10T07:00:00Z")
        still.still(120)
        assertNull(ParkingRule.find(still.fixes, p))
    }

    @Test
    fun `a still stop after the drive is a parking without any walk, once it lasts`() {
        val s = Sim("2026-12-10T07:00:00Z")
        s.move(20, 50.0, "vehicle")
        s.move(1, 0.0, "vehicle")
        s.move(1, 0.0, "stopped")
        assertNull("two minutes at rest is not enough", ParkingRule.find(s.fixes, p))
        s.move(3, 0.0, "stopped")
        assertNotNull(ParkingRule.find(s.fixes, p))
        assertNull(ParkingRule.find(s.fixes, ParkingParams(stoppedConfirmS = 0)))
    }

    @Test
    fun `a red light that the drive resumes from leaves no parking`() {
        val s = Sim("2026-12-10T07:00:00Z")
        s.move(10, 50.0, "vehicle")
        s.move(4, 0.0, "stopped")
        s.move(10, 50.0, "vehicle")
        assertNull(ParkingRule.find(s.fixes, p))
    }

    // --- when the detection runs ---

    @Test
    fun `the detection waits for an accepted walking point, then runs, and stops asking once it recorded`() {
        var st = ParkingTrigger.State()
        // the drive goes on
        st = ParkingTrigger.decide(st, "vehicle", "vehicle", true, 1_000L, p).state
        // the state leaves vehicle on a REJECTED fix: nothing runs, the mark stays
        var d = ParkingTrigger.decide(st, "vehicle", "walking", false, 100_000L, p)
        assertFalse(d.run); assertEquals(100_000L, d.state.pendingSinceMs)
        // the next cycle stores an accepted walking point: it runs
        d = ParkingTrigger.decide(d.state, "walking", "walking", true, 160_000L, p)
        assertTrue(d.run)
        // not again within two minutes, again later, never more than three times
        assertFalse(ParkingTrigger.decide(d.state, "walking", "walking", true, 200_000L, p).run)
        d = ParkingTrigger.decide(d.state, "walking", "walking", true, 300_000L, p); assertTrue(d.run)
        d = ParkingTrigger.decide(d.state, "walking", "walking", true, 500_000L, p); assertTrue(d.run)
        assertFalse(ParkingTrigger.decide(d.state, "walking", "walking", true, 700_000L, p).run)
        assertEquals(0L, ParkingTrigger.recorded().pendingSinceMs)
    }

    @Test
    fun `vehicle to stopped runs the detection after 3 minutes, and a new vehicle state clears the mark`() {
        var d = ParkingTrigger.decide(ParkingTrigger.State(), "vehicle", "stopped", true, 0L + 1_000L, p)
        assertFalse(d.run)
        d = ParkingTrigger.decide(d.state, "stopped", "stopped", true, 1_000L + 120_000L, p)
        assertFalse(d.run)
        d = ParkingTrigger.decide(d.state, "stopped", "stopped", true, 1_000L + 181_000L, p)
        assertTrue(d.run)
        assertEquals(0L, ParkingTrigger.decide(d.state, "stopped", "vehicle", true, 2_000_000L, p).state.pendingSinceMs)
        // the mark ends after the lookback
        val old = ParkingTrigger.State(pendingSinceMs = 1_000L)
        assertEquals(0L, ParkingTrigger.decide(old, "walking", "walking", false, 1_000L + 121 * 60_000L, p).state.pendingSinceMs)
    }

    // --- F5 gap reasons from the stored fix times ---

    @Test
    fun `a late cycle whose stored fixes are dense is not a gap, a real hole is`() {
        val from = 1_000_000L
        val to = from + 300_000L // the cycle came 300 s after the previous one
        val dense = (1..29).map { from + it * 10_000L }
        assertTrue(GapReason.coveredByFixes(dense, from, to, 120_000L))
        val hole = dense.filter { it < from + 100_000L || it > from + 250_000L } // 150 s without a fix
        assertFalse(GapReason.coveredByFixes(hole, from, to, 120_000L))
        assertFalse(GapReason.coveredByFixes(emptyList(), from, to, 120_000L))
        assertTrue(GapReason.SOFT.contains(GapReason.TIMER_LATE) && !GapReason.SOFT.contains(GapReason.PROCESS_RESTARTED))
    }
}
