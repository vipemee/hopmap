package io.github.vipemee.hopmap.days

import android.content.Context
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.store.TraceStore
import io.github.vipemee.hopmap.util.LogFile
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId

/**
 * D1-2 and D4: the link between the encrypted store and the pure day model. Everything here runs off the main
 * thread (decryption and JSON), none of it touches the network.
 */
object DaysRepository {
    private const val TAG = "Days"
    private const val DAY_MS = 86_400_000L

    /** Stored summaries, newest first, without the empty markers. */
    fun loadSummaries(store: TraceStore): List<DaySummary> =
        store.loadDays().mapNotNull { sd -> runCatching { DaySummary.fromJson(JSONObject(sd.json)) }.getOrNull() }
            .filter { !it.empty }.sortedByDescending { it.date }

    fun loadDay(store: TraceStore, date: String): DaySummary? =
        store.loadDays().firstOrNull { LocalDate.ofEpochDay(it.day).toString() == date }
            ?.let { runCatching { DaySummary.fromJson(JSONObject(it.json)) }.getOrNull() }

    fun placeNames(store: TraceStore): Map<Int, String> =
        store.loadPlaces().mapNotNull { p -> runCatching { JSONObject(p.json).optString("name", "").takeIf { it.isNotEmpty() }?.let { p.id to it } }.getOrNull() }.toMap()

    fun renamePlace(store: TraceStore, id: Int, name: String) {
        val p = store.loadPlaces().firstOrNull { it.id == id } ?: return
        val o = JSONObject(p.json)
        if (name.isBlank()) o.remove("name") else o.put("name", name.trim())
        store.saveDays(emptyList(), listOf(TraceStore.StoredPlace(id, p.lastDay, o.toString())))
    }

    /**
     * D6-2: the owner's correction of one trip ([mode] null = back to the app's guess). The day is stored again with its
     * totals per mode recomputed; the original guess stays in the trip. Works on a final day too (it is not rebuilt, so
     * nothing can undo it), and on a day that is still rebuilt (the rebuild carries the correction over by the trip start).
     * Returns the new summary, or null if the day or the trip is not there.
     */
    fun setTripMode(store: TraceStore, date: String, tripId: Long, mode: String?): DaySummary? {
        val stored = store.loadDays().firstOrNull { LocalDate.ofEpochDay(it.day).toString() == date } ?: return null
        val day = runCatching { DaySummary.fromJson(JSONObject(stored.json)) }.getOrNull() ?: return null
        if (day.trips.none { it.id == tripId }) return null
        val n = DayBuilder.withTripMode(day, tripId, mode)
        store.saveDays(listOf(TraceStore.StoredDay(LocalDate.parse(n.date).toEpochDay(), n.rev, n.final, n.toJson().toString())), emptyList())
        return n
    }

    /**
     * D6-1: recomputes the guess of every stored trip whose guess is older than the guess settings (or was made before D6),
     * from the evidence stored in the trip. Final days included: their segmentation and totals of distance and time do not
     * change, only the label (and so the per-mode lines). Returns the number of days written.
     */
    fun reguessAll(context: Context, store: TraceStore): Int {
        val g = SecureStore.loadGuessParams(context)
        val out = ArrayList<TraceStore.StoredDay>()
        for (sd in store.loadDays()) {
            val s = runCatching { DaySummary.fromJson(JSONObject(sd.json)) }.getOrNull() ?: continue
            val n = DayBuilder.reguessed(s, g) ?: continue
            out.add(TraceStore.StoredDay(sd.day, n.rev, n.final, n.toJson().toString()))
        }
        if (out.isNotEmpty()) {
            store.saveDays(out, emptyList())
            LogFile.log(TAG, "guess refreshed for ${out.size} days")
        }
        return out.size
    }

    /**
     * Brings the stored summaries up to date: purges the days older than the recording period, then rebuilds the
     * days that have trace points and no FINAL summary (today, yesterday, and every day not summarised yet).
     * Returns the number of days written. [only] limits the build to those dates (tests).
     */
    fun refresh(context: Context, store: TraceStore, nowMs: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): Int {
        val t0 = System.currentTimeMillis()
        val retention = SecureStore.loadUserRetentionDays(context)
        if (retention > 0) store.purgeDaysBefore(nowMs - retention * DAY_MS)
        val p = SecureStore.loadDayParams(context)
        val existing = HashMap<String, DaySummary>()
        val finalDates = HashSet<String>()
        for (sd in store.loadDays()) {
            val s = runCatching { DaySummary.fromJson(JSONObject(sd.json)) }.getOrNull() ?: continue
            existing[s.date] = s
            if (s.final) finalDates.add(s.date)
        }
        // Local dates that have trace points: from the UTC day index, no decryption.
        val withTrace = HashSet<String>()
        for (u in store.distinctTraceDays(TraceStore.KIND_FILTERED)) {
            val a = DayBuilder.localDayOf(u * DAY_MS, zone)
            val b = DayBuilder.localDayOf(u * DAY_MS + DAY_MS - 1, zone)
            for (d in a..b) withTrace.add(LocalDate.ofEpochDay(d).toString())
        }
        val stale = withTrace.filter { it !in finalDates }.toSet()
        val reguessed = reguessAll(context, store) // old days and changed settings; days rebuilt below carry fresh guesses anyway
        if (stale.isEmpty()) return reguessed
        val first = stale.minOf { LocalDate.parse(it) }
        val last = stale.maxOf { LocalDate.parse(it) }
        // One day of margin on each side: an item that starts in a day may end in the next one.
        val from = DayBuilder.dayStartMs(first.minusDays(1), zone)
        val to = DayBuilder.dayStartMs(last.plusDays(2), zone) - 1
        val rows = store.loadTraceRowsBetween(TraceStore.KIND_FILTERED, from, to)
        val tLoad = System.currentTimeMillis()
        val fixes = ArrayList<Fix>(rows.size)
        for (r in rows) FixParser.parse(r)?.let { if (it.t in from..to) fixes.add(it) }
        fixes.sortBy { it.t }
        val places = PlaceTable(store.loadPlaces().map { sp -> placeOf(sp) }, p.stayRadiusM)
        val steps = HashMap<String, Long>()
        for ((d, n) in store.loadSteps()) if (n > 0) steps[LocalDate.ofEpochDay(d).toString()] = n
        val built = DayBuilder.build(fixes, p, zone, places, nowMs, steps, existing, only = stale)
        val storedDays = built.values.map { s ->
            TraceStore.StoredDay(LocalDate.parse(s.date).toEpochDay(), s.rev, s.final, s.toJson().toString())
        }
        val storedPlaces = places.changed().map { pl -> TraceStore.StoredPlace(pl.id, pl.lastDay, placeJson(pl)) }
        store.saveDays(storedDays, storedPlaces)
        // Counts and times only, never content.
        LogFile.log(TAG, "days refreshed: stale=${stale.size} points=${fixes.size} written=${storedDays.size} load=${tLoad - t0} ms total=${System.currentTimeMillis() - t0} ms")
        return storedDays.size
    }

    private fun placeOf(sp: TraceStore.StoredPlace): Place {
        val o = JSONObject(sp.json)
        return Place(sp.id, o.optDouble("lat"), o.optDouble("lon"), o.optString("name", "").takeIf { it.isNotEmpty() }, sp.lastDay)
    }

    private fun placeJson(p: Place): String =
        JSONObject().put("lat", p.lat).put("lon", p.lon).also { if (p.name != null) it.put("name", p.name) }.toString()
}
