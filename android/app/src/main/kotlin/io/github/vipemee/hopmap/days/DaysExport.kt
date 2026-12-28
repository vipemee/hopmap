package io.github.vipemee.hopmap.days

import org.json.JSONArray
import org.json.JSONObject

/**
 * B2-6: the trips of the stored days as the diagnostic export shows them: dates, times, the guessed and the corrected mode,
 * distance, durations, speed percentiles, steps. NO coordinates and no places (only what the owner already sees in the day list),
 * so a wrong guess can be read next to the raw trace without opening the app.
 */
object DaysExport {
    fun summary(days: List<DaySummary>): JSONArray = JSONArray().also { out ->
        for (d in days.sortedBy { it.date }) {
            out.put(JSONObject().put("date", d.date).put("final", d.final).put("steps", d.steps ?: JSONObject.NULL)
                .put("trips", JSONArray().also { a ->
                    for (t in d.trips) a.put(JSONObject()
                        .put("start", java.time.Instant.ofEpochMilli(t.start).toString())
                        .put("end", java.time.Instant.ofEpochMilli(t.end).toString())
                        .put("mode_guess", t.modeGuess)
                        .put("confidence", t.confidence ?: JSONObject.NULL)
                        .put("mode_user", t.modeUser?.let { ActivityStyle.canonical(it) } ?: JSONObject.NULL)
                        .put("distance_m", t.distanceM).put("moving_s", t.movingS)
                        .put("p50_kmh", t.p50Kmh).put("p95_kmh", t.p95Kmh)
                        .put("steps", t.steps ?: JSONObject.NULL)
                        .put("vehicle_share", t.vehicleShare ?: JSONObject.NULL))
                }))
        }
    }
}