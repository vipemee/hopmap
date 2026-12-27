package io.github.vipemee.hopmap.days

import io.github.vipemee.hopmap.location.VehicleWalk
import io.github.vipemee.hopmap.phases.PhaseLabeler
import io.github.vipemee.hopmap.util.Geo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** VE3 and VE4: the journal and the parking after a walk that began while the state still said "vehicle". Invented coordinates. */
class VehicleWalksTest {

    /** Home, a drive, [restS] at rest, then [lateMin] minutes of a 5.4 km/h walk still labelled vehicle, then the walk with its label. */
    private class Trip(lateMin: Int = 6, restS: Int = 30, steps: Double? = 1.7) {
        val s = Sim("2026-12-10T07:00:00Z")
        val restLat: Double
        val restT: Long
        val firstStep: Long
        val exit: Long
        init {
            s.still(30)
            s.move(20, 50.0, "vehicle", stepsPerS = steps?.let { 0.0 })
            restLat = s.lat; restT = s.t
            for (i in 1..restS / 10) { s.t += 10_000L; s.add("vehicle", steps?.let { 0L }) }
            firstStep = s.t
            s.move(lateMin, 5.4, "vehicle", stepsPerS = steps)
            exit = s.t
            s.move(6, 5.4, "walking", stepsPerS = steps)
            s.still(20)
        }
        val walk get() = VehicleWalk(firstStep, exit, exit)
        fun distToCar(r: ParkingRecord) = Geo.distanceM(restLat, s.lon, r.lat, r.lon)
    }

    @Test fun `the journal splits at the first steps`() {
        val t = Trip()
        fun trips(f: List<Fix>) = DaySegmenter.segment(f, DayParams()).filterIsInstance<Seg.TripSeg>().map { it.trip }
        val before = trips(t.s.fixes)
        assertTrue("the bug: the walk is in the car trip", before[0].end >= t.exit - 10_000L)
        val after = trips(VehicleWalks.apply(t.s.fixes, listOf(t.walk)))
        assertEquals(listOf("vehicle", "walk"), after.map { it.modeGuess })
        assertTrue("walk from ${after[1].start}, first steps ${t.firstStep}", after[1].start - t.firstStep in 0..10_000L)
        assertEquals(after[1].start, after[0].end)
        assertEquals(1080.0, after[1].distanceM.toDouble(), 40.0) // 12 minutes at 5.4 km/h
        assertTrue("steps ${after[1].steps}", after[1].steps!! in 1150L..1250L)
        assertEquals(before.sumOf { it.distanceM }.toDouble(), after.sumOf { it.distanceM }.toDouble(), 5.0)
        // the labels of the desktop copy say the same
        val lab = PhaseLabeler.label(VehicleWalks.apply(t.s.fixes, listOf(t.walk)), DayParams())
        assertEquals(listOf("rest", "vehicle", "walk", "rest"), lab.phases.map { it.activity })
    }

    @Test fun `standing after the walk is not a vehicle either`() {
        val w = VehicleWalk(100, 200, 300)
        fun f(t: Long, mv: String = "vehicle") = Fix(t, 1.0, 2.0, 5.0, null, mv, null, null, 7L)
        val out = VehicleWalks.apply(listOf(f(50), f(100), f(150), f(250), f(300), f(301), f(260, "walking")), listOf(w))
        assertEquals(listOf("vehicle", "vehicle", "walking", "stopped", "stopped", "vehicle", "walking"), out.map { it.movement })
        assertEquals(7L, out[2].steps)
        val same = listOf(f(150))
        assertSame(same, VehicleWalks.apply(same, emptyList()))
    }

