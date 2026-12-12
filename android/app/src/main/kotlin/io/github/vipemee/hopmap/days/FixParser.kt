package io.github.vipemee.hopmap.days

import java.time.Instant

/**
 * Reads the few properties the days need straight from the stored JSON TEXT of a trace feature (no org.json
 * object per feature: the same reason as TraceFields, about 0.3 ms per feature on a phone).
 * Tolerates spaces after the colon (indented JSON). Returns null for events (null geometry) and unreadable text.
 */
object FixParser {

    fun parse(json: String): Fix? {
        if (json.contains("\"geometry\":null") || json.contains("\"geometry\": null")) return null
        val ts = string(json, "timestamp") ?: return null
        val t = parseTime(ts) ?: return null
        val ci = json.indexOf("\"coordinates\"")
        if (ci < 0) return null
        val open = json.indexOf('[', ci)
        val close = json.indexOf(']', open)
        if (open < 0 || close < 0) return null
        val parts = json.substring(open + 1, close).split(',')
        if (parts.size < 2) return null
        val lon = parts[0].trim().toDoubleOrNull() ?: return null
        val lat = parts[1].trim().toDoubleOrNull() ?: return null
        val ele = parts.getOrNull(2)?.trim()?.toDoubleOrNull()
        val acc = number(json, "accuracy_m") ?: 50.0
        return Fix(t, lat, lon, acc, ele, string(json, "movement"), string(json, "gap_reason"), string(json, "gap_movement"),
            number(json, "steps")?.takeIf { it >= 0 }?.toLong(), string(json, "rejected"))
    }

    fun parseTime(ts: String): Long? = try { Instant.parse(ts).toEpochMilli() } catch (e: Exception) { null }

    /** Start of the value of `"key"`: after the colon and any spaces; -1 when absent. */
    private fun valueStart(json: String, key: String): Int {
        val k = "\"$key\""
        var from = 0
        while (true) {
            val i = json.indexOf(k, from)
            if (i < 0) return -1
            var j = i + k.length
            while (j < json.length && json[j] == ' ') j++
            if (j < json.length && json[j] == ':') {
                j++
                while (j < json.length && json[j] == ' ') j++
                return j
            }
            from = i + k.length
        }
    }

    private fun string(json: String, key: String): String? {
        val s = valueStart(json, key)
        if (s < 0 || s >= json.length || json[s] != '"') return null
        val e = json.indexOf('"', s + 1)
        return if (e < 0) null else json.substring(s + 1, e)
    }

    private fun number(json: String, key: String): Double? {
        val s = valueStart(json, key)
        if (s < 0) return null
        var e = s
        while (e < json.length && json[e] != ',' && json[e] != '}' && json[e] != ' ' && json[e] != '\n') e++
        return json.substring(s, e).toDoubleOrNull()?.takeIf { !it.isNaN() }
    }
}
