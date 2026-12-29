package io.github.vipemee.hopmap.days
import io.github.vipemee.hopmap.util.Geo

import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** A position of the FILTERED trace with the few properties the days need. */
class Fix(
    val t: Long,
    val lat: Double,
    val lon: Double,
    val acc: Double,
    val ele: Double?,
    /** The stored movement state: stopped, walking, vehicle (null when absent). */
    val movement: String?,
    /** F5 gap reason carried by the first point after a gap, or null. */
    val gapReason: String?,
    /** F11 gap_movement carried by that same point, or null. */
    val gapMovement: String?,
    /** D6: steps counted since the previous cycle (the trace property "steps"), null when the phone had none to give. */
    val steps: Long? = null,
    /** FX-C: the F2 verdict of a RAW fix that was not accepted ("stale_repeat", "duplicate"...); null for a filtered fix. */
    val rejected: String? = null,
)

/**
 * D1-1: every reference value of the segmentation. They are SETTINGS (AGENTS.md rule): [io.github.vipemee.hopmap.auth.SecureStore.loadDayParams]
 * reads them, the defaults below are only the defaults of those settings.
 */
class DayParams(
    /** A still period shorter than this between two moves is a pause inside the trip, not a stay (s). */
    val stayMinS: Long = 300,
    /** Two still periods around a gap closer than this are the same stay (m); also the radius of a "place" (m). */
    val stayRadiusM: Double = 150.0,
    /** A move shorter than this is noise (GPS drift while still), not a trip (m). */
    val tripMinDistM: Double = 100.0,
    /** A silence longer than this is a gap even without an F5 reason (s). */
    val hardGapS: Long = 10_800,
    /** Speed (km/h) from which an interval counts as moving (contract: moving_min_kmh). */
    val movingMinKmh: Double = 1.0,
    /** A point without a movement state counts as moving from this implied speed (km/h). */
    val unlabeledMovingKmh: Double = 4.0,
    /** MV9: a move that lasts longer than [stayMinS] and whose mean speed (path / time) is below this is a stay, not a trip (km/h; 0 = off). */
    val slowTripKmh: Double = 0.5,
    /** D-SPLIT: a data hole inside a move longer than this (s) splits the trip in two; the hole stays a gap-only trip (0 = never split). */
    val splitGapS: Long = 1200,
    /** A change of mode (walk/vehicle) shorter than this is absorbed by the neighbour mode (s). */
    val modeMinS: Long = 120,
    /** A day is finalised this long after its end (h): today and the day before are rebuilt at every opening. */
    val finalizeAfterH: Long = 24,
    /** D6: the thresholds of the activity guess. */
    val guess: GuessParams = GuessParams(),
)


/** What the segmentation produces, in time order. Times are epoch ms. */
sealed class Seg {
    abstract val start: Long
    abstract val end: Long

    class StaySeg(override val start: Long, override val end: Long, val lat: Double, val lon: Double, val gaps: List<Gap>, val cont: Boolean = false) : Seg()

    class TripSeg(val trip: Trip) : Seg() {
        override val start: Long get() = trip.start
        override val end: Long get() = trip.end
    }
}

/**
 * D1-1: splits the filtered trace into STAYS and TRIPS (pure, unit-tested).
 *
 * 1. Every point gets a state from its stored movement (stopped / walking / vehicle); a point without one is
 *    judged by its implied speed.
 * 2. A silence is a GAP when the point after it carries an F5 `gap_reason`, or when it lasts more than
 *    [DayParams.hardGapS] (reason "unknown"). A gap is never merged silently: it is listed inside the stay or the
 *    trip that spans it, and no distance is ever counted across it.
 * 3. Runs of "moving" points are trips, runs of "stopped" points are stays; a stop shorter than
 *    [DayParams.stayMinS] between two moves is a pause inside the trip, and a move shorter than
 *    [DayParams.tripMinDistM] is noise. A trip includes the stopped point before it and the one after it, so the
 *    stay ends where the trip starts.
 * 4. Inside a move a lasting change of mode (walk to vehicle) starts a new trip.
 * 5. Two stays on either side of a gap that are farther apart than [DayParams.stayRadiusM] are two stays, and the
 *    gap between them is a gap-only trip (the phone moved, nothing was recorded).
 */
object DaySegmenter {

    /** [cutBefore]: D-SPLIT, this run starts right after a data hole longer than [DayParams.splitGapS]: it is never merged with the run before. */
    private class Run(var moving: Boolean, var a: Int, var b: Int, var cutBefore: Boolean = false)

