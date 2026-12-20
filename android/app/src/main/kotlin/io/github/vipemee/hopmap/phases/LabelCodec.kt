package io.github.vipemee.hopmap.phases

import org.json.JSONArray
import org.json.JSONObject

/**
 * PH-2: the label group inside `properties` of the features of ONE file (docs/PHASES.md sections 1, 1.1, 4): writer
 * with the per-file carry-forward and a reference reader (what the viewer does before it merges files). Pure.
 */
object LabelCodec {
    const val K_ACTIVITY = "activity"
    const val K_PHASE_ID = "phase_id"
    const val K_CONF = "activity_conf"
    const val K_REFINED = "refined"
    private val KEYS = listOf(K_ACTIVITY, K_PHASE_ID, K_CONF, K_REFINED)

    private fun isEvent(f: JSONObject) = f.isNull("geometry")

    /**
     * Writes the labels into [features] (mutated in place), in array order. Event features (null geometry) are skipped and do
     * not break the chain. A feature equal to the previous one writes nothing; the first feature of the file equal to
     * [Label.NONE] writes nothing; any change writes ALL four keys (`activity_conf` only when known).
     */
    fun stamp(features: JSONArray, labelAt: (JSONObject) -> Label?) {
        var prev = Label.NONE
        for (i in 0 until features.length()) {
            val f = features.optJSONObject(i) ?: continue
            if (isEvent(f)) continue
            val props = f.optJSONObject("properties") ?: JSONObject().also { f.put("properties", it) }
            for (k in KEYS) props.remove(k)
            val l = labelAt(f) ?: Label.NONE
            if (l == prev) continue
            props.put(K_ACTIVITY, l.activity).put(K_PHASE_ID, l.phaseId)
            if (l.conf != null) props.put(K_CONF, l.conf)
            props.put(K_REFINED, l.refined)
            prev = l
        }
    }

    /** One label per feature of the file (null for an event), carry-forward resolved: the reader side of [stamp]. */
    fun resolve(features: JSONArray): List<Label?> {
        val out = ArrayList<Label?>(features.length())
        var prev = Label.NONE
        for (i in 0 until features.length()) {
            val f = features.optJSONObject(i)
            if (f == null || isEvent(f)) { out += null; continue }
            val p = f.optJSONObject("properties")
            if (p != null && KEYS.any { p.has(it) }) {
                prev = Label(
                    Phases.clean(p.optString(K_ACTIVITY, Phases.UNKNOWN)), p.optLong(K_PHASE_ID, 0L),
                    if (p.has(K_CONF)) p.optInt(K_CONF) else null, p.optBoolean(K_REFINED, false),
                )
            }
            out += prev
        }
        return out
    }

    /** File-level fields of an envelope (base or delta) or a month file (section 4). [completeUntilTs] 0 = not written. */
    fun putFileFields(env: JSONObject, completeUntilTs: Long, tzOffsetMin: Int?): JSONObject {
        env.put("phases_version", Phases.PHASES_VERSION).put("refine_version", Phases.REFINE_VERSION)
        if (completeUntilTs > 0L) env.put("phases_complete_until_ts", completeUntilTs)
        if (tzOffsetMin != null) env.put("tz_offset_min", tzOffsetMin)
        return env
    }

    /** A phase record of section 3 (no coordinates). */
    fun phaseJson(ph: PhaseRec): JSONObject {
        val o = JSONObject().put("phase_id", ph.phaseId).put("start_ts", ph.start).put("end_ts", ph.end).put(K_ACTIVITY, ph.activity)
        if (ph.conf != null) o.put(K_CONF, ph.conf)
        if (ph.refined) o.put(K_REFINED, true)
        if (ph.userActivity != null) o.put("refined_by", "user").put("user_activity", ph.userActivity)
        if (ph.distanceM != null) o.put("distance_m", ph.distanceM)
        if (ph.movingMs != null) o.put("moving_ms", ph.movingMs)
        if (ph.pointCount > 0) o.put("point_count", ph.pointCount)
        return o
    }
}
