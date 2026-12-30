package io.github.vipemee.hopmap.location

import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.time.Instant

/**
 * GW2, LOCAL ONLY: skipped unless HOPMAP_REPLAY_BETA points to one or more app exports, separated by ";" (private data, never committed).
 * Runs the raw trace through [NonGpsRide] as the recording service does. Prints COUNTS and TIMES (UTC) only: never a coordinate.
 * Approximation: only the fixes of the cycles are fed (not those of the continuous GPS, which are GPS fixes and end a series).
 */
class GpsWaitReplayLocalTest {
    @Test fun `drives without GPS found in the exports`() {
        val paths = System.getenv("HOPMAP_REPLAY_BETA").orEmpty().split(";").filter { it.isNotEmpty() && File(it).isFile }
        assumeTrue(paths.isNotEmpty())
        val p = NonGpsRide.Params(minLegs = 2, maxAccM = 20f, minSpeedMps = 4f, maxSpeedMps = 40f, maxGapMs = 240_000L)
        for (path in paths) {
            val a = JSONObject(File(path).readText()).getJSONArray("traceRaw")
            var st = NonGpsRide.State()
            var on = false
            var checks = 0
            var nonGps = 0
            val out = ArrayList<String>()
            val rows = (0 until a.length()).map { a.getJSONObject(it) }.filter { !it.isNull("geometry") && !it.getJSONObject("properties").optBoolean("provisional", false) }
                .sortedBy { it.getJSONObject("properties").getString("timestamp") }
            for (o in rows) {
                val q = o.getJSONObject("properties")
                val c = o.getJSONObject("geometry").getJSONArray("coordinates")
                checks++
                val fix = if (q.optString("provider") == "gps" || !q.has("speed_mps") || q.isNull("accuracy_m")) null else {
                    nonGps++
                    NonGpsRide.Fix(c.getDouble(1), c.getDouble(0), Instant.parse(q.getString("timestamp")).toEpochMilli(), q.getDouble("accuracy_m").toFloat(), q.getDouble("speed_mps").toFloat())
                }
                st = NonGpsRide.advance(st, fix, p)
                if (st.active(p) != on) { on = !on; out += (if (on) "on " else "off ") + q.getString("timestamp").take(19) }
            }
            println("GW2 ${File(path).name}: $checks fixes, $nonGps non-GPS with a speed; $out")
        }
    }
}
