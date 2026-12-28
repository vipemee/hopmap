package io.github.vipemee.hopmap.days

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** D5-3 on synthetic trips: invented coordinates in an arbitrary place, never real data. */
class ParkingTest {

    private val p = ParkingParams()

    /** Home, a drive of [driveMin] minutes, [waitMin] minutes at rest still labelled vehicle (the state lags), then walking. */
    private fun driveAndPark(s: Sim, driveMin: Int = 20, waitMin: Int = 3, stoppedMin: Int = 1) {
        s.move(driveMin, 50.0, "vehicle")
        s.move(waitMin, 0.0, "vehicle")
        if (stoppedMin > 0) s.move(stoppedMin, 0.0, "stopped")
        s.move(3, 4.5, "walking")
    }

    @Test
    fun `parking after a drive is recorded where the car came to rest`() {
        val s = Sim("2026-12-10T07:00:00Z")
        s.still(30)
        s.move(1, 4.5, "walking")
        s.move(20, 50.0, "vehicle")
        val latAtRest = s.lat
        val restT = s.t
        s.move(3, 0.0, "vehicle")
        s.move(1, 0.0, "stopped")
        s.move(3, 4.5, "walking")
        val r = ParkingRule.find(s.fixes, p)
        assertNotNull(r)
        assertEquals(latAtRest, r!!.lat, 0.00001)
        assertTrue("rest time is the arrival, not the walk (at=${r.at} rest=$restT)", Math.abs(r.at - restT) <= 10_000L)
        assertFalse(r.manual)
        assertEquals(8.0, r.accM, 0.01)
        assertTrue(r.tripStart < r.at)
    }

    @Test
    fun `no walking yet means no parking`() {
        val s = Sim("2026-12-10T07:00:00Z")
        s.move(20, 50.0, "vehicle")
        s.move(3, 0.0, "vehicle")
        assertNull(ParkingRule.find(s.fixes, p))
    }

    @Test
    fun `a stop in traffic is not a parking, only the final stop is`() {
        val s = Sim("2026-12-10T07:00:00Z")
        s.move(10, 50.0, "vehicle")
        s.move(4, 0.0, "vehicle")       // red light, queue: still vehicle
        s.move(10, 50.0, "vehicle")     // and the drive goes on
        // Nothing but the drive so far: no walking, no record.
        assertNull(ParkingRule.find(s.fixes, p))
        val latAtRest = s.lat
        s.move(3, 0.0, "vehicle")
        s.move(3, 4.5, "walking")
        val r = ParkingRule.find(s.fixes, p)!!
        assertEquals(latAtRest, r.lat, 0.00001) // the second stop, not the first
    }

    @Test
    fun `walking that starts long after the stop is not a parking`() {
        val s = Sim("2026-12-10T07:00:00Z")
        s.move(20, 50.0, "vehicle")
        s.move(15, 0.0, "vehicle") // 15 minutes at rest: beyond the 10 minutes of the setting
        s.move(3, 4.5, "walking")
        // MV3: the walk starts at the car (within 150 m): up to an hour is allowed; the old 10 minutes still apply with the near rule off.
        assertNotNull(ParkingRule.find(s.fixes, p))
        assertNull(ParkingRule.find(s.fixes, ParkingParams(walkNearS = 0)))
        // The same trace with a longer allowance (it is a setting).
        assertNotNull(ParkingRule.find(s.fixes, ParkingParams(walkNearS = 0, walkWithinS = 1200)))
    }

    @Test
    fun `a drive followed by a train gap is not a parking`() {
        val s = Sim("2026-12-10T07:00:00Z")
        s.move(15, 50.0, "vehicle")
        s.move(2, 0.0, "vehicle")
        s.gap(40, "location_off", metres = 20_000.0, movement = "vehicle") // underground, then the walk
        s.move(3, 4.5, "walking")
        assertNull(ParkingRule.find(s.fixes, p))
    }

    @Test
    fun `two parkings in a row, the latest wins and the first stays findable`() {
        val s = Sim("2026-12-10T07:00:00Z")
        driveAndPark(s)
        val firstCut = s.fixes.size
        val rest1 = ParkingRule.find(s.fixes, p)!!
        s.move(2, 4.5, "walking")       // shopping on foot
        driveAndPark(s, driveMin = 12)
        val rest2 = ParkingRule.find(s.fixes, p)!!
        assertTrue(rest2.at > rest1.at)
        assertTrue(rest2.lat > rest1.lat) // the sim always goes north
        // Cut after the first walk: the first parking only.
        val onlyFirst = ParkingRule.find(s.fixes.subList(0, firstCut), p)!!
        assertEquals(rest1.at, onlyFirst.at)
    }

