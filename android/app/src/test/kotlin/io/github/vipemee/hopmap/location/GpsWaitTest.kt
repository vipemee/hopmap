package io.github.vipemee.hopmap.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** GW1 + GW2: the drive of 2026-12-30 (synthetic places: a straight line from 0,0; only times, distances and speeds are like the real ones). */
class GpsWaitTest {
    private val guard = 600_000L
    private val maxAcc = 100f

    private class F(val atMs: Long, val gps: Boolean, val acc: Float, val speed: Boolean = true)

    /** The wait as LocationProvider runs it, on a virtual clock: when it ends and what it returns. [waitMs] = the ceiling after the first fix. */
    private fun wait(fixes: List<F>, movement: MovementState, lastGpsAgoMs: Long, waitMs: Long = 5_000L, timeoutMs: Long = 15_000L, enabled: Boolean = true, gpsEnabled: Boolean = true): Pair<Long, F?> {
        val t0 = 1_000_000_000L
        fun held(f: F) = GpsFirst.holds(enabled, gpsEnabled, f.gps, movement, t0 - lastGpsAgoMs, t0 + f.atMs, guard)
        fun cand(f: F) = GpsFirst.Candidate(f.gps, f.acc, held(f))
        var best: F? = null
        var first = 0L
        for (f in fixes.sortedBy { it.atMs }) {
            if (FixWait.remainingMs(t0 + f.atMs, t0, first, best?.acc, waitMs, timeoutMs, maxAcc) <= 0L) break
            if (first == 0L) first = t0 + f.atMs
            if (GpsFirst.replaces(best?.let { cand(it) }, cand(f), maxAcc)) best = f
            if (!held(f) && f.acc < 20f && (f.speed || movement == MovementState.STOPPED)) return f.atMs to best
        }
        return FixWait.remainingMs(t0, t0, first, best?.acc, waitMs, timeoutMs, maxAcc) to best
    }

    private val drive = listOf(F(20, false, 3.8f), F(2_000, true, 7.2f))

    @Test fun `moving, a fused fix after 20 ms no longer ends the wait, the GPS fix 2 s later is the answer`() {
        val (end, fix) = wait(drive, MovementState.WALKING, 60_000L)
        assertEquals(2_000L, end)
        assertTrue(fix!!.gps) // less accurate than the fused one, and yet the one that counts
        // the setting off: what beta50 did
        assertEquals(20L, wait(drive, MovementState.WALKING, 60_000L, enabled = false).first)
        assertFalse(wait(drive, MovementState.WALKING, 60_000L, enabled = false).second!!.gps)
    }

    @Test fun `the start of the drive, 05 21 to 05 25, still stopped but just after a GPS fix`() {
        assertTrue(wait(drive, MovementState.STOPPED, 120_000L).second!!.gps)
    }

    @Test fun `without a GPS fix the wait ends at the ceiling with the fused one, and a retry really gets its 30 s`() {
        val fused = (0..40).map { F(20L + it * 1_000L, false, 3.8f) }
        val (end, fix) = wait(fused, MovementState.WALKING, 60_000L)
        assertEquals(5_020L, end)
        assertFalse(fix!!.gps)
        assertEquals(30_000L, wait(fused, MovementState.WALKING, 60_000L, waitMs = 30_000L, timeoutMs = 30_000L).first)
        assertTrue(wait(fused + F(24_000, true, 12f), MovementState.WALKING, 60_000L, waitMs = 30_000L, timeoutMs = 30_000L).second!!.gps)
    }

    @Test fun `a phone still for long, or without GPS, keeps the short wait`() {
        assertEquals(20L, wait(drive, MovementState.STOPPED, 700_000L).first)
        assertEquals(20L, wait(drive, MovementState.WALKING, 60_000L, gpsEnabled = false).first)
    }

    @Test fun `which fix is kept`() {
        val fused = GpsFirst.Candidate(false, 3.8f, true)
        assertTrue(GpsFirst.replaces(fused, GpsFirst.Candidate(true, 60f, false), maxAcc))
        assertFalse(GpsFirst.replaces(GpsFirst.Candidate(true, 60f, false), fused, maxAcc))
        assertFalse(GpsFirst.replaces(fused, GpsFirst.Candidate(true, 150f, false), maxAcc)) // a useless GPS fix wins nothing
        assertTrue(GpsFirst.replaces(GpsFirst.Candidate(true, 150f, false), fused, maxAcc))
        val accepted = GpsFirst.Candidate(false, 10f, false) // a fused fix the rule accepts: only the accuracy counts, as before
        assertFalse(GpsFirst.replaces(accepted, GpsFirst.Candidate(true, 12f, false), maxAcc))
        assertTrue(GpsFirst.replaces(null, fused, maxAcc))
    }

