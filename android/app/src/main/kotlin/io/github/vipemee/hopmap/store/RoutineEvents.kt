package io.github.vipemee.hopmap.store

import org.json.JSONObject
import java.time.Instant

/**
 * OC7 (pure, unit-tested): some events come by the hundred each day (a motion trigger, an alarm) and pushed the rare ones out of the capped
 * list. Those of one kind that follow each other within a time are ONE line: when it began (`ts`), how many (`count`), the newest (`last`)
 * and its detail. Every other event keeps a line of its own.
 */
object RoutineEvents {
    val TYPES = setOf("significant_motion", "alarm_wake")

    /** How many of the newest lines are looked at: an older line is left alone. */
    const val LOOK_BACK = 60

    /** The line [old] with one more event, or null when it cannot take it. */
    fun merged(old: JSONObject, type: String, tsIso: String, detail: String, windowMs: Long): JSONObject? {
        if (windowMs <= 0L || old.optString("type") != type) return null
        val began = runCatching { Instant.parse(old.getString("ts")).toEpochMilli() }.getOrNull() ?: return null
        if (Instant.parse(tsIso).toEpochMilli() - began !in 0L until windowMs) return null
        return JSONObject(old.toString()).put("count", old.optInt("count", 1) + 1).put("last", tsIso).put("detail", detail)
    }
}
