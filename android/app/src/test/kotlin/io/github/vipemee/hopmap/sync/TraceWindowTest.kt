package io.github.vipemee.hopmap.sync

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** CR-I3: reading only the needed UTC days gives the same delta / day rebuild as reading the whole trace. Synthetic points. */
class TraceWindowTest {
    private val day = 86_400_000L
    private val t0 = 1_797_000_000_000L // 2026-12-11 UTC, some time in the day

    private fun iso(ms: Long) = java.time.Instant.ofEpochMilli(ms).toString()
    private fun utcDay(ms: Long) = ms / day

    private fun point(ms: Long) = JSONObject()
        .put("type", "Feature")
        .put("geometry", JSONObject().put("type", "Point").put("coordinates", JSONArray().put(1.0).put(2.0)))
        .put("properties", JSONObject().put("timestamp", iso(ms)).put("accuracy_m", 8.0))

    private val trace: JSONArray = JSONArray().also { a -> for (d in 0..29) for (h in listOf(1, 9, 17)) a.put(point(t0 - (29 - d) * day + h * 3_600_000L)) }

    /** What the database does: the rows whose UTC day lies in the window. */
    private fun read(window: LongArray?): JSONArray {
        if (window == null) return trace
        val out = JSONArray()
        for (i in 0 until trace.length()) {
            val ms = java.time.Instant.parse(trace.getJSONObject(i).getJSONObject("properties").getString("timestamp")).toEpochMilli()
            if (utcDay(ms) in utcDay(window[0])..utcDay(window[1])) out.put(trace.get(i))
        }
        return out
    }

    @Test fun `delta from the window equals delta from the whole 30-day trace`() {
        val after = iso(t0 - 2 * day + 10 * 3_600_000L) // 2 days ago
        val now = t0 + 2 * 3_600_000L
        val full = UploadEnvelope.filtered(trace, null, 100.0, after)
        val win = TraceWindow.afterIso(after, now)
        val part = UploadEnvelope.filtered(read(win), null, 100.0, after)
        assertEquals(full.toString(), part.toString())
        assertEquals(true, read(win).length() < trace.length() / 5) // a few days, not 30
    }

    @Test fun `a delta after the newest point reads only the last days`() {
        val newest = trace.getJSONObject(trace.length() - 1).getJSONObject("properties").getString("timestamp")
        val newestMs = java.time.Instant.parse(newest).toEpochMilli()
        assertEquals(0, UploadEnvelope.filtered(read(TraceWindow.afterIso(newest, newestMs + 1000)), null, 100.0, newest).length())
        assertEquals(true, read(TraceWindow.afterIso(newest, newestMs + 1000)).length() <= 6)
    }

    @Test fun `an unparseable bound reads everything`() {
        assertNull(TraceWindow.afterIso("not a time", t0))
        assertNull(TraceWindow.ofDay("nope"))
        assertEquals(trace.length(), read(null).length())
    }

    @Test fun `one day window contains exactly the points of that day`() {
        val d = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date(t0 - 5 * day))
        val w = TraceWindow.ofDay(d)!!
        assertEquals(3, read(w).length())
    }
}
