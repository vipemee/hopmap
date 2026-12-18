package io.github.vipemee.hopmap.trace

import org.json.JSONArray
import org.json.JSONObject

/**
 * F4-1: reads the few fields the trace screen needs straight from the stored JSON text of a feature,
 * without building a JSONObject (org.json needs about 0.3 ms per feature on a phone: 7 s for 24,000
 * points). Only for features written by the app itself (compact `JSONObject.toString()` text); a
 * feature that does not look as expected yields null and is skipped by the geometry.
 */
object TraceFields {

    /** The `timestamp` property text (not `sensor_timestamp` / `replaced_timestamp`), or null. */
    fun timestamp(json: String): String? {
        val k = "\"timestamp\":\""
        val i = json.indexOf(k)
        if (i < 0) return null
        val s = i + k.length
        val e = json.indexOf('"', s)
        return if (e < 0) null else json.substring(s, e)
    }

    /** The `replaced_timestamp` property text (the end of the still period a kept point stands for), or null. */
    fun replacedTimestamp(json: String): String? {
        val k = "\"replaced_timestamp\":\""
        val i = json.indexOf(k)
        if (i < 0) return null
        val st = i + k.length
        val e = json.indexOf('"', st)
        return if (e < 0) null else json.substring(st, e)
    }

    /** UI-A3b: the stored `movement` word (walking, vehicle, stopped), or null; only short plain words are taken. */
    fun movement(json: String): String? {
        val k = "\"movement\":\""
        val i = json.indexOf(k)
        if (i < 0) return null
        val s = i + k.length
        val e = json.indexOf('"', s)
        return if (e < 0 || e - s > 16) null else json.substring(s, e).ifEmpty { null }
    }

    /** Position and accuracy of a point feature; null for events (null geometry) and unreadable text. */
    fun position(json: String, row: Int = -1): TraceGeometry.P? {
        if (json.contains("\"geometry\":null")) return null
        val k = "\"coordinates\":["
        val i = json.indexOf(k)
        if (i < 0) return null
        val s = i + k.length
        val comma = json.indexOf(',', s)
        if (comma < 0) return null
        var end = comma + 1
        while (end < json.length && json[end] != ',' && json[end] != ']') end++
        val lon = json.substring(s, comma).toDoubleOrNull() ?: return null
        val lat = json.substring(comma + 1, end).toDoubleOrNull() ?: return null
        val t = timestamp(json)?.let { io.github.vipemee.hopmap.days.FixParser.parseTime(it) } ?: 0L
        val until = replacedTimestamp(json)?.let { io.github.vipemee.hopmap.days.FixParser.parseTime(it) } ?: t
        return TraceGeometry.P(lat, lon, number(json, "\"accuracy_m\":") ?: 50.0, t, maxOf(t, until), row, movement(json))
    }

    private fun number(json: String, key: String): Double? {
        val i = json.indexOf(key)
        if (i < 0) return null
        val s = i + key.length
        var e = s
        while (e < json.length && json[e] != ',' && json[e] != '}') e++
        return json.substring(s, e).toDoubleOrNull()?.takeIf { !it.isNaN() }
    }
}

/**
 * The trace of the screen as JSON text rows in time order. A feature is parsed only when one is shown
 * (the timeline), never all at once.
 */
class TraceData(val rows: List<String>, givenNumbers: IntArray? = null) {
    val size: Int get() = rows.size

    /**
     * EX2: the whole-trace number of each row (1-based among the POINT rows, 0 for an event), the same number as the export's `row`.
     * A view cut to a period keeps the numbers of the whole trace ([givenNumbers]); alone, the rows are numbered from 1.
     */
    val numbers: IntArray by lazy { givenNumbers ?: numberRows(rows) }

    /** The rows whose time is in [fromMs]..[toMs], with their whole-trace numbers kept. */
    fun between(fromMs: Long, toMs: Long, timeOf: (String) -> Long?): TraceData {
        val keep = rows.indices.filter { i -> timeOf(rows[i])?.let { it in fromMs..toMs } == true }
        return TraceData(keep.map { rows[it] }, IntArray(keep.size) { numbers[keep[it]] })
    }

    /** The feature at [index], or null when out of range or unparsable. */
    fun feature(index: Int): JSONObject? =
        rows.getOrNull(index)?.let { runCatching { JSONObject(it) }.getOrNull() }

    companion object {
        val EMPTY = TraceData(emptyList())

        /** EX2: 1-based number of each POINT row (a position), 0 for an event, in the order of [rows] (time order). */
        fun numberRows(rows: List<String>): IntArray {
            var n = 0
            return IntArray(rows.size) { if (TraceFields.position(rows[it]) != null) ++n else 0 }
        }

        fun of(points: JSONArray): TraceData =
            TraceData((0 until points.length()).mapNotNull { points.optJSONObject(it)?.toString() })
    }
}