    fun segment(fixes: List<Fix>, p: DayParams): List<Seg> {
        val n = fixes.size
        if (n == 0) return emptyList()
        val gapReason = arrayOfNulls<String>(n) // gap BEFORE point i
        for (i in 1 until n) {
            val f = fixes[i]
            gapReason[i] = f.gapReason ?: if ((f.t - fixes[i - 1].t) / 1000 > p.hardGapS) "unknown" else null
        }
        val state = IntArray(n) // 0 stopped, 1 walking, 2 vehicle
        for (i in 0 until n) {
            state[i] = when (fixes[i].movement) {
                "stopped" -> 0
                "walking" -> 1
                "vehicle" -> 2
                else -> if (i > 0 && gapReason[i] == null) {
                    val dt = (fixes[i].t - fixes[i - 1].t) / 1000.0
                    val kmh = if (dt > 0) Geo.distanceM(fixes[i - 1].lat, fixes[i - 1].lon, fixes[i].lat, fixes[i].lon) / dt * 3.6 else 0.0
                    if (kmh >= p.unlabeledMovingKmh) (if (kmh < 8.0) 1 else 2) else 0
                } else 0
            }
        }
        fun pathDist(a: Int, b: Int): Double {
            var d = 0.0
            for (i in a + 1..b) if (gapReason[i] == null) d += Geo.distanceM(fixes[i - 1].lat, fixes[i - 1].lon, fixes[i].lat, fixes[i].lon)
            return d
        }

        var runs = ArrayList<Run>()
        for (i in 0 until n) {
            val mv = state[i] != 0
            val last = runs.lastOrNull()
            // D-SPLIT: a data hole longer than splitGapS inside a move cuts the move in two: no trip is built across it
            val cut = mv && last != null && last.moving && p.splitGapS > 0 && i > 0 && fixes[i].t - fixes[i - 1].t > p.splitGapS * 1000L
            if (last != null && last.moving == mv && !cut) last.b = i else runs.add(Run(mv, i, i, cut))
        }
        fun mergeAdjacent(list: List<Run>): ArrayList<Run> {
            val out = ArrayList<Run>()
            for (r in list) {
                val last = out.lastOrNull()
                if (last != null && last.moving == r.moving && !r.cutBefore) last.b = r.b else out.add(Run(r.moving, r.a, r.b, r.cutBefore))
            }
            return out
        }
        // OF-A3: an interval that covered ground at a moving pace is not still time, although one of its ends is labelled "stopped".
        fun movingInterval(i: Int): Boolean {
            val dt = (fixes[i].t - fixes[i - 1].t) / 1000.0
            val d = Geo.distanceM(fixes[i - 1].lat, fixes[i - 1].lon, fixes[i].lat, fixes[i].lon)
            return dt > 0 && dt <= p.stayMinS && d > fixes[i].acc + fixes[i - 1].acc && d / dt * 3.6 >= p.movingMinKmh
        }
        fun stillMs(prevB: Int, a: Int, b: Int, nextA: Int): Long {
            var ms = fixes[nextA].t - fixes[prevB].t
            if (movingInterval(a)) ms -= fixes[a].t - fixes[prevB].t
            if (movingInterval(nextA)) ms -= fixes[nextA].t - fixes[b].t
            return ms
        }
        repeat(4) {
            // Short stops between two moves are pauses of the trip.
            for (i in 1 until runs.size - 1) {
                val r = runs[i]
                if (!r.moving && runs[i - 1].moving && runs[i + 1].moving &&
                    stillMs(runs[i - 1].b, r.a, r.b, runs[i + 1].a) / 1000 < p.stayMinS
                ) r.moving = true
            }
            runs = mergeAdjacent(runs)
            // Moves too short to be a trip are noise.
            for (r in runs) if (r.moving && pathDist(if (r.cutBefore) r.a else max(r.a - 1, 0), min(r.b + 1, n - 1)) < p.tripMinDistM) r.moving = false
            // MV9: hours of "moving" that covered a few hundred metres are a stay with drifting points (a 1h54 "walk" of 249 m), not a trip.
            if (p.slowTripKmh > 0.0) for (r in runs) if (r.moving) {
                val spanS = (fixes[r.b].t - fixes[r.a].t) / 1000.0
                if (spanS > p.stayMinS && pathDist(r.a, r.b) / spanS * 3.6 < p.slowTripKmh) r.moving = false
            }
            runs = mergeAdjacent(runs)
        }

        val out = ArrayList<Seg>()
        for (r in runs) {
            if (!r.moving) { emitStays(fixes, gapReason, r.a, r.b, p, out); continue }
            // D-SPLIT: the hole before a cut run is kept as a gap-only trip (flag and "at least" stay), the trips on either side end and start at its edges
            if (r.cutBefore) out.add(Seg.TripSeg(gapOnlyTrip(fixes, gapReason, r.a)))
            emitTrips(fixes, gapReason, state, r.a, r.b, p, out, leadCut = r.cutBefore, tailCut = runs.getOrNull(runs.indexOf(r) + 1)?.cutBefore == true)
        }
        out.sortBy { it.start }
        return withNeighbours(mergeAcrossNoise(out, p), p)
    }

