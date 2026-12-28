package io.github.vipemee.hopmap.days

import org.json.JSONArray
import org.json.JSONObject

/**
 * D1: the day summary of docs/DAYS.md (section 3 and 4), phone side. Pure data and JSON: no Android class
 * besides org.json, so the whole model is unit-tested on the JVM. A summary holds NO coordinates.
 */
class Gap(val start: Long, val end: Long, val reason: String, val movement: String?) {
    val durationS: Long get() = (end - start) / 1000

    fun toJson(): JSONObject = JSONObject().put("start", start).put("end", end).put("reason", reason)
        .put("movement", movement ?: JSONObject.NULL)

    companion object {
        fun fromJson(o: JSONObject) = Gap(o.getLong("start"), o.getLong("end"), o.optString("reason", "unknown"),
            if (o.isNull("movement")) null else o.optString("movement"))
    }
}

/**
 * [cont] true: the stay began in an earlier day and only its part of THIS day is listed (a still day without any stay of its own).
 * [removed] true (OF-C10): the owner removed this place, so the two trips of the same activity around it are shown as one. Phone only:
 * the merged view, which is also what is uploaded, no longer holds the stay.
 */
class Stay(val start: Long, val end: Long, val place: Int, val gaps: List<Gap>, val cont: Boolean = false, val removed: Boolean = false) {
    fun toJson(): JSONObject = JSONObject().put("start", start).put("end", end).put("place", place)
        .put("gaps", JSONArray().also { a -> gaps.forEach { a.put(it.toJson()) } })
        .also { if (cont) it.put("cont", true) }
        .also { if (removed) it.put("removed", true) }

    fun withRemoved(r: Boolean) = Stay(start, end, place, gaps, cont, r)

    companion object {
        fun fromJson(o: JSONObject) = Stay(o.getLong("start"), o.getLong("end"), o.optInt("place", 0), gapsOf(o), o.optBoolean("cont", false), o.optBoolean("removed", false))
    }
}

class Trip(
    val id: Long,
    val start: Long,
    val end: Long,
    val modeGuess: String,
    val confidence: Double?,
    val modeUser: String?,
    val distanceM: Long,
    val movingS: Long,
    val meanKmh: Double,
    val p5Kmh: Double,
    val p50Kmh: Double,
    val p95Kmh: Double,
    val hist: List<Pair<Int, Long>>,
    val steps: Long?,
    val gaps: List<Gap>,
    /** D6: steps per second of moving time (null: no usable step data). Phone-side evidence kept so a guess can be recomputed. */
    val stepRate: Double? = null,
    /** D6: share (0..1) of the moving time whose stored movement state was "vehicle" (null: unknown). */
    val vehicleShare: Double? = null,
    /** D6: fingerprint of the guess settings the guess was made with (phone only, never uploaded). */
    val guessFp: Int? = null,
    /** D6-5: how many stored trips this one stands for (1 = a single trip; only written when above 1). */
    val parts: Int = 1,
    /** D6-5: ids of the stored trips merged into this one (empty for a single trip); phone only, never uploaded. */
    val partIds: List<Long> = emptyList(),
) {
    /** The effective mode (contract section 2): the owner's correction if any, else the guess. [modeUser] keeps the word that was stored. */
    val mode: String get() = ActivityStyle.canonical(modeUser ?: modeGuess)

    /** True when the trip has a gap: distance and duration are then "at least". */
    val partial: Boolean get() = gaps.isNotEmpty()

    /** Drift, not a trip: under 10 m in under a minute of moving time (the display says "about 2 m", the statistics skip it). */
    val isNoise: Boolean get() = !gapOnly && distanceM < 10 && movingS < 60

    /** A trip made only of a gap (the phone moved between two places while nothing was recorded). */
    val gapOnly: Boolean get() = movingS == 0L && distanceM == 0L && gaps.isNotEmpty()

    fun toJson(): JSONObject = JSONObject().put("id", id).put("start", start).put("end", end)
        .put("mode_guess", modeGuess)
        .put("confidence", confidence ?: JSONObject.NULL)
        .put("mode_user", modeUser ?: JSONObject.NULL)
        .put("distance_m", distanceM).put("moving_s", movingS)
        .put("mean_kmh", meanKmh).put("p5_kmh", p5Kmh).put("p50_kmh", p50Kmh).put("p95_kmh", p95Kmh)
        .put("hist", Hist.toJson(hist))
        .also { if (steps != null) it.put("steps", steps) }
        .also { if (stepRate != null) it.put("step_rate", stepRate) }
        .also { if (vehicleShare != null) it.put("vehicle_share", vehicleShare) }
        .also { if (guessFp != null) it.put("guess_fp", guessFp) }
        .also { if (parts > 1) it.put("parts", parts) }
        .put("gaps", JSONArray().also { a -> gaps.forEach { a.put(it.toJson()) } })

    fun withModeUser(m: String?) = Trip(id, start, end, modeGuess, confidence, m, distanceM, movingS, meanKmh, p5Kmh, p50Kmh, p95Kmh, hist, steps, gaps, stepRate, vehicleShare, guessFp, parts, partIds)

    /** A new guess; the owner's correction and everything else stay. */
    fun withGuess(mode: String, conf: Double, fp: Int) = Trip(id, start, end, mode, conf, modeUser, distanceM, movingS, meanKmh, p5Kmh, p50Kmh, p95Kmh, hist, steps, gaps, stepRate, vehicleShare, fp, parts, partIds)

    companion object {
        fun fromJson(o: JSONObject) = Trip(
            id = o.getLong("id"), start = o.getLong("start"), end = o.getLong("end"),
            modeGuess = o.optString("mode_guess", "walk"),
            confidence = if (o.isNull("confidence")) null else o.optDouble("confidence"),
            modeUser = if (o.isNull("mode_user")) null else o.optString("mode_user"),
            distanceM = o.optLong("distance_m"), movingS = o.optLong("moving_s"),
            meanKmh = o.optDouble("mean_kmh", 0.0), p5Kmh = o.optDouble("p5_kmh", 0.0),
            p50Kmh = o.optDouble("p50_kmh", 0.0), p95Kmh = o.optDouble("p95_kmh", 0.0),
            hist = Hist.fromJson(o.optJSONArray("hist")),
            steps = if (o.has("steps") && !o.isNull("steps")) o.optLong("steps") else null,
            gaps = gapsOf(o),
            stepRate = if (o.has("step_rate") && !o.isNull("step_rate")) o.optDouble("step_rate") else null,
            vehicleShare = if (o.has("vehicle_share") && !o.isNull("vehicle_share")) o.optDouble("vehicle_share") else null,
            guessFp = if (o.has("guess_fp") && !o.isNull("guess_fp")) o.optInt("guess_fp") else null,
            parts = o.optInt("parts", 1).coerceAtLeast(1),
        )
    }
}