    @Test fun `the list survives storage, forgets what is older than the trace, and ignores rubbish`() {
        val day = 86_400_000L
        val a = VehicleWalk(1 * day, 1 * day + 5, 1 * day + 9); val b = VehicleWalk(5 * day, 5 * day + 5, 5 * day + 9); val c = VehicleWalk(9 * day, 9 * day + 5, 9 * day + 9)
        assertEquals(listOf(b, c), VehicleWalks.add(listOf(a, b), c, 7))
        assertEquals(listOf(a, b, c), VehicleWalks.add(listOf(a, b), c, 0))
        assertEquals(listOf(a, b), VehicleWalks.decode(VehicleWalks.encode(listOf(a, b))))
        assertEquals(listOf(a), VehicleWalks.decode("x;1,2;${VehicleWalks.encode(listOf(a))}"))
        assertTrue(VehicleWalks.decode(null).isEmpty())
        val two = VehicleWalks.apply(listOf(b.fromMs + 2, c.fromMs + 2, c.fromMs - 2).map { Fix(it, 0.0, 0.0, 5.0, null, "vehicle", null, null) }, listOf(a, b, c))
        assertEquals(listOf("walking", "walking", "vehicle"), two.map { it.movement })
    }

    @Test fun `the parking is at the car after a brisk walk still labelled vehicle`() {
        val p = ParkingParams()
        val t = Trip()
        // the bug: without the steps the rest point follows the walker
        assertTrue(t.distToCar(ParkingRule.find(t.s.fixes, ParkingParams(walkSteps = 0))!!) > 400)
        // steps on the points alone, and the dated walk alone
        for (r in listOf(ParkingRule.find(t.s.fixes, p), ParkingRule.find(VehicleWalks.apply(t.s.fixes, listOf(t.walk)), ParkingParams(walkSteps = 0)))) {
            assertNotNull(r)
            assertTrue("${t.distToCar(r!!)} m", t.distToCar(r) < 1.0)
            assertTrue(Math.abs(r.at - t.restT) <= 10_000L)
        }
    }

    @Test fun `a thinned trace with steps on a few points leads back near the car, and to it with the dated walk`() {
        val t = Trip()
        var k = 0
        val thin = t.s.fixes.map { f ->
            if (f.movement != "vehicle" || f.t <= t.restT || ++k % 5 == 0) f else Fix(f.t, f.lat, f.lon, f.acc, f.ele, f.movement, f.gapReason, f.gapMovement, null)
        }
        // only as far as the first point with steps: at most the walk of one cycle remains
        assertTrue(t.distToCar(ParkingRule.find(thin, ParkingParams())!!) < 75.0)
        assertTrue(t.distToCar(ParkingRule.find(VehicleWalks.apply(thin, listOf(t.walk)), ParkingParams())!!) < 1.0)
    }

    @Test fun `a crawl to the parking place without steps does not move the parking back`() {
        for (steps in listOf(0.0, null)) {
            val s = Sim("2026-12-10T07:00:00Z")
            s.move(10, 50.0, "vehicle", stepsPerS = steps)
            s.move(3, 0.0, "vehicle", stepsPerS = steps) // a red light
            s.move(3, 7.0, "vehicle", stepsPerS = steps) // a jam, at foot speed
            val lat = s.lat
            s.move(2, 0.0, "vehicle", stepsPerS = steps)
            s.move(3, 4.5, "walking", stepsPerS = steps?.let { 1.7 })
            assertEquals(lat, ParkingRule.find(s.fixes, ParkingParams())!!.lat, 0.00001)
        }
    }

    @Test fun `a red light before the last stretch is not the parking`() {
        val s = Sim("2026-12-10T07:00:00Z")
        s.move(10, 50.0, "vehicle", stepsPerS = 0.0)
        s.move(4, 0.0, "vehicle", stepsPerS = 0.0)
        s.move(5, 50.0, "vehicle", stepsPerS = 0.0)
        assertNull(ParkingRule.find(s.fixes, ParkingParams()))
        val lat = s.lat
        s.move(4, 5.4, "vehicle", stepsPerS = 1.7)
        s.move(2, 5.4, "walking", stepsPerS = 1.7)
        assertEquals(lat, ParkingRule.find(s.fixes, ParkingParams())!!.lat, 0.00001)
    }
}
