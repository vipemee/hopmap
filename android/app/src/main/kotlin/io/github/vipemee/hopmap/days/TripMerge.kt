package io.github.vipemee.hopmap.days

/**
 * D6-5: merged view of consecutive trips of the same EFFECTIVE activity (docs/DAYS.md section 12 item 20).
 *
 * Pure and non-destructive: the stored trips are never changed, the merge is recomputed from them every time, so
 * changing a correction back splits the trips again. Two consecutive trips are joined when
 *  (a) they have the same effective activity (the owner's correction if any, else the guess),
 *  (b) no stay lies between them, no flagged gap lies at the junction (a gap-only trip is never merged; OF-A3: a check that
 *      merely ran late, [io.github.vipemee.hopmap.location.GapReason.SOFT], within [tolMs] is no reason to split), and the
 *      silence between the end of the first and the start of the second is within [tolMs] (the stay minimum setting),
 *      A stay the owner removed (OF-C10) does not count as a stay, nor its time as a silence,
 *  (c) they are in the same day summary (a trip is never merged across midnight: the caller merges one day at a time).
 * A run of trips is merged as a whole, so correcting the middle trip joins all three (cascade).
 */
object TripMerge {

    fun merge(trips: List<Trip>, stays: List<Stay>, tolMs: Long): List<Trip> {
        if (trips.size < 2) return trips
        val sorted = trips.sortedBy { it.start }
        val groups = ArrayList<MutableList<Trip>>()
        for (t in sorted) {
            val g = groups.lastOrNull()
            if (g != null && canJoin(g.last(), t, stays, tolMs)) g.add(t) else groups.add(arrayListOf(t))
        }
        return groups.map { if (it.size == 1) it[0] else combine(it) }
    }

    fun canJoin(a: Trip, b: Trip, stays: List<Stay>, tolMs: Long): Boolean {
        if (a.gapOnly || b.gapOnly) return false
        if (a.mode != b.mode) return false
        if (b.start < a.end) return false
        val between = stays.filter { it.start < b.start && it.end > a.end }
        if (between.any { !it.removed }) return false
        val removedMs = between.sumOf { minOf(it.end, b.start) - maxOf(it.start, a.end) }
        if (b.start - a.end - removedMs > tolMs) return false
        if (a.gaps.any { it.end >= a.end && splits(it, tolMs) } || b.gaps.any { it.start <= b.start && splits(it, tolMs) }) return false
        return true
    }

    private fun splits(g: Gap, tolMs: Long): Boolean =
        g.reason !in io.github.vipemee.hopmap.location.GapReason.SOFT || g.end - g.start > tolMs

    /** OF-C10: true when [stay] lies between two trips of the same activity, so removing it makes them one. [d] is the view on screen. */
    fun removable(d: DaySummary, stay: Stay, tolMs: Long): Boolean {
        val real = d.trips.filter { !it.gapOnly }.sortedBy { it.start }
        val a = real.lastOrNull { it.start < stay.start } ?: return false
        val b = real.firstOrNull { it.start > stay.start } ?: return false
        return canJoin(a, b, d.stays.map { if (it.start == stay.start) it.withRemoved(true) else it }, tolMs)
    }

    /** One trip standing for [parts] (time order, at least two): sums, merged histogram, union of the gaps. */
    fun combine(parts: List<Trip>): Trip {
        val mode = parts[0].mode
        val hist = HashMap<Int, Long>()
        for (p in parts) Hist.merge(hist, p.hist)
        val h = Hist.sorted(hist)
        val dist = parts.sumOf { it.distanceM }
        val moving = parts.sumOf { it.movingS }
        fun r1(v: Double) = Math.round(v * 10) / 10.0
        val mean = if (moving > 0) dist.toDouble() / moving * 3.6 else 0.0
        val anyUser = parts.any { it.modeUser != null }
        val longest = parts.maxByOrNull { it.movingS }!!
        val gaps = parts.flatMap { it.gaps }.distinctBy { it.start to it.end }.sortedBy { it.start }
        fun weighted(sel: (Trip) -> Double?): Double? {
            val w = parts.filter { sel(it) != null }
            if (w.isEmpty()) return null
            val tot = w.sumOf { it.movingS }
            return if (tot <= 0) sel(w[0]) else Math.round(w.sumOf { sel(it)!! * it.movingS } / tot * 100) / 100.0
        }
        val conf = parts.mapNotNull { it.confidence }.minOrNull()
        val steps = parts.mapNotNull { it.steps }.let { if (it.isEmpty()) null else it.sum() }
        val fps = parts.map { it.guessFp }.distinct()
        return Trip(
            id = parts[0].id, start = parts[0].start, end = parts.last().end,
            modeGuess = if (anyUser) longest.modeGuess else mode, confidence = conf,
            modeUser = if (anyUser) mode else null,
            distanceM = dist, movingS = moving, meanKmh = r1(mean),
            p5Kmh = r1(Hist.percentile(h, 0.05)), p50Kmh = r1(Hist.percentile(h, 0.50)), p95Kmh = r1(Hist.percentile(h, 0.95)),
            hist = h, steps = steps, gaps = gaps,
            stepRate = weighted { it.stepRate }, vehicleShare = weighted { it.vehicleShare },
            guessFp = if (fps.size == 1) fps[0] else null,
            parts = parts.sumOf { it.parts }, partIds = parts.flatMap { p -> p.partIds.ifEmpty { listOf(p.id) } },
        )
    }
}