    /** OF-A4: a trip the speed alone cannot tell takes the mode of the ride it is part of, see [ActivityGuess.nextToVehicle]. */
    private fun withNeighbours(list: List<Seg>, p: DayParams): List<Seg> {
        val trips = list.filterIsInstance<Seg.TripSeg>().map { it.trip }
        val stays = list.filterIsInstance<Seg.StaySeg>().map { Stay(it.start, it.end, 0, it.gaps) }
        val byId = ActivityGuess.nextToVehicle(trips, stays, p.stayMinS * 1000, p.guess.stepsNonePerS).associateBy { it.id }
        return list.map { if (it is Seg.TripSeg) Seg.TripSeg(byId[it.trip.id] ?: it.trip) else it }
    }

    /**
     * A move that was only noise (a few metres of drift, see [emitTrips]) is dropped: the stays on either side of it, when they
     * are the same place, become ONE stay again, so a still day never reads as "stay, trip of 2 m, stay".
     */
    private fun mergeAcrossNoise(list: List<Seg>, p: DayParams): List<Seg> {
        val out = ArrayList<Seg>()
        for (s in list) {
            val last = out.lastOrNull()
            if (last is Seg.StaySeg && s is Seg.StaySeg && Geo.distanceM(last.lat, last.lon, s.lat, s.lon) <= p.stayRadiusM) {
                out[out.size - 1] = Seg.StaySeg(last.start, s.end, last.lat, last.lon, last.gaps + s.gaps)
            } else out.add(s)
        }
        return out
    }

    private fun gapOf(fixes: List<Fix>, gapReason: Array<String?>, i: Int) =
        Gap(fixes[i - 1].t, fixes[i].t, gapReason[i] ?: "unknown", fixes[i].gapMovement)

    private fun emitStays(fixes: List<Fix>, gapReason: Array<String?>, a: Int, b: Int, p: DayParams, out: MutableList<Seg>) {
        var s = a
        var gaps = ArrayList<Gap>()
        fun close(e: Int) {
            if (fixes[e].t > fixes[s].t) {
                var la = 0.0; var lo = 0.0
                for (k in s..e) { la += fixes[k].lat; lo += fixes[k].lon }
                val c = e - s + 1
                out.add(Seg.StaySeg(fixes[s].t, fixes[e].t, la / c, lo / c, gaps))
            }
        }
        for (i in a + 1..b) {
            if (gapReason[i] == null) continue
            val moved = Geo.distanceM(fixes[i - 1].lat, fixes[i - 1].lon, fixes[i].lat, fixes[i].lon)
            if (moved > p.stayRadiusM) {
                // Two places: the stay before the gap, a gap-only trip, the stay after it.
                close(i - 1)
                out.add(Seg.TripSeg(gapOnlyTrip(fixes, gapReason, i)))
                s = i
                gaps = ArrayList()
            } else {
                gaps.add(gapOf(fixes, gapReason, i))
            }
        }
        close(b)
    }

    private fun gapOnlyTrip(fixes: List<Fix>, gapReason: Array<String?>, i: Int): Trip = gapOnlyOf(gapOf(fixes, gapReason, i))

    private fun gapOnlyOf(g: Gap): Trip {
        val mode = when (g.movement) { "vehicle" -> "vehicle"; "walking" -> "walk"; else -> "unknown" }
        return Trip(g.start, g.start, g.end, mode, null, null, 0, 0, 0.0, 0.0, 0.0, 0.0, emptyList(), null, listOf(g))
    }

    private class Sub(var state: Int, var a: Int, var b: Int)

