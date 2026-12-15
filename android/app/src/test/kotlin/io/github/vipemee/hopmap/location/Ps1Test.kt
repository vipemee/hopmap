package io.github.vipemee.hopmap.location

import io.github.vipemee.hopmap.trace.TraceExport
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** PS1: the optional point property `src` (own_fresh, own_continuous, borrowed); old data reads as unknown. Invented points. */
class Ps1Test {

    private fun feature(props: JSONObject) = JSONObject().put("type", "Feature")
        .put("geometry", JSONObject().put("type", "Point").put("coordinates", org.json.JSONArray().put(-30.0).put(10.0)))
        .put("properties", props)

    @Test
    fun `the three values are written, anything else is not`() {
        for (v in listOf("own_fresh", "own_continuous", "borrowed")) {
            val p = JSONObject()
            PointSource.write(p, v)
            assertEquals(v, p.getString("src"))
        }
        for (v in listOf(null, "", "gps", "OWN_FRESH", "unknown")) {
            val p = JSONObject()
            PointSource.write(p, v)
            assertFalse("no src for $v", p.has("src"))
        }
    }

    @Test
    fun `old data without src reads as unknown`() {
        assertEquals("unknown", PointSource.read(JSONObject().put("provider", "gps")))
        assertEquals("unknown", PointSource.read(null))
        assertEquals("borrowed", PointSource.read(JSONObject().put("src", "borrowed")))
        assertEquals("future_value", PointSource.read(JSONObject().put("src", "future_value")))
    }

    @Test
    fun `the diagnostic export keeps src untouched`() {
        val f = feature(JSONObject().put("timestamp", "2026-12-15T10:00:00Z").put("accuracy_m", 4.123).put("provider", "gps").put("src", "own_continuous"))
        val c = TraceExport.compact(f)
        assertEquals("own_continuous", c.getJSONObject("properties").getString("src"))
        val thin = TraceExport.thinFiltered(listOf(f), 5.0, 600_000L)
        assertEquals(1, thin.size)
        assertEquals("own_continuous", thin[0].getJSONObject("properties").getString("src"))
    }

    @Test
    fun `an old point is exported without src, not with a made-up value`() {
        val f = feature(JSONObject().put("timestamp", "2026-12-14T10:00:00Z").put("provider", "network"))
        assertFalse(TraceExport.compact(f).getJSONObject("properties").has("src"))
    }

    @Test
    fun `the extras key is stable (written by LocationProvider, read by buildGeoJson)`() {
        assertEquals("hopmap_src", PointSource.EXTRA)
        assertTrue(PointSource.valid("own_fresh") && !PointSource.valid("own"))
    }
}
