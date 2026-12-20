package io.github.vipemee.hopmap.trace

import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

/**
 * UI-A3: what the trace screen draws, decided like the viewer's trace-display.mjs (same words: gaps, still periods), pure and unit-tested.
 * - a GAP between two points (no data: time hole with a move, an impossible speed): no line, a grey long dash across it;
 * - a STAY (the phone stayed in one place): ONE marker, no pile of points; its end is the point's replaced_timestamp, so a stay kept as one
 *   point is a stay and not a hole.
 * Every threshold is in [Params] (Advanced settings, AGENTS.md rule).
 */
object TraceDesign {

    /** A position: [tMs] its time, [untilMs] the end of the still period the point stands for (replaced_timestamp; = tMs when none). */
    class Pt(val lat: Double, val lon: Double, val acc: Double, val tMs: Long, val untilMs: Long)

    class Params(
        /** A time hole longer than this is a gap when the points are far apart. */
        val gapMs: Long,
        /** ...far apart = more than max(accuracies, this). */
        val samePlaceM: Double,
        /** A hole longer than this is a gap even at the same place (phone off or dead). */
        val gapLongMs: Long,
        /** A move faster than this (m/s) over more than [gapMinDistM] is not a real move: a gap. */
        val gapMaxMps: Double,
        val gapMinDistM: Double,
        /** A stay is at least this long (the same setting as the stay note, trace_stay_min_ms). */
        val stayMinMs: Long,
        /** Stay radius = max(accuracy, min) but at most max. */
        val stayMinRadiusM: Double,
        val stayMaxRadiusM: Double,
    )

    /** Between pts[i-1] and pts[i]. */
    class Gap(val i: Int, val dtMs: Long, val distM: Double)

    /** pts[from]..pts[to] (inclusive) are one stay: [t0Ms] to [t1Ms] at the centre [lat], [lon]. */
    class Stay(val from: Int, val to: Int, val lat: Double, val lon: Double, val t0Ms: Long, val t1Ms: Long)

    fun distM(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double {
        val k = 111_320.0
        val dy = (bLat - aLat) * k
        val dx = (bLon - aLon) * k * cos(Math.toRadians((aLat + bLat) / 2))
        return Math.hypot(dx, dy)
    }

    fun gaps(pts: List<Pt>, p: Params): List<Gap> {
        val out = ArrayList<Gap>()
        for (i in 1 until pts.size) {
            val a = pts[i - 1]; val b = pts[i]
            val dt = b.tMs - max(a.tMs, a.untilMs) // a stay point already covers its own still period
            val d = distM(a.lat, a.lon, b.lat, b.lon)
            if (dt > p.gapMs) {
                val same = d <= max(max(a.acc, b.acc), p.samePlaceM)
                if (!same || dt > p.gapLongMs) out.add(Gap(i, dt, d))
            } else if (d > p.gapMinDistM && d / (max(b.tMs - a.tMs, 1000L) / 1000.0) > p.gapMaxMps) out.add(Gap(i, dt, d))
        }
        return out
    }

    /** Stays: a run of points inside one radius whose time span (to the last point's replaced time) is at least [Params.stayMinMs]; a gap ends a stay. */
    fun stays(pts: List<Pt>, gaps: List<Gap>, p: Params): List<Stay> {
        val cut = HashSet<Int>(); gaps.forEach { cut.add(it.i) }
        val out = ArrayList<Stay>()
        var i = 0
        while (i < pts.size) {
            val a = pts[i]
            var j = i
            while (j + 1 < pts.size && (j + 1) !in cut) {
                val q = pts[j + 1]
                val r = min(p.stayMaxRadiusM, max(p.stayMinRadiusM, max(a.acc, q.acc)))
                if (distM(a.lat, a.lon, q.lat, q.lon) > r) break
                j++
            }
            val end = max(pts[j].tMs, pts[j].untilMs)
            if (end - a.tMs >= p.stayMinMs) {
                var sl = 0.0; var so = 0.0
                for (k in i..j) { sl += pts[k].lat; so += pts[k].lon }
                val c = (j - i + 1).toDouble()
                out.add(Stay(i, j, sl / c, so / c, a.tMs, end))
                i = j + 1
            } else i++
        }
        return out
    }

    /**
     * The runs the line is drawn in: inclusive index ranges, cut at every gap; inside a stay only its first and last point keep the line
     * (the stay is ONE marker, no scribble).
     */
    fun runs(n: Int, gaps: List<Gap>, stays: List<Stay>): List<List<Int>> {
        val cut = HashSet<Int>(); gaps.forEach { cut.add(it.i) }
        val skip = BooleanArray(n)
        for (s in stays) for (k in s.from + 1 until s.to) skip[k] = true
        val out = ArrayList<List<Int>>()
        var cur = ArrayList<Int>()
        for (k in 0 until n) {
            if (k in cut && cur.isNotEmpty()) { out.add(cur); cur = ArrayList() }
            if (!skip[k]) cur.add(k)
        }
        if (cur.isNotEmpty()) out.add(cur)
        return out
    }
}

/** UI-A3: which part of the map screen a tap is in, and the point it hops to. Pure. */
object TraceHop {
    /**
     * -1 = the left side (previous pad), +1 = the right side (next pad), 0 = the middle (nothing). [side] = the share of the width
     * each side takes (UI-A3b: 0.5 by default, the whole map is left or right; 0.33 gives the UI-A3 thirds). A tap is never a
     * pan or a zoom (MapLibre reports only single taps), so the sides cost the map no gesture.
     */
    fun zone(x: Float, width: Float, side: Float = 0.5f): Int {
        if (width <= 0f) return 0
        val s = side.coerceIn(0.05f, 0.5f)
        return when {
            x < width * s -> -1
            x >= width * (1f - s) -> 1
            else -> 0
        }
    }