class ModeTotals(val s: Long, val m: Long, val trips: Int, val hist: List<Pair<Int, Long>>) {
    operator fun plus(o: ModeTotals): ModeTotals {
        val h = HashMap<Int, Long>()
        Hist.merge(h, hist); Hist.merge(h, o.hist)
        return ModeTotals(s + o.s, m + o.m, trips + o.trips, Hist.sorted(h))
    }
}

class Totals(val movingS: Long, val stillS: Long, val gapS: Long, val distanceM: Long)

class DaySummary(
    val date: String,
    val tzOffsetMin: Int,
    val rev: Int,
    val builtAt: Long,
    val final: Boolean,
    val atLeast: Boolean,
    val steps: Long?,
    val totals: Totals,
    val byMode: Map<String, ModeTotals>,
    val stays: List<Stay>,
    val trips: List<Trip>,
    /** True when the day has no stay and no trip (kept only so that it is not rebuilt at every opening). */
    val empty: Boolean = false,
    /** OF-C10: only in a merged view: the removed stays that a merged trip now covers (to offer them back). Never written. */
    val hiddenStays: List<Stay> = emptyList(),
) {
    fun toJson(): JSONObject {
        val bm = JSONObject()
        for ((k, v) in byMode) bm.put(k, JSONObject().put("s", v.s).put("m", v.m).put("trips", v.trips).put("hist", Hist.toJson(v.hist)))
        return JSONObject().put("v", 1).put("date", date).put("tz_offset_min", tzOffsetMin).put("rev", rev)
            .put("builtAt", builtAt).put("final", final).put("atLeast", atLeast)
            .put("steps", steps ?: JSONObject.NULL)
            .put("totals", JSONObject().put("moving_s", totals.movingS).put("still_s", totals.stillS).put("gap_s", totals.gapS).put("distance_m", totals.distanceM))
            .put("byMode", bm)
            .put("stays", JSONArray().also { a -> stays.forEach { a.put(it.toJson()) } })
            .put("trips", JSONArray().also { a -> trips.forEach { a.put(it.toJson()) } })
            .also { if (empty) it.put("empty", true) }
    }

    /** D6-5: the same day with consecutive trips of the same effective activity shown as one (the stored trips are untouched). */
    fun merged(tolMs: Long): DaySummary {
        val m = TripMerge.merge(trips, stays, tolMs)
        if (m.size == trips.size) return this
        // A removed place disappears only where the trips around it really became one; otherwise it is shown as before.
        val (hidden, shown) = stays.partition { s -> s.removed && m.any { it.parts > 1 && it.start < s.start && it.end > s.end } }
        return DaySummary(date, tzOffsetMin, rev, builtAt, final, atLeast, steps, totals, byMode, shown, m, empty, hidden)
    }

    fun withSteps(n: Long?) = DaySummary(date, tzOffsetMin, rev, builtAt, final, atLeast, n, totals, byMode, stays, trips, empty, hiddenStays)

    companion object {
        /** Null for an unknown version (a reader MUST ignore a day with v above 1). */
        fun fromJson(o: JSONObject): DaySummary? {
            if (o.optInt("v", 1) > 1) return null
            val t = o.optJSONObject("totals")
            val bmObj = o.optJSONObject("byMode")
            val bm = LinkedHashMap<String, ModeTotals>()
            if (bmObj != null) for (k in bmObj.keys()) {
                val m = bmObj.getJSONObject(k)
                val part = ModeTotals(m.optLong("s"), m.optLong("m"), m.optInt("trips"), Hist.fromJson(m.optJSONArray("hist")))
                bm.merge(ActivityStyle.canonical(k), part, ModeTotals::plus)
            }
            val stays = o.optJSONArray("stays")?.let { a -> (0 until a.length()).map { Stay.fromJson(a.getJSONObject(it)) } } ?: emptyList()
            val trips = o.optJSONArray("trips")?.let { a -> (0 until a.length()).map { Trip.fromJson(a.getJSONObject(it)) } } ?: emptyList()
            return DaySummary(
                date = o.getString("date"), tzOffsetMin = o.optInt("tz_offset_min"), rev = o.optInt("rev"),
                builtAt = o.optLong("builtAt"), final = o.optBoolean("final"), atLeast = o.optBoolean("atLeast"),
                steps = if (o.has("steps") && !o.isNull("steps")) o.optLong("steps") else null,
                totals = Totals(t?.optLong("moving_s") ?: 0, t?.optLong("still_s") ?: 0, t?.optLong("gap_s") ?: 0, t?.optLong("distance_m") ?: 0),
                byMode = bm, stays = stays, trips = trips, empty = o.optBoolean("empty"),
            )
        }
    }
}