    @Test fun `the wait and the acceptance rule use the same refusal`() {
        assertEquals(PositionAcceptance.Verdict.REJECT_NON_GPS_MOVING, PositionAcceptance.nonGpsRefusal(MovementState.VEHICLE, 0L, 1_000L, guard))
        assertEquals(PositionAcceptance.Verdict.REJECT_NON_GPS_AFTER_GPS, PositionAcceptance.nonGpsRefusal(MovementState.STOPPED, 1_000L, 2_000L, guard))
        assertNull(PositionAcceptance.nonGpsRefusal(MovementState.STOPPED, 1_000L, 1_000L + guard, guard))
        assertNull(PositionAcceptance.nonGpsRefusal(MovementState.STOPPED, 0L, 1_000L, guard))
    }

    // --- GW2 ---

    private val p = NonGpsRide.Params(minLegs = 2, maxAccM = 20f, minSpeedMps = 4f, maxSpeedMps = 40f, maxGapMs = 240_000L)

    /** (seconds since the previous fix, metres since the previous fix, reported speed) to fixes on a line. */
    private fun line(vararg legs: Triple<Int, Int, Double>): List<NonGpsRide.Fix> {
        var t = 1_000_000L
        var m = 0.0
        return legs.map { (s, d, v) -> t += s * 1000L; m += d; NonGpsRide.Fix(0.0, m / 111_195.0, t, 3.8f, v.toFloat()) }
    }

    private fun run(fixes: List<NonGpsRide.Fix?>, q: NonGpsRide.Params = p): List<Boolean> {
        var st = NonGpsRide.State()
        return fixes.map { st = NonGpsRide.advance(st, it, q); st.active(q) }
    }

    // 05:59:32 to 06:13:22, had the GPS stayed silent
    private val lost = line(
        Triple(0, 0, 3.9), Triple(61, 148, 9.0), Triple(60, 49, 0.0), Triple(46, 208, 5.9), Triple(45, 113, 7.2), Triple(46, 486, 13.0), Triple(60, 326, 9.3),
        Triple(45, 613, 13.9), Triple(46, 514, 0.0), Triple(60, 672, 10.6), Triple(164, 1988, 14.3), Triple(46, 402, 9.0), Triple(45, 721, 23.0), Triple(46, 1064, 24.4), Triple(60, 1300, 24.5),
    )

    @Test fun `the lost drive opens the continuous GPS after 5 minutes and stays seen, the checks stay close`() {
        val seen = run(lost)
        assertEquals(6, seen.indexOf(true)) // 06:04:50
        assertTrue(seen.drop(6).all { it })
        assertEquals(30_000L, NoGpsFix.interval(60_000L, true, 180_000L, true, 30_000L))
        assertEquals(180_000L, NoGpsFix.interval(60_000L, true, 180_000L, false, 30_000L))
        assertEquals(60_000L, NoGpsFix.interval(60_000L, false, 180_000L, false, 30_000L))
        assertEquals(15_000L, NoGpsFix.interval(15_000L, true, 180_000L, true, 30_000L))
    }

    @Test fun `one false place far away never counts, nor the way back from it`() {
        val far = line(Triple(0, 0, 0.0), Triple(60, 300_000, 25.0), Triple(60, 0, 25.0), Triple(60, -300_000, 0.0), Triple(60, 0, 0.0))
        assertTrue(run(far).none { it })
        val inRide = lost.take(7) + NonGpsRide.Fix(3.0, 3.0, lost[6].timeMs + 45_000L, 3f, 25f)
        assertFalse(run(inRide).last())
    }

    @Test fun `no drive without distance, without speed, with a hole or with coarse fixes`() {
        assertTrue(run(line(Triple(0, 0, 9.0), Triple(60, 3, 9.0), Triple(60, 5, 9.0), Triple(60, 2, 9.0))).none { it }) // speed without distance
        assertTrue(run(line(Triple(0, 0, 0.0), Triple(60, 600, 0.0), Triple(60, 600, 0.0), Triple(60, 600, 0.0))).none { it }) // distance without speed
        assertTrue(run(line(Triple(0, 0, 1.4), Triple(60, 80, 1.5), Triple(60, 85, 1.4), Triple(60, 84, 1.5))).none { it }) // a walk
        assertTrue(run(line(Triple(0, 0, 9.0), Triple(300, 2700, 9.0), Triple(300, 2700, 9.0))).none { it }) // too far apart in time
        assertTrue(run(lost.map { NonGpsRide.Fix(it.lat, it.lon, it.timeMs, 60f, it.speedMps) }).none { it })
        assertTrue(run(lost, NonGpsRide.Params(0, 20f, 4f, 40f, 240_000L)).none { it }) // off
    }

    @Test fun `a usable GPS fix ends the series, a standstill ends it after two checks`() {
        assertFalse(run(lost + listOf(null)).last())
        val still = line(Triple(0, 0, 9.0), Triple(45, 400, 9.0), Triple(45, 400, 9.0), Triple(45, 400, 9.0), Triple(30, 0, 0.0), Triple(30, 0, 0.0))
        assertEquals(listOf(false, false, true, true, true, false), run(still))
    }
}
