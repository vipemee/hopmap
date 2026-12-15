package io.github.vipemee.hopmap.trace

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** EX1: the row number of a point in the diagnostic export (the number "#N" of the issues list). Invented points. */
class Ex1Test {

    private fun ts(min: Int) = String.format("2026-12-15T10:%02d:00Z", min)

    private fun point(min: Int, lat: Double, extra: JSONObject.() -> Unit = {}): JSONObject {
        val props = JSONObject().put("timestamp", ts(min)).put("accuracy_m", 5.0)
        props.extra()
        return JSONObject().put("type", "Feature")
            .put("geometry", JSONObject().put("type", "Point").put("coordinates", JSONArray().put(-30.0).put(lat)))
            .put("properties", props)
    }

    private fun event(min: Int) = JSONObject().put("type", "Feature").put("geometry", JSONObject.NULL)
        .put("properties", JSONObject().put("timestamp", ts(min)).put("event", "movement_state"))

    private fun rowOf(f: JSONObject): Int? = f.getJSONObject("properties").takeIf { it.has("row") }?.getInt("row")

    @Test
    fun `points are numbered from 1 in time order and events have no row`() {
        val list = listOf(point(0, 10.0), point(1, 10.001), event(2), point(3, 10.002), point(4, 10.003))
        val byTs = TraceExport.assignRows(list)
        assertEquals(listOf(1, 2, null, 3, 4), list.map { rowOf(it) })
        assertEquals(3, byTs[ts(3)])
        assertEquals(4, byTs.size)
    }

    @Test
    fun `a simplified export keeps the original numbers, with holes where points were dropped`() {
        // 20 points on a straight line: the simplification keeps the two ends, the rest goes
        val list = (0 until 20).map { point(it, 10.0 + it * 0.0001) }
        TraceExport.assignRows(list)
        val thin = TraceExport.thinFiltered(list, 20.0, 3_600_000L)
        assertTrue(thin.size < list.size)
        assertEquals(1, rowOf(thin.first()))
        assertEquals(20, rowOf(thin.last()))
        val rows = thin.map { rowOf(it)!! }
        assertEquals(rows.sorted(), rows)
    }

    @Test
    fun `the row survives the compact writer`() {
        val list = listOf(point(0, 10.0), point(1, 10.1))
        TraceExport.assignRows(list)
        assertEquals(2, TraceExport.compact(list[1]).getJSONObject("properties").getInt("row"))
        val w = java.io.StringWriter()
        TraceExport.writeArray(w, "traceFiltered", list)
        assertTrue(w.toString().contains("\"row\":2"))
    }

    @Test
    fun `a raw point gets the row only when it was stored`() {
        val filtered = listOf(point(0, 10.0), point(5, 10.1), point(9, 10.2))
        val byTs = TraceExport.assignRows(filtered)
        val raw = listOf(
            point(0, 10.0), // stored
            point(2, 10.05), // a raw point that never reached the filtered trace
            point(5, 10.1) { put("rejected", "REJECT_COARSE") }, // same time as a stored point but rejected
            point(7, 10.15) { put("provisional", true) },
            point(9, 10.2), // stored
            event(9),
        )
        TraceExport.stampRawRows(raw, byTs)
        assertEquals(listOf(1, null, null, null, 3, null), raw.map { rowOf(it) })
    }

    @Test
    fun `an empty or event-only trace gives no numbers`() {
        assertTrue(TraceExport.assignRows(emptyList()).isEmpty())
        val ev = listOf(event(1), event(2))
        assertTrue(TraceExport.assignRows(ev).isEmpty())
        assertNull(rowOf(ev[0]))
        assertFalse(ev[0].getJSONObject("properties").has("row"))
    }
}