    private fun emitTrips(fixes: List<Fix>, gapReason: Array<String?>, state: IntArray, a: Int, b: Int, p: DayParams, out: MutableList<Seg>, leadCut: Boolean = false, tailCut: Boolean = false) {
        val n = fixes.size
        // Sub-runs by mode (walking = 1, vehicle = 2); a pause inside the move (state 0) goes with the mode before it.
        val subs = ArrayList<Sub>()
        var cur = -1
        for (i in a..b) {
            val m = if (state[i] == 0) (if (cur > 0) cur else 1) else state[i]
            if (subs.isNotEmpty() && subs.last().state == m) subs.last().b = i else subs.add(Sub(m, i, i))
            cur = m
        }
        // Lasting changes only: a short sub-run joins the neighbour (the one before, or the next for the first).
        var changed = true
        while (changed && subs.size > 1) {
            changed = false
            for (k in subs.indices) {
                val s = subs[k]
                if ((fixes[s.b].t - fixes[s.a].t) / 1000 < p.modeMinS) {
                    if (k > 0) { subs[k - 1].b = s.b; subs.removeAt(k) } else { subs[1].a = s.a; subs.removeAt(0) }
                    // Neighbours of the same mode now touch: merge.
                    var j = 1
                    while (j < subs.size) { if (subs[j].state == subs[j - 1].state) { subs[j - 1].b = subs[j].b; subs.removeAt(j) } else j++ }
                    changed = true
                    break
                }
            }
        }
        for ((k, s) in subs.withIndex()) {
            val x = if (k == 0) (if (leadCut) a else max(a - 1, 0)) else s.a
            val y = if (k == subs.size - 1) (if (tailCut) b else min(b + 1, n - 1)) else subs[k + 1].a
            // Time and distance come from the intervals between points of the move itself (not from the long
            // interval that leads from the last still point to the first moving one: it is mostly waiting).
            val cb = if (k == subs.size - 1) b else subs[k + 1].a
            val trip = tripOf(fixes, gapReason, x, y, s.a, cb, if (s.state == 1) "walk" else "vehicle", p, boundaryEnd = k < subs.size - 1)
            // What was measured inside the move is below the shortest trip: noise (drift, a few steps), not a trip.
            if (trip.distanceM < p.tripMinDistM) {
                if (trip.gaps.isEmpty()) continue // dropped; the stays around it are joined by mergeAcrossNoise
                if (trip.gaps.size == 1) { out.add(Seg.TripSeg(gapOnlyOf(trip.gaps[0]))); continue } // only the gap is known
            }
            out.add(Seg.TripSeg(trip))
        }
    }

    private fun tripOf(fixes: List<Fix>, gapReason: Array<String?>, x: Int, y: Int, ca: Int, cb: Int, mode: String, p: DayParams, boundaryEnd: Boolean = false): Trip {
        val gaps = ArrayList<Gap>()
        val hist = HashMap<Int, Long>()
        var movingS = 0L
        var dist = 0.0
        // D6 evidence: steps over the moving intervals that a step reading covers, and the time share of the vehicle state.
        val covered = StepSpans.of(fixes, gapReason, ca, cb, p.guess.stepsSpanS)
        val readings = HashSet<Int>()
        var stepS = 0L
        var vehicleS = 0L
        var labelledS = 0L
        // F4: GPS jumps are dropped before the distance and the percentiles (a 379 m excursion that came back inflated a 200 m walk to 547 m).
        val spike = if (mode == "walk") Spikes.outAndBack(fixes, gapReason, x, y, p.guess) else BooleanArray(fixes.size)
        var i = x + 1
        while (i <= y) {
            if (gapReason[i] != null) { gaps.add(gapOf(fixes, gapReason, i)); i++; continue }
            // A spike point j = i is bypassed: one segment from i-1 to i+1 replaces the two legs through it.
            val from = i - 1
            val to = if (spike[i] && i + 1 <= y && gapReason[i + 1] == null) i + 1 else i
            val next = to + 1
            if (from < ca || to > cb) { i = next; continue }
            val dtS = (fixes[to].t - fixes[from].t) / 1000.0
            if (dtS <= 0) { i = next; continue }
            val d = Geo.distanceM(fixes[from].lat, fixes[from].lon, fixes[to].lat, fixes[to].lon)
            val kmh = d / dtS * 3.6
            if (kmh > p.guess.spikeKmh) { i = next; continue } // an impossible speed: a jump, not a move
            if (kmh >= p.movingMinKmh) {
                val w = Math.round(dtS)
                movingS += w
                dist += d
                // The interval that ends on the first point of the NEXT mode is mostly the change itself: it counts as time and distance but not as a speed sample, so a walk before a drive is not "fast".
                if (!(boundaryEnd && to == cb)) Hist.add(hist, kmh, w)
                val reading = covered.reading[to]
                if (reading >= 0) { stepS += w; readings.add(reading) }
                if (fixes[to].movement != null) { labelledS += w; if (fixes[to].movement == "vehicle") vehicleS += w }
            }
            i = next
        }
        val stepSum = Math.round(readings.sumOf { fixes[it].steps!! * covered.share[it] })
        val stepsKnown = stepS >= p.guess.stepsMinS
        val stepRate = if (stepsKnown) Math.round(stepSum.toDouble() / stepS * 100) / 100.0 else null
        val vehicleShare = if (labelledS > 0) Math.round(vehicleS.toDouble() / labelledS * 100) / 100.0 else if (mode == "vehicle") 1.0 else 0.0
        val h = Hist.sorted(hist)
        val mean = if (movingS > 0) dist / movingS * 3.6 else 0.0
        fun r1(v: Double) = Math.round(v * 10) / 10.0
        val p50 = r1(Hist.percentile(h, 0.50))
        val p95 = r1(Hist.percentile(h, 0.95))
        val g = ActivityGuess.guess(TripEvidence(p50, p95, movingS, vehicleShare, stepRate, gaps.isNotEmpty()), p.guess)
        return Trip(
            id = fixes[x].t, start = fixes[x].t, end = fixes[y].t, modeGuess = if (movingS > 0) g.mode else mode,
            confidence = if (movingS > 0) g.confidence else null, modeUser = null,
            distanceM = Math.round(dist), movingS = movingS, meanKmh = r1(mean),
            p5Kmh = r1(Hist.percentile(h, 0.05)), p50Kmh = p50, p95Kmh = p95,
            hist = h, steps = if (stepsKnown) stepSum else null, gaps = gaps,
            stepRate = stepRate, vehicleShare = vehicleShare, guessFp = p.guess.fingerprint(),
        )
    }
}

