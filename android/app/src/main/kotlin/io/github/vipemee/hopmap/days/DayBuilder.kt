package io.github.vipemee.hopmap.days
import io.github.vipemee.hopmap.util.Geo

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** A local place: a small index, the centroid of its stays and an optional name given by the owner (phone only). */
class Place(val id: Int, val lat: Double, val lon: Double, val name: String?, val lastDay: Long)

/**
 * Local place table (docs/DAYS.md section 4): stays closer than the radius share an index. Indices only grow, so an
 * index is never reused for another place while a stay of the first one remains. Pure: the caller persists [created].
 */
class PlaceTable(initial: List<Place>, private val radiusM: Double) {
    private val places = ArrayList(initial)
    private var nextId = (initial.maxOfOrNull { it.id } ?: 0) + 1
    private val touched = LinkedHashMap<Int, Place>()

    /** The places created or used since the table was loaded, with their `lastDay` updated: what to persist. */
    fun changed(): List<Place> = touched.values.toList()

    fun resolve(lat: Double, lon: Double, localDay: Long): Int {
        var best: Place? = null
        var bestD = Double.MAX_VALUE
        for (p in places) {
            val d = Geo.distanceM(lat, lon, p.lat, p.lon)
            if (d <= radiusM && d < bestD) { best = p; bestD = d }
        }
        if (best != null) {
            if (localDay > best.lastDay) {
                val upd = Place(best.id, best.lat, best.lon, best.name, localDay)
                places[places.indexOf(best)] = upd
                touched[best.id] = upd
            }
            return best.id
        }
        val p = Place(nextId++, lat, lon, null, localDay)
        places.add(p)
        touched[p.id] = p
        return p.id
    }
}

/** D1-2: day summaries from the segmentation (pure, unit-tested). */
object DayBuilder {

    /** An `empty` marker is written at this revision or above: older markers (revision 1, before the still-day evidence) are rebuilt once. */
    const val EMPTY_REV = 2

    fun dateOf(ms: Long, zone: ZoneId): String = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate().toString()

    /** Local day number (days since 1970-01-01 of the LOCAL date) of an instant. */
    fun localDayOf(ms: Long, zone: ZoneId): Long = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate().toEpochDay()

    fun dayStartMs(date: LocalDate, zone: ZoneId): Long = date.atStartOfDay(zone).toInstant().toEpochMilli()

    /**
     * Builds the summaries of the days in [only] (every local date a segment starts in when null) from [fixes]
     * (time order). A day of [only] without any segment gets an `empty` summary, so it is not rebuilt at every opening.
     * [steps] are the stored daily totals by date; [previous] carries `mode_user` and the revision counter over.
     */
    fun build(
        fixes: List<Fix>,
        p: DayParams,
        zone: ZoneId,
        places: PlaceTable,
        nowMs: Long,
        steps: Map<String, Long>,
        previous: Map<String, DaySummary>,
        only: Set<String>? = null,
    ): Map<String, DaySummary> {
        val segs = DaySegmenter.segment(fixes, p)
        val byDate = LinkedHashMap<String, MutableList<Seg>>()
        if (only != null) for (d in only.sorted()) byDate[d] = ArrayList()
        for (s in segs) {
            val d = dateOf(s.start, zone)
            if (only != null && d !in only) continue
            byDate.getOrPut(d) { ArrayList() }.add(s)
        }
        val out = LinkedHashMap<String, DaySummary>()
        for ((date, list) in byDate) {
            // A day with nothing of its own that lies inside a stay begun earlier is a still day: "Place 1 all day".
            val own = if (list.isEmpty()) continuation(date, segs, zone)?.let { listOf<Seg>(it) } ?: list else list
            out[date] = summarize(date, own, p, zone, places, nowMs, steps[date], previous[date])
        }
        return out
    }

