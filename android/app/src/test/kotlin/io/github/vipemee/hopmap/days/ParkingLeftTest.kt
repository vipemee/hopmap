package io.github.vipemee.hopmap.days

import io.github.vipemee.hopmap.util.Geo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** DS5 and DS6 on synthetic rides (invented place in the ocean, see [Sim]). */
class ParkingLeftTest {
    private val p = ParkingParams()

    /** A drive, a parking, a walk of 5 minutes away and back, 10 minutes at rest beside the car. */
    private fun parked(): Pair<Sim, ParkingRecord> {
        val s = Sim("2026-12-10T07:00:00Z")
        s.move(10, 40.0, "vehicle", stepsPerS = 0.0)
        s.move(1, 0.0, "vehicle", stepsPerS = 0.0)
        s.move(5, 4.5, "walking", stepsPerS = 1.7)
        val rec = ParkingRule.find(s.fixes, p)!!
        s.move(5, -4.5, "walking", stepsPerS = 1.7)
        s.move(10, 0.0, "stopped", stepS = 60, stepsPerS = 0.0)
        return s to rec
    }

    private fun Sim.from(rec: ParkingRecord, params: ParkingParams = p) = ParkingRule.leftAt(rec, fixes, params)

    @Test fun `a walk away and back leaves the parking`() {
        val (s, rec) = parked()
        assertNull(s.from(rec))
    }

    @Test fun `a drive from the parked place removes it, whatever the label said`() {
        for (label in listOf("vehicle", "walking", "stopped")) {
            val (s, rec) = parked()
            s.move(3, 25.0, label, stepS = 30, stepsPerS = 0.0)
            assertNotNull(label, s.from(rec))
            assertNull("switched off", s.from(rec, ParkingParams(leaveM = 0.0)))
        }
    }

    @Test fun `a run from the car, and a bus taken further away, keep it`() {
        val (run, rec) = parked()
        run.move(10, 12.0, "walking", stepS = 60, stepsPerS = 2.7)
        assertNull(run.from(rec))
        val (bus, rec2) = parked()
        bus.move(6, 4.5, "walking", stepS = 30, stepsPerS = 1.7)
        bus.move(10, 30.0, "vehicle", stepsPerS = 0.0)
        assertNull(bus.from(rec2))
    }

    @Test fun `after hours at rest the first point away comes late, the drive is still seen`() {
        val (s, rec) = parked()
        s.t += 14 * 60_000L // the next check of a resting phone finds the car 400 m away
        s.lat += 400 / 111_320.0
        s.add("stopped")
        s.move(2, 25.0, "vehicle", stepsPerS = 0.0)
        assertNotNull(s.from(rec))
    }

    @Test fun `a walk of 400 m found late, then a bus, keeps it`() {
        val (s, rec) = parked()
        s.t += 14 * 60_000L
        s.lat += 400 / 111_320.0
        s.add("walking", steps = 520)
        s.move(5, 30.0, "vehicle", stepsPerS = 0.0)
        assertNull(s.from(rec))
    }

    @Test fun `a bus stop just outside the distance keeps it`() {
        val (s, rec) = parked()
        s.move(2, 4.5, "walking", stepS = 60, stepsPerS = 1.7)
        s.move(1, 4.5, "walking", stepS = 60, stepsPerS = 1.7)
        s.move(5, 30.0, "vehicle", stepsPerS = 0.0)
        assertNull(s.from(rec))
    }

    @Test fun `a way that was not recorded keeps it`() {
        val (s, rec) = parked()
        s.gap(30, "location_off", metres = 9000.0)
        s.move(5, 30.0, "vehicle", stepsPerS = 0.0)
        assertNull(s.from(rec))
    }

    @Test fun `a short drive that was never seen as one gives the new place`() {
        val (s, rec) = parked()
        s.move(3, 25.0, "stopped", stepS = 60, stepsPerS = 0.0)
        val lat = s.lat
        s.move(3, 4.0, "walking", stepS = 60, stepsPerS = 1.6)
        assertNotNull(s.from(rec))
        val now = ParkingRule.find(s.fixes, p)!!
        assertTrue(now.at > rec.at)
        assertTrue(Geo.distanceM(now.lat, now.lon, lat, s.lon) < 5.0)
        assertEquals("labels only: still the old one", rec.at, ParkingRule.find(s.fixes, ParkingParams(driveLegM = 0.0))!!.at)
    }

    @Test fun `no parking in the middle of a drive that is seen late`() {
        // The state still says walking while the car drives on: the last vehicle point is not a parking.
        val s = Sim("2026-12-10T07:00:00Z")
        s.move(5, 40.0, "vehicle", stepsPerS = 0.0)
        s.move(5, 40.0, "walking", stepS = 30, stepsPerS = 0.0)
        assertNull(ParkingRule.find(s.fixes, p))
    }

    @Test fun `walks and runs are never relabelled`() {
        val s = Sim("2026-12-10T07:00:00Z")
        s.move(10, 5.0, "walking", stepS = 90, stepsPerS = 1.7)
        s.move(10, 12.0, "walking", stepS = 60, stepsPerS = 2.7)
        s.move(10, 12.0, "walking", stepS = 60, stepsPerS = null) // no counter: nothing is assumed
        assertTrue(ParkingRule.relabelDrives(s.fixes, p).all { it.movement == "walking" })
    }

    @Test fun `GPS lost while sitting in the parked car does not hide the drive before it`() {
        fun ride(reason: String): Sim {
            val s = Sim("2026-12-10T07:00:00Z")
            s.move(8, 40.0, "vehicle", stepsPerS = 0.0)
            s.move(1, 0.0, "vehicle", stepsPerS = 0.0)
            s.gap(3, reason)
            s.move(1, 0.0, "vehicle", stepsPerS = 0.0)
            s.move(3, 4.5, "walking", stepsPerS = 1.7)
            return s
        }
        assertNotNull(ParkingRule.find(ride("no_gps_fix").fixes, p))
        assertNull(ParkingRule.find(ride("location_off").fixes, p))
    }
}
