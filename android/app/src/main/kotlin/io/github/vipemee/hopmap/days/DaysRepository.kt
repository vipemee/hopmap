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

    /** D6-5: the silence allowed between two trips that are shown as one (the stay minimum setting: a shorter stop is a pause). */
    fun mergeTolMs(context: Context): Long = SecureStore.loadDayParams(context).stayMinS * 1000

    /** Stored summaries, newest first, without the empty markers; consecutive trips of the same activity merged (D6-5). */
    fun loadSummaries(store: TraceStore, tolMs: Long = DayParams().stayMinS * 1000): List<DaySummary> =
        store.loadDays().mapNotNull { sd -> runCatching { DaySummary.fromJson(JSONObject(sd.json))?.merged(tolMs) }.getOrNull() }
            .filter { !it.empty }.sortedByDescending { it.date }

    fun loadDay(store: TraceStore, date: String, tolMs: Long = DayParams().stayMinS * 1000): DaySummary? =
        store.loadDays().firstOrNull { LocalDate.ofEpochDay(it.day).toString() == date }
            ?.let { runCatching { DaySummary.fromJson(JSONObject(it.json))?.merged(tolMs) }.getOrNull() }

    fun placeNames(store: TraceStore): Map<Int, String> =
        store.loadPlaces().mapNotNull { p -> runCatching { JSONObject(p.json).optString("name", "").takeIf { it.isNotEmpty() }?.let { p.id to it } }.getOrNull() }.toMap()

    /** Latitude and longitude of a place, or null. */
    fun placeCentre(store: TraceStore, id: Int): DoubleArray? = store.loadPlaces().firstOrNull { it.id == id }?.let { p ->
        runCatching { JSONObject(p.json).let { doubleArrayOf(it.getDouble("lat"), it.getDouble("lon")) } }.getOrNull()
    }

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
    fun setTripMode(context: Context, store: TraceStore, date: String, tripId: Long, mode: String?): DaySummary? {
        val stored = store.loadDays().firstOrNull { LocalDate.ofEpochDay(it.day).toString() == date } ?: return null
        val day = runCatching { DaySummary.fromJson(JSONObject(stored.json)) }.getOrNull() ?: return null
        val tol = mergeTolMs(context)
        // D6-5: [tripId] is the id of the trip as displayed: a merged trip has the id of its first part, the change goes to every part.
        val shown = TripMerge.merge(day.trips, day.stays, tol).firstOrNull { it.id == tripId || tripId in it.partIds } ?: return null
        val n = DayBuilder.withTripMode(day, tripId, mode, tol)
        store.saveDays(listOf(TraceStore.StoredDay(LocalDate.parse(n.date).toEpochDay(), n.rev, n.final, n.toJson().toString())), emptyList())
        // B2-4: a drive the owner says was no drive leaves no parked car behind (detection will not bring it back: parkingLastAt stays).
        try {
            val ps = SecureStore.parkingStore(context)
            val recs = ps.loadParking().mapNotNull { ParkingRecord.fromJson(it) }
            // Each stored part is judged on its own, as before the merge existed.
            val drop = (shown.partIds.ifEmpty { listOf(shown.id) }).mapNotNull { pid -> day.trips.firstOrNull { it.id == pid } }
                .flatMap { trip -> ParkingRule.recordsToDropForCorrection(recs, trip.start, trip.end, mode) }.distinct()
            if (drop.isNotEmpty()) { drop.forEach { ps.deleteParking(it) }; LogFile.log(TAG, "parking removed after a trip correction: ${drop.size}") }
        } catch (e: Exception) { LogFile.log(TAG, "parking cleanup failed: ${e.message}") }
        io.github.vipemee.hopmap.sync.DaysUploadRunner.markDirty(context)
        return n.merged(tol)
    }

    /** OF-C10: removes a place from a day ([removed] false = brings it back); returns the new view, or null when the day is not there. */
    fun setStayRemoved(context: Context, store: TraceStore, date: String, stayStart: Long, removed: Boolean): DaySummary? {
        val stored = store.loadDays().firstOrNull { LocalDate.ofEpochDay(it.day).toString() == date } ?: return null
        val day = runCatching { DaySummary.fromJson(JSONObject(stored.json)) }.getOrNull() ?: return null
        if (day.stays.none { it.start == stayStart }) return null
        val tol = mergeTolMs(context)
        val n = DayBuilder.withStayRemoved(day, stayStart, removed, tol)
        store.saveDays(listOf(TraceStore.StoredDay(LocalDate.parse(n.date).toEpochDay(), n.rev, n.final, n.toJson().toString())), emptyList())
        io.github.vipemee.hopmap.sync.DaysUploadRunner.markDirty(context)
        return n.merged(tol)
    }

    /**
     * D6-1: recomputes the guess of every stored trip whose guess is older than the guess settings (or was made before D6),
     * from the evidence stored in the trip. Final days included: their segmentation and totals of distance and time do not
     * change, only the label (and so the per-mode lines). Returns the number of days written.
     */
    fun reguessAll(context: Context, store: TraceStore): Int {
        val g = SecureStore.loadGuessParams(context)
        val tol = mergeTolMs(context)
        val out = ArrayList<TraceStore.StoredDay>()
        for (sd in store.loadDays()) {
            val s = runCatching { DaySummary.fromJson(JSONObject(sd.json)) }.getOrNull() ?: continue
            val n = DayBuilder.reguessed(s, g, tol) ?: continue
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
            // An empty marker from before the still-day evidence (FX-C) is tried once more.
            if (s.final && !(s.empty && s.rev < DayBuilder.EMPTY_REV)) finalDates.add(s.date)
        }
        // Local dates that have trace points, filtered OR raw (a phone that sits still has only raw ones: the repeated
        // network fixes are rejected by F2 but prove the recording ran): from the UTC day index, no decryption.
        val withTrace = HashSet<String>()
        for (kind in intArrayOf(TraceStore.KIND_FILTERED, TraceStore.KIND_RAW)) for (u in store.distinctTraceDays(kind)) {
            val a = DayBuilder.localDayOf(u * DAY_MS, zone)
            val b = DayBuilder.localDayOf(u * DAY_MS + DAY_MS - 1, zone)
            for (d in a..b) withTrace.add(LocalDate.ofEpochDay(d).toString())
        }
        // Every day from the first one to today, so a still day without any point of its own (inside a stay) is built too.
        if (withTrace.isNotEmpty()) {
            val today = LocalDate.ofEpochDay(DayBuilder.localDayOf(nowMs, zone))
            var d = withTrace.minOf { LocalDate.parse(it) }
            while (!d.isAfter(today)) { withTrace.add(d.toString()); d = d.plusDays(1) }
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
        // The raw fixes the F2 rule rejected as "same place again" while stopped extend the stay (FX-C).
        val rawRows = store.loadTraceRowsBetween(TraceStore.KIND_RAW, from, to)
        val rawStill = ArrayList<Fix>()
        for (r in rawRows) if (r.contains("\"rejected\"")) FixParser.parse(r)?.let { if (it.t in from..to) rawStill.add(it) }
        rawStill.sortBy { it.t }
        val allFixes = StillEvidence.merge(VehicleWalks.apply(fixes, SecureStore.loadVehicleWalks(context)), rawStill, p.stayRadiusM)
        val places = PlaceTable(store.loadPlaces().map { sp -> placeOf(sp) }, p.stayRadiusM)
        val steps = HashMap<String, Long>()
        for ((d, n) in store.loadSteps()) if (n > 0) steps[LocalDate.ofEpochDay(d).toString()] = n
        val built = DayBuilder.build(allFixes, p, zone, places, nowMs, steps, existing, only = stale)
        val storedDays = built.values.map { s ->
            TraceStore.StoredDay(LocalDate.parse(s.date).toEpochDay(), s.rev, s.final, s.toJson().toString())
        }
        val storedPlaces = places.changed().map { pl -> TraceStore.StoredPlace(pl.id, pl.lastDay, placeJson(pl)) }
        store.saveDays(storedDays, storedPlaces)
        if (storedDays.isNotEmpty()) io.github.vipemee.hopmap.sync.DaysUploadRunner.markDirty(context)
        // Counts and times only, never content.
        LogFile.log(TAG, "days refreshed: stale=${stale.size} points=${fixes.size} still=${allFixes.size - fixes.size} written=${storedDays.size} load=${tLoad - t0} ms total=${System.currentTimeMillis() - t0} ms")
        return storedDays.size
    }

    private fun placeOf(sp: TraceStore.StoredPlace): Place {
        val o = JSONObject(sp.json)
        return Place(sp.id, o.optDouble("lat"), o.optDouble("lon"), o.optString("name", "").takeIf { it.isNotEmpty() }, sp.lastDay)
    }

    private fun placeJson(p: Place): String =
        JSONObject().put("lat", p.lat).put("lon", p.lon).also { if (p.name != null) it.put("name", p.name) }.toString()
}