    @Test
    fun `a very short drive is not a parking`() {
        val s = Sim("2026-12-10T07:00:00Z")
        s.move(1, 12.0, "vehicle") // 200 m in a minute: a move of the car in a car park
        s.move(2, 0.0, "vehicle")
        s.move(3, 4.5, "walking")
        assertNull(ParkingRule.find(s.fixes, p))
        assertNotNull(ParkingRule.find(s.fixes, ParkingParams(minDriveM = 100.0, minDriveS = 30)))
    }

    @Test
    fun `no good fix means no record, the owner can mark by hand`() {
        val s = Sim("2026-12-10T07:00:00Z")
        driveAndPark(s)
        val poor = s.fixes.map { Fix(it.t, it.lat, it.lon, 60.0, it.ele, it.movement, it.gapReason, it.gapMovement) }
        assertNull(ParkingRule.find(poor, p))
    }

    @Test
    fun `the record round trips and keeps no more than its fields`() {
        val r = ParkingRecord(1_796_995_000_000L, 10.5, -30.25, 8.0, 1_796_993_000_000L, false)
        val back = ParkingRecord.fromJson(r.toJson())!!
        assertEquals(r.at, back.at); assertEquals(r.lat, back.lat, 0.0); assertEquals(r.lon, back.lon, 0.0)
        assertEquals(r.accM, back.accM, 0.0); assertEquals(r.tripStart, back.tripStart); assertFalse(back.manual)
        assertNull(ParkingRecord.fromJson("{\"v\":2,\"kind\":\"parking\",\"at\":1,\"lat\":0,\"lon\":0}")) // a reader ignores a newer version
        assertNull(ParkingRecord.fromJson("not json"))
        val m = ParkingRule.manual(11.0, -31.0, 42L)
        assertTrue(m.manual); assertEquals(0.0, m.accM, 0.0); assertEquals(42L, m.at)
        assertTrue(ParkingRecord.fromJson(m.toJson())!!.manual)
    }
}

/** B2-4: a walk labelled "vehicle" is no drive. */
class ParkingMedianSpeedTest {
    @Test
    fun `a walk wrongly labelled vehicle leaves no parking`() {
        val s = Sim("2026-12-10T07:00:00Z")
        s.still(30)
        s.move(30, 6.0, "vehicle")     // 6 km/h for half an hour, state says vehicle
        s.move(3, 0.0, "vehicle")
        s.move(1, 0.0, "stopped")
        s.move(3, 4.5, "walking")
        assertNull(ParkingRule.find(s.fixes, ParkingParams()))
        // the older rule (no median check) did take it
        assertNotNull(ParkingRule.find(s.fixes, ParkingParams(minMedianKmh = 0.0)))
    }

    @Test
    fun `a real drive still leaves a parking with the median check on`() {
        val s = Sim("2026-12-10T07:00:00Z")
        s.still(30)
        s.move(20, 50.0, "vehicle")
        s.move(3, 0.0, "vehicle")
        s.move(1, 0.0, "stopped")
        s.move(3, 4.5, "walking")
        assertNotNull(ParkingRule.find(s.fixes, ParkingParams()))
    }
}

class ParkingCorrectionTest {
    private fun rec(at: Long, ts: Long, manual: Boolean = false) = ParkingRecord(at, 10.0, -30.0, 8.0, ts, manual)

    @Test
    fun `a trip corrected to walk drops the record made from it, never a manual mark`() {
        val recs = listOf(rec(2_000, 1_000), rec(9_000, 8_000), rec(2_500, 0, manual = true))
        assertEquals(listOf(2_000L), ParkingRule.recordsToDropForCorrection(recs, 1_000, 2_100, "walk"))
    }

    @Test
    fun `a correction to vehicle or the removal of the correction drops nothing`() {
        val recs = listOf(rec(2_000, 1_000))
        assertTrue(ParkingRule.recordsToDropForCorrection(recs, 1_000, 2_100, "vehicle").isEmpty())
        assertTrue("FB6", ParkingRule.recordsToDropForCorrection(recs, 1_000, 2_100, "car").isEmpty())
        assertTrue(ParkingRule.recordsToDropForCorrection(recs, 1_000, 2_100, null).isEmpty())
    }
}
