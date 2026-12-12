package io.github.vipemee.hopmap.days

import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.time.ZoneId

/**
 * D6-4: LOCAL replay of an owner's export (backup JSON) through the segmentation and the guess. It does nothing unless
 * the environment variable HOPMAP_REPLAY_FILE names a file (so on every other machine and in CI it is skipped), and it
 * writes COUNTS ONLY (no coordinate, no time, no place) to the file named by HOPMAP_REPLAY_OUT.
 */
class ReplayLocalTest {

    @Test
    fun `replay counts only`() {
        val path = System.getenv("HOPMAP_REPLAY_FILE")
        val out = System.getenv("HOPMAP_REPLAY_OUT")
        assumeTrue(path != null && out != null && File(path).exists())
        val root = JSONObject(File(path!!).readText(Charsets.UTF_8))
        val arr = root.getJSONArray("traceFiltered")
        val fixes = ArrayList<Fix>()
        for (i in 0 until arr.length()) FixParser.parse(arr.getJSONObject(i).toString())?.let { fixes.add(it) }
        fixes.sortBy { it.t }
        val p = DayParams()
        val zone = ZoneId.systemDefault()
        val days = DayBuilder.build(fixes, p, zone, PlaceTable(emptyList(), p.stayRadiusM), System.currentTimeMillis(), emptyMap(), emptyMap())
        val trips = days.values.flatMap { it.trips }.filter { !it.gapOnly }
        val sb = StringBuilder()
        sb.appendLine("points=${fixes.size} days=${days.size} trips=${trips.size} gapOnly=${days.values.sumOf { d -> d.trips.count { it.gapOnly } }}")
        sb.appendLine("withSteps=${fixes.count { it.steps != null }} withMovementLabel=${fixes.count { it.movement != null }}")
        sb.appendLine("by mode: " + trips.groupingBy { it.modeGuess }.eachCount().toSortedMap())
        sb.appendLine("partial (has a gap)=${trips.count { it.partial }}")
        sb.appendLine("confidence >= 0.7: ${trips.count { it.confidence!! >= 0.7 }}, 0.5 to 0.7: ${trips.count { it.confidence!! >= 0.5 && it.confidence!! < 0.7 }}, < 0.5: ${trips.count { it.confidence!! < 0.5 }}")
        for (m in trips.map { it.modeGuess }.toSortedSet()) {
            val t = trips.filter { it.modeGuess == m }
            sb.appendLine("  $m: n=${t.size} medianOfTypicalKmh=${t.map { it.p50Kmh }.sorted()[t.size / 2]} lowConfidence(<0.6)=${t.count { it.confidence!! < 0.6 }} shorterThan2min=${t.count { it.movingS < 120 }}")
        }
        // The old (D1) rule said only walk or vehicle by the stored state: how many trips change class
        val old = trips.count { (it.vehicleShare ?: 0.0) >= 0.5 }
        sb.appendLine("trips whose stored state was vehicle=$old, walking=${trips.size - old}")
        if (System.getenv("HOPMAP_REPLAY_DETAIL") != null) {
            for (t in trips) sb.appendLine("  trip: ${t.modeGuess} conf=${t.confidence} share=${t.vehicleShare} p5=${t.p5Kmh} p50=${t.p50Kmh} p95=${t.p95Kmh} moving=${t.movingS}s dist=${t.distanceM}m")
        }
        File(out!!).writeText(sb.toString())
    }
}