/**
 * R4: which step reading covers which interval of a trip. The counter is read once per recording cycle, but in a vehicle the points of
 * the continuous GPS come between two readings and carry none: only the interval that ended on a reading used to count, so a short
 * drive had "no step data" although the counter had been read, and read 0, all along.
 */
internal class StepSpans(
    /** For each point, the reading that covers the interval ending on it, -1 = none. */
    val reading: IntArray,
    /** For each reading, the share of its time that lies inside the trip (its steps are spread evenly over that time). */
    val share: DoubleArray,
) {
    companion object {
        fun of(fixes: List<Fix>, gapReason: Array<String?>, ca: Int, cb: Int, spanS: Long): StepSpans {
            val reading = IntArray(fixes.size) { -1 }
            val share = DoubleArray(fixes.size) { 1.0 }
            for (r in ca + 1..cb) {
                if (fixes[r].steps == null || gapReason[r] != null) continue
                var q = r - 1
                while (q > 0 && fixes[q].steps == null && gapReason[q] == null && fixes[r].t - fixes[q - 1].t <= spanS * 1000) q--
                // No earlier reading within the time or before a gap: only the last interval is known to be covered.
                if (fixes[q].steps == null) q = r - 1
                for (i in maxOf(q, ca) + 1..r) reading[i] = r
                val all = fixes[r].t - fixes[q].t
                if (q < ca && all > 0) share[r] = (fixes[r].t - fixes[ca].t).toDouble() / all
            }
            return StepSpans(reading, share)
        }
    }
}

/**
 * F4: GPS glitches inside a walk. A point j is a spike when the move out to it and the move back are both long and fast for a walker
 * and the path comes back close to where it started (the 2026-12-17 trip: 379 m out and back within 3 minutes, walking speed 1.4 m/s).
 * Pure; the reference values are the guess settings.
 */
object Spikes {
    fun outAndBack(fixes: List<Fix>, gapReason: Array<String?>, x: Int, y: Int, g: GuessParams): BooleanArray {
        val out = BooleanArray(fixes.size)
        for (j in maxOf(x + 1, 1)..minOf(y - 1, fixes.size - 2)) {
            if (gapReason[j] != null || gapReason[j + 1] != null) continue
            val a = fixes[j - 1]; val b = fixes[j]; val c = fixes[j + 1]
            val d1 = Geo.distanceM(a.lat, a.lon, b.lat, b.lon)
            val d2 = Geo.distanceM(b.lat, b.lon, c.lat, c.lon)
            if (d1 < g.spikeLegM || d2 < g.spikeLegM) continue
            val dt1 = (b.t - a.t) / 1000.0
            val dt2 = (c.t - b.t) / 1000.0
            if (dt1 <= 0 || dt2 <= 0) continue
            if (d1 / dt1 * 3.6 < g.spikeLegMinKmh && d2 / dt2 * 3.6 < g.spikeLegMinKmh) continue
            val back = Geo.distanceM(a.lat, a.lon, c.lat, c.lon)
            if (back <= g.spikeReturn * (d1 + d2)) out[j] = true // the path there and back is at least 1/spikeReturn times longer than the straight line
        }
        return out
    }
}