    /** The index [dir] steps from [cur] among [n] points in time order, kept inside 0..n-1; [cur] < 0 (nothing shown yet) starts from the newest. */
    fun hop(cur: Int, dir: Int, n: Int): Int = if (n <= 0) -1 else if (cur < 0) n - 1 else (cur + dir).coerceIn(0, n - 1)

    /**
     * UI-A3b-9A (owner 2026-12-18): is a pad at screen point ([x], [y]) really seen? The free part of the map is between
     * [freeTop] and [freeBottom] (the top of the info panel: a pad behind the panel or the buttons counts as off-screen), with
     * [margin] on the sides and [above] free above the pad for the animal drawn on it.
     */
    fun padSeen(x: Float, y: Float, width: Float, freeTop: Float, freeBottom: Float, margin: Float, above: Float): Boolean =
        x >= margin && x <= width - margin && y >= freeTop + above && y <= freeBottom - margin

    /** UI-A3b-9A: the screen point the camera must centre on so that the pad at ([x], [y]) lands in the middle of the free part. */
    fun centreToReveal(x: Float, y: Float, height: Float, freeTop: Float, freeBottom: Float): FloatArray =
        floatArrayOf(x, y + height / 2f - (freeTop + freeBottom) / 2f)

    /**
     * UI-A3b-11 (owner y7 feedback on dev3): the pad to select after the trace is drawn again (a map poll, a new local point, a
     * reload). The selection is kept by TIME, not by index: the pad whose time span holds [selectedT] (else the last pad that
     * began before it). Only a user who was on the newest pad ([wasNewest]) follows a new newest pad. Nothing selected yet
     * ([selectedT] null): the newest pad. [starts] and [ends] are the pads' t0 and t1 in time order.
     */
    fun keepSelection(selectedT: Long?, wasNewest: Boolean, starts: LongArray, ends: LongArray): Int {
        val n = starts.size
        if (n == 0) return -1
        if (selectedT == null || wasNewest) return n - 1
        var best = 0
        for (k in 0 until n) {
            if (selectedT in starts[k]..maxOf(starts[k], ends[k])) return k
            if (starts[k] <= selectedT) best = k
        }
        return best
    }

    /**
     * UI-A3b-11: the camera centre (lat, lon) that puts a pad at ([lat], [lon]) in the MIDDLE of the free part of the map
     * (between [freeTop] and [freeBottom], in pixels of a map [height] high), computed from the map scale only
     * ([metersPerPixel] at that latitude), so it does not depend on where the camera is (or is still moving to) now.
     */
    fun centreForPad(lat: Double, lon: Double, height: Float, freeTop: Float, freeBottom: Float, metersPerPixel: Double): DoubleArray {
        val shiftPx = height / 2.0 - (freeTop + freeBottom) / 2.0 // > 0: the pad must sit above the map centre
        return doubleArrayOf(lat - shiftPx * metersPerPixel / 111_320.0, lon)
    }
}