    /** FX-C: the part of a stay that began before [date] and goes on into it, or null. Cut at local midnight. */
    fun continuation(date: String, segs: List<Seg>, zone: ZoneId): Seg.StaySeg? {
        val ld = LocalDate.parse(date)
        val dayStart = dayStartMs(ld, zone)
        val dayEnd = dayStartMs(ld.plusDays(1), zone)
        val s = segs.filterIsInstance<Seg.StaySeg>().lastOrNull { it.start < dayStart && it.end > dayStart } ?: return null
        val gaps = s.gaps.filter { it.end > dayStart && it.start < dayEnd }.map { Gap(maxOf(it.start, dayStart), minOf(it.end, dayEnd), it.reason, it.movement) }
        return Seg.StaySeg(dayStart, minOf(s.end, dayEnd), s.lat, s.lon, gaps, cont = true)
    }

    private fun summarize(date: String, segs: List<Seg>, p: DayParams, zone: ZoneId, places: PlaceTable, nowMs: Long, steps: Long?, prev: DaySummary?): DaySummary {
        val ld = LocalDate.parse(date)
        val dayEnd = dayStartMs(ld.plusDays(1), zone)
        val noon = ld.atTime(12, 0).atZone(zone).toInstant()
        val offsetMin = zone.rules.getOffset(noon).totalSeconds / 60
        val stays = ArrayList<Stay>()
        val trips = ArrayList<Trip>()
        var stillS = 0L
        var gapS = 0L
        val claimed = HashSet<Long>()
        val day = ld.toEpochDay()
        for (s in segs) when (s) {
            is Seg.StaySeg -> {
                val g = s.gaps.sumOf { it.durationS }
                stillS += (s.end - s.start) / 1000 - g
                gapS += g
                stays.add(Stay(s.start, s.end, places.resolve(s.lat, s.lon, day), s.gaps, s.cont, wasRemoved(s.start, s.end, prev?.stays ?: emptyList())))
            }
            is Seg.TripSeg -> {
                val old = correctionFor(s.trip, prev?.trips ?: emptyList(), claimed)
                val t = if (old != null) s.trip.withModeUser(old) else s.trip
                gapS += t.gaps.sumOf { it.durationS }
                trips.add(t)
            }
        }
        val (byMode, moving, dist) = aggregate(trips, stays, p.stayMinS * 1000)
        val hasGap = stays.any { it.gaps.isNotEmpty() } || trips.any { it.gaps.isNotEmpty() }
        return DaySummary(
            date = date, tzOffsetMin = offsetMin, rev = maxOf((prev?.rev ?: 0) + 1, if (segs.isEmpty()) EMPTY_REV else 1), builtAt = nowMs,
            final = nowMs >= dayEnd + p.finalizeAfterH * 3_600_000L, atLeast = hasGap, steps = steps,
            totals = Totals(moving, stillS, gapS, dist), byMode = byMode, stays = stays, trips = trips,
            empty = segs.isEmpty(),
        )
    }

    /** Per EFFECTIVE mode (the owner's correction counts): seconds, metres, trips and the merged histogram; plus the totals. */
    fun aggregate(trips: List<Trip>, stays: List<Stay> = emptyList(), tolMs: Long = DayParams().stayMinS * 1000): Triple<Map<String, ModeTotals>, Long, Long> {
        val hists = HashMap<String, MutableMap<Int, Long>>()
        val sec = HashMap<String, Long>()
        val met = HashMap<String, Long>()
        val cnt = HashMap<String, Int>()
        var moving = 0L
        var dist = 0L
        // D6-5: trips of the same effective activity that follow each other count as ONE trip.
        for (t in TripMerge.merge(trips, stays, tolMs)) {
            if (t.gapOnly || t.isNoise) continue // a few metres in under a minute is drift, not a trip: not in the statistics
            val m = t.mode
            sec[m] = (sec[m] ?: 0) + t.movingS
            met[m] = (met[m] ?: 0) + t.distanceM
            cnt[m] = (cnt[m] ?: 0) + 1
            Hist.merge(hists.getOrPut(m) { HashMap() }, t.hist)
            moving += t.movingS
            dist += t.distanceM
        }
        val byMode = LinkedHashMap<String, ModeTotals>()
        for (m in sec.keys.sorted()) byMode[m] = ModeTotals(sec[m]!!, met[m]!!, cnt[m]!!, Hist.sorted(hists[m]!!))
        return Triple(byMode, moving, dist)
    }

