package io.github.vipemee.hopmap.phases

import io.github.vipemee.hopmap.days.DayParams
import io.github.vipemee.hopmap.days.Fix
import io.github.vipemee.hopmap.days.FixParser
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * PH-5: LOCAL replay of an owner's export (backup JSON) through the labeller and the codec, to MEASURE the size of the labels
 * before the format is frozen. It does nothing unless HOPMAP_REPLAY_FILE names a file (so it is skipped everywhere else), and it
 * writes COUNTS ONLY (no coordinate, no time, no place) to the file named by HOPMAP_REPLAY_OUT.
 */
class PhasesReplayLocalTest {

    @Test
    fun `label size counts only`() {
        val path = System.getenv("HOPMAP_REPLAY_FILE")
        val out = System.getenv("HOPMAP_REPLAY_OUT")
        assumeTrue(path != null && out != null && File(path).exists())
        val root = JSONObject(File(path!!).readText(Charsets.UTF_8))
        val src = root.getJSONArray("traceFiltered")
        val feats = ArrayList<JSONObject>()
        val fixes = ArrayList<Fix>()
        for (i in 0 until src.length()) {
            val f = src.getJSONObject(i)
            FixParser.parse(f.toString())?.let { fixes += it; feats += f }
        }
        val order = fixes.indices.sortedBy { fixes[it].t }
        val sortedFixes = order.map { fixes[it] }
        val sortedFeats = JSONArray().also { a -> order.forEach { a.put(JSONObject(feats[it].toString())) } }
        val plainBytes = sortedFeats.toString().toByteArray(Charsets.UTF_8).size
        val r = PhaseLabeler.label(sortedFixes, DayParams())
        val byTs = HashMap<String, Label>()
        for (i in sortedFixes.indices) byTs[sortedFeats.getJSONObject(i).getJSONObject("properties").getString("timestamp")] = r.labels[i]
        LabelCodec.stamp(sortedFeats) { f -> byTs[f.getJSONObject("properties").getString("timestamp")] }
        val stampedBytes = sortedFeats.toString().toByteArray(Charsets.UTF_8).size
        val groups = (0 until sortedFeats.length()).count { sortedFeats.getJSONObject(it).getJSONObject("properties").has("activity") }
        val resolved = LabelCodec.resolve(sortedFeats)
        val roundTrip = resolved.indices.all { resolved[it] == r.labels[it] }
        val sb = StringBuilder()
        sb.appendLine("points=${sortedFixes.size} phases=${r.phases.size} groupsWritten=$groups roundTrip=$roundTrip")
        sb.appendLine("plainBytes=$plainBytes stampedBytes=$stampedBytes extraBytes=${stampedBytes - plainBytes} extraBytesPerPoint=${"%.2f".format((stampedBytes - plainBytes).toDouble() / maxOf(1, sortedFixes.size))} extraPercent=${"%.2f".format(100.0 * (stampedBytes - plainBytes) / maxOf(1, plainBytes))}")
        sb.appendLine("phases by activity: " + r.phases.groupingBy { it.activity }.eachCount().toSortedMap())
        sb.appendLine("points by activity: " + r.labels.groupingBy { it.activity }.eachCount().toSortedMap())
        sb.appendLine("points in no phase=${r.labels.count { it.phaseId == 0L }} refined points=${r.labels.count { it.refined }}")
        File(out!!).writeText(sb.toString())
    }
}
