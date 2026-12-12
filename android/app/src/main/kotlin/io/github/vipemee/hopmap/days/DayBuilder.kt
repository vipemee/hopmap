package io.github.vipemee.hopmap.days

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
        for ((date, list) in byDate) out[date] = summarize(date, list, p, zone, places, nowMs, steps[date], previous[date])
        return out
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
        val day = ld.toEpochDay()
        for (s in segs) when (s) {
            is Seg.StaySeg -> {
                val g = s.gaps.sumOf { it.durationS }
                stillS += (s.end - s.start) / 1000 - g
                gapS += g
                stays.add(Stay(s.start, s.end, places.resolve(s.lat, s.lon, day), s.gaps))
            }
            is Seg.TripSeg -> {
                val old = prev?.trips?.firstOrNull { it.id == s.trip.id }
                val t = if (old?.modeUser != null) s.trip.withModeUser(old.modeUser) else s.trip
                gapS += t.gaps.sumOf { it.durationS }
                trips.add(t)
            }
        }
        val hists = HashMap<String, MutableMap<Int, Long>>()
        val sec = HashMap<String, Long>()
        val met = HashMap<String, Long>()
        val cnt = HashMap<String, Int>()
        var moving = 0L
        var dist = 0L
        for (t in trips) {
            if (t.gapOnly) continue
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
        val hasGap = stays.any { it.gaps.isNotEmpty() } || trips.any { it.gaps.isNotEmpty() }
        return DaySummary(
            date = date, tzOffsetMin = offsetMin, rev = (prev?.rev ?: 0) + 1, builtAt = nowMs,
            final = nowMs >= dayEnd + p.finalizeAfterH * 3_600_000L, atLeast = hasGap, steps = steps,
            totals = Totals(moving, stillS, gapS, dist), byMode = byMode, stays = stays, trips = trips,
            empty = segs.isEmpty(),
        )
    }
}