    /**
     * D6-2: the mode the owner chose for the trip of the previous build that matches [t]: the same start time, else the
     * previous trip that overlaps it most (at least half of the shorter one), each previous trip used once. This keeps a
     * correction through the rebuilds of today and yesterday even when a new fix moves the start a little or splits the trip.
     */
    fun correctionFor(t: Trip, previous: List<Trip>, claimed: MutableSet<Long>): String? {
        var best: Trip? = previous.firstOrNull { it.id == t.id && it.id !in claimed }
        if (best == null) {
            var bestOverlap = 0L
            for (o in previous) {
                if (o.id in claimed || o.gapOnly || t.gapOnly) continue
                val ov = Math.min(o.end, t.end) - Math.max(o.start, t.start)
                val shorter = Math.min(o.end - o.start, t.end - t.start)
                if (ov > bestOverlap && shorter > 0 && ov * 2 >= shorter) { best = o; bestOverlap = ov }
            }
        }
        if (best == null) return null
        claimed.add(best.id)
        return best.modeUser
    }

    /** OF-C10: the owner's removal of a place survives a rebuild: the same start, or an overlap of at least half of the shorter one. */
    fun wasRemoved(start: Long, end: Long, previous: List<Stay>): Boolean = previous.any { o ->
        val ov = minOf(o.end, end) - maxOf(o.start, start)
        o.removed && (o.start == start || (ov > 0 && ov * 2 >= minOf(o.end - o.start, end - start)))
    }

    /** The same day with one place removed or brought back; the statistics follow (the merged trips count as one). */
    fun withStayRemoved(d: DaySummary, stayStart: Long, removed: Boolean, tolMs: Long = DayParams().stayMinS * 1000): DaySummary =
        rebuilt(d, d.trips, tolMs, d.stays.map { if (it.start == stayStart) it.withRemoved(removed) else it })

    /** The same day with the effective mode of one trip changed ([mode] null = back to the guess); totals follow. */
    fun withTripMode(d: DaySummary, tripId: Long, mode: String?, tolMs: Long = DayParams().stayMinS * 1000): DaySummary {
        // D6-5: [tripId] may be the id of a merged trip (the first part): the correction goes to EVERY part, each keyed as before.
        val target = TripMerge.merge(d.trips, d.stays, tolMs).firstOrNull { it.id == tripId || tripId in it.partIds }
        val ids = if (target != null && target.partIds.isNotEmpty()) target.partIds.toSet() else setOf(tripId)
        val trips = d.trips.map { if (it.id in ids && !it.gapOnly) it.withModeUser(mode) else it }
        return rebuilt(d, trips, tolMs)
    }

    /** Recomputes the guess of every trip from its stored evidence (no trace needed); null when nothing changes. */
    fun reguessed(d: DaySummary, g: GuessParams, tolMs: Long = DayParams().stayMinS * 1000): DaySummary? {
        val fp = g.fingerprint()
        // A stored day that still counts a noise trip (built before the noise rule) is rewritten once, too.
        val countedTrips = d.byMode.values.sumOf { it.trips }
        val staleNoise = countedTrips != aggregate(d.trips, d.stays, tolMs).first.values.sumOf { it.trips }
        if (!staleNoise && d.trips.none { !it.gapOnly && (it.guessFp != fp || it.confidence == null) }) return null
        val fresh = d.trips.map { if (it.gapOnly || (it.guessFp == fp && it.confidence != null)) it else ActivityGuess.reguess(it, g) }
        return rebuilt(d, ActivityGuess.nextToVehicle(fresh, d.stays, tolMs, g.stepsNonePerS), tolMs)
    }

    private fun rebuilt(d: DaySummary, trips: List<Trip>, tolMs: Long, stays: List<Stay> = d.stays): DaySummary {
        val (byMode, moving, dist) = aggregate(trips, stays, tolMs)
        return DaySummary(d.date, d.tzOffsetMin, d.rev + 1, d.builtAt, d.final, d.atLeast, d.steps,
            Totals(moving, d.totals.stillS, d.totals.gapS, dist), byMode, stays, trips, d.empty)
    }
}
