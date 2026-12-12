package io.github.vipemee.hopmap.days

import io.github.vipemee.hopmap.store.TraceStore
import java.time.ZoneId

/** D4: GPX of trips from the filtered trace (the raw trace is never exported). */
object DaysGpx {

    /** The filtered fixes inside [fromMs]..[toMs], in time order. */
    fun fixesBetween(store: TraceStore, fromMs: Long, toMs: Long): List<Fix> {
        val out = ArrayList<Fix>()
        for (r in store.loadTraceRowsBetween(TraceStore.KIND_FILTERED, fromMs, toMs)) FixParser.parse(r)?.let { if (it.t in fromMs..toMs) out.add(it) }
        out.sortBy { it.t }
        return out
    }

    class GpxResult(val xml: String, val tracks: Int, val parts: Int)

    /**
     * GPX of [trips] (a trip, the trips of a day, or the trips of a range): one track per trip, one segment per
     * continuous part. Gap-only trips have no points and give no track.
     */
    fun gpxForTrips(store: TraceStore, trips: List<Trip>, labelOf: (Trip) -> String, p: DayParams, zone: ZoneId): GpxResult {
        val tracks = ArrayList<GpxWriter.Track>()
        for (t in trips.sortedBy { it.start }) {
            if (t.gapOnly) continue
            val segs = GpxWriter.segments(fixesBetween(store, t.start, t.end), p.hardGapS)
            if (segs.isNotEmpty()) tracks.add(GpxWriter.Track(GpxWriter.trackName(labelOf(t), t.start, zone), segs))
        }
        return GpxResult(GpxWriter.write(tracks), tracks.size, tracks.sumOf { it.segments.size })
    }
}
