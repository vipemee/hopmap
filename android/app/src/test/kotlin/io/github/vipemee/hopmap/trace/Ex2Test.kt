package io.github.vipemee.hopmap.trace

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** EX2: the map shows the whole-trace point number, also inside a period filter; it equals the export's `row`. Synthetic rows. */
class Ex2Test {
    private fun ts(min: Int) = String.format("2026-12-15T10:%02d:00Z", min)
    private fun point(min: Int) = """{"type":"Feature","geometry":{"type":"Point","coordinates":[-30.0,10.${min}]},"properties":{"timestamp":"${ts(min)}","accuracy_m":5.0}}"""
    private fun event(min: Int) = """{"type":"Feature","geometry":null,"properties":{"timestamp":"${ts(min)}","event":"x"}}"""
    private fun timeOf(r: String): Long? = TraceFields.timestamp(r)?.let { java.time.Instant.parse(it).toEpochMilli() }

    private val rows = listOf(point(0), point(1), event(2), point(3), point(4), event(5), point(6), point(7))

    @Test fun `points are numbered from 1, events get 0`() {
        assertArrayEquals(intArrayOf(1, 2, 0, 3, 4, 0, 5, 6), TraceData(rows).numbers)
    }

    @Test fun `a period keeps the whole-trace numbers instead of restarting at 1`() {
        val from = timeOf(point(3))!!; val to = timeOf(point(6))!!
        val view = TraceData(rows).between(from, to, ::timeOf)
        assertEquals(4, view.size) // point 3, point 4, event 5, point 6
        assertArrayEquals(intArrayOf(3, 4, 0, 5), view.numbers)
    }

    @Test fun `a period of a period still keeps the numbers`() {
        val a = TraceData(rows).between(timeOf(point(1))!!, timeOf(point(7))!!, ::timeOf)
        val b = a.between(timeOf(point(4))!!, timeOf(point(7))!!, ::timeOf)
        assertArrayEquals(intArrayOf(4, 0, 5, 6), b.numbers)
    }

    @Test fun `the map number equals the export row`() {
        val features = rows.map { JSONObject(it) }
        TraceExport.assignRows(features)
        val exportRows = features.map { it.getJSONObject("properties").optInt("row", 0) }
        assertEquals(exportRows, TraceData(rows).numbers.toList())
    }
}
