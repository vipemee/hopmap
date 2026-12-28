package io.github.vipemee.hopmap.days

import io.github.vipemee.hopmap.sync.DaysUpload
import io.github.vipemee.hopmap.trace.TracePond
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** FB6: "vehicle", "car" and "other_vehicle" are one activity; days stored with the old words lose nothing. */
class VehicleMergeTest {
    private fun trip(id: Long, user: String?, metres: Long = 1000, s: Long = 100) =
        Trip(id, id * 1_000_000, id * 1_000_000 + s * 1000, "vehicle", 0.8, user, metres, s, 36.0, 30.0, 36.0, 40.0, listOf(36 to s), null, emptyList())

    private val trips = listOf(trip(1, "car"), trip(2, "other_vehicle", 2000, 200), trip(3, null, 4000, 400), trip(4, "bus", 8000, 800))

    /** As beta47 stored it: one total per word. */
    private val stored = DaySummary(
        "2026-12-10", 60, 3, 0, true, false, null, Totals(1500, 0, 0, 15000),
        mapOf(
            "car" to ModeTotals(100, 1000, 1, listOf(36 to 100L)), "other_vehicle" to ModeTotals(200, 2000, 1, listOf(36 to 200L)),
            "vehicle" to ModeTotals(400, 4000, 1, listOf(36 to 400L)), "bus" to ModeTotals(800, 8000, 1, listOf(36 to 800L)),
        ), emptyList(), trips,
    ).toJson().toString()

    private val day = DaySummary.fromJson(JSONObject(stored))!!

    @Test fun `the totals of the old words add up under vehicle`() {
        assertEquals(setOf("vehicle", "bus"), day.byMode.keys)
        val v = day.byMode.getValue("vehicle")
        assertEquals(listOf(700L, 7000L, 3L), listOf(v.s, v.m, v.trips.toLong()))
        assertEquals(listOf(36 to 700L), v.hist)
        assertEquals(day.totals.distanceM, day.byMode.values.sumOf { it.m })
        assertEquals(day.totals.movingS, day.byMode.values.sumOf { it.s })
    }

    @Test fun `trips are read as vehicle and keep the stored word`() {
        assertEquals(listOf("vehicle", "vehicle", "vehicle", "bus"), day.trips.map { it.mode })
        assertEquals(listOf("car", "other_vehicle", null, "bus"), day.trips.map { it.modeUser })
        assertEquals(1, day.trips.take(3).map { DayText.tripLabel(it) }.toSet().size)
    }

    @Test fun `what leaves the phone has the merged word only`() {
        val o = DaysUpload.dayForUpload(day)
        val sent = o.getJSONArray("trips").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        assertEquals(listOf("vehicle", "vehicle", "bus"), sent.filter { !it.isNull("mode_user") }.map { it.getString("mode_user") })
        assertEquals(setOf("vehicle", "bus"), o.getJSONObject("byMode").keys().asSequence().toSet())
    }

    @Test fun `the trace reads the old words too`() {
        assertEquals("vehicle", TracePond.activityOfMovement("car"))
        assertEquals("vehicle", TracePond.activityOfMovement("other_vehicle"))
        assertNull(TracePond.activityOfMovement("stopped"))
    }
}