private fun gapsOf(o: JSONObject): List<Gap> =
    o.optJSONArray("gaps")?.let { a -> (0 until a.length()).map { Gap.fromJson(a.getJSONObject(it)) } } ?: emptyList()

/** Speed histogram and percentiles of docs/DAYS.md section 6.1: 1 km/h bins, bin 150 = 150 km/h and up. */
object Hist {
    const val TOP_BIN = 150

    /** Adds [seconds] at [kmh] (one sample). */
    fun add(h: MutableMap<Int, Long>, kmh: Double, seconds: Long) {
        if (seconds <= 0 || kmh.isNaN()) return
        val bin = Math.min(TOP_BIN, Math.max(0, Math.floor(kmh).toInt()))
        h[bin] = (h[bin] ?: 0L) + seconds
    }

    fun merge(into: MutableMap<Int, Long>, other: List<Pair<Int, Long>>) {
        for ((b, s) in other) into[b] = (into[b] ?: 0L) + s
    }

    fun sorted(h: Map<Int, Long>): List<Pair<Int, Long>> = h.entries.sortedBy { it.key }.map { it.key to it.value }

    /** Percentile [p] (0..1) in km/h, linear inside the bin; 0.0 for an empty histogram. */
    fun percentile(h: List<Pair<Int, Long>>, p: Double): Double {
        val total = h.sumOf { it.second }
        if (total <= 0) return 0.0
        val target = p * total
        var cum = 0.0
        for ((bin, s) in h.sortedBy { it.first }) {
            if (cum + s >= target) return bin + (target - cum) / s
            cum += s
        }
        return h.maxOf { it.first }.toDouble()
    }

    fun toJson(h: List<Pair<Int, Long>>): JSONArray = JSONArray().also { a -> h.forEach { a.put(JSONArray().put(it.first).put(it.second)) } }

    fun fromJson(a: JSONArray?): List<Pair<Int, Long>> =
        if (a == null) emptyList() else (0 until a.length()).map { val e = a.getJSONArray(it); e.getInt(0) to e.getLong(1) }
}
