package io.github.vipemee.hopmap.days
import io.github.vipemee.hopmap.util.Geo

import java.util.Locale

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * D8: "come back on my steps". Pure maths (no Android class), unit-tested with synthetic coordinates.
 * The path is the stored filtered trace REVERSED; the arrow screen guides along it point by point. Every
 * reference value (advance radius, tolerance, lookahead, waypoint cap) is a parameter read from the settings.
 */
object ReturnPath {

    class P(val lat: Double, val lon: Double)

    /** The points of [fixes] (time order) in reverse order: the way back. */
    fun reverse(fixes: List<Fix>): List<P> = fixes.asReversed().map { P(it.lat, it.lon) }

    // ---------------------------------------------------------------- local metric frame

    private const val M_PER_DEG = 111_320.0

    private class Frame(val lat0: Double, val lon0: Double) {
        private val k = cos(Math.toRadians(lat0))
        fun x(lon: Double) = (lon - lon0) * M_PER_DEG * k
        fun y(lat: Double) = (lat - lat0) * M_PER_DEG
    }

    private fun segDistM(f: Frame, px: Double, py: Double, a: P, b: P): Double {
        val ax = f.x(a.lon); val ay = f.y(a.lat); val bx = f.x(b.lon); val by = f.y(b.lat)
        val dx = bx - ax; val dy = by - ay
        val len2 = dx * dx + dy * dy
        val t = if (len2 <= 0.0) 0.0 else (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0.0, 1.0)
        val cx = ax + t * dx; val cy = ay + t * dy
        return sqrt((px - cx) * (px - cx) + (py - cy) * (py - cy))
    }

    // ---------------------------------------------------------------- D8-2 light simplification

    /**
     * Douglas-Peucker with a small tolerance ([tolM], setting, default 5 m): drops only the points that lie within
     * [tolM] of the line between their neighbours, so the shape is kept (never a few waypoints). First and last are kept.
     */
    fun simplify(pts: List<P>, tolM: Double): List<P> {
        if (pts.size < 3 || tolM <= 0.0) return pts
        val f = Frame(pts[0].lat, pts[0].lon)
        val keep = BooleanArray(pts.size)
        keep[0] = true; keep[pts.size - 1] = true
        val stack = ArrayDeque<IntArray>()
        stack.addLast(intArrayOf(0, pts.size - 1))
        while (stack.isNotEmpty()) {
            val (s, e) = stack.removeLast()
            var worst = -1.0; var wi = -1
            for (i in s + 1 until e) {
                val d = segDistM(f, f.x(pts[i].lon), f.y(pts[i].lat), pts[s], pts[e])
                if (d > worst) { worst = d; wi = i }
            }
            if (wi >= 0 && worst > tolM) {
                keep[wi] = true
                stack.addLast(intArrayOf(s, wi)); stack.addLast(intArrayOf(wi, e))
            }
        }
        return pts.filterIndexed { i, _ -> keep[i] }
    }

    // ---------------------------------------------------------------- bearing

    /** Initial compass bearing from a to b in degrees, 0 = north, clockwise, 0..360. */
    fun bearingDeg(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1); val p2 = Math.toRadians(lat2)
        val dl = Math.toRadians(lon2 - lon1)
        val y = sin(dl) * cos(p2)
        val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
    }

    /** Angle to turn from the phone's [headingDeg] to face [bearingDeg]: -180..180, positive = turn right. */
    fun relativeDeg(bearingDeg: Double, headingDeg: Double): Double {
        var d = (bearingDeg - headingDeg) % 360.0
        if (d > 180.0) d -= 360.0
        if (d <= -180.0) d += 360.0
        return d
    }

    // ---------------------------------------------------------------- progress along the path

    /** Length in metres of the path from point [from] to its end. */
    fun lengthM(pts: List<P>, from: Int): Double {
        var s = 0.0
        for (i in max(0, from) until pts.size - 1) s += Geo.distanceM(pts[i].lat, pts[i].lon, pts[i + 1].lat, pts[i + 1].lon)
        return s
    }

    /**
     * The index of the next point to walk to, after the position ([lat], [lon], accuracy [accM]) is known.
     * [idx] is the current target (0 at the start); pts.size means "arrived". The target advances when the position is
     * within max([radiusM], [accM]) of it (never less than the accuracy), looking [lookahead] points further so a
     * skipped point does not stall the guidance; the furthest point reached wins.
     */
    fun advance(pts: List<P>, idx: Int, lat: Double, lon: Double, accM: Double, radiusM: Double, lookahead: Int): Int {
        if (idx >= pts.size) return pts.size
        val r = max(radiusM, accM)
        var next = idx
        val last = min(pts.size - 1, idx + max(0, lookahead))
        for (k in idx..last) {
            if (Geo.distanceM(lat, lon, pts[k].lat, pts[k].lon) <= r) next = k + 1
        }
        return next
    }

    /** Distance in metres from the position to the closest part of the path, looking at the segments around [idx]. */
    fun offPathM(pts: List<P>, idx: Int, lat: Double, lon: Double, lookahead: Int): Double {
        if (pts.isEmpty()) return 0.0
        if (pts.size == 1) return Geo.distanceM(lat, lon, pts[0].lat, pts[0].lon)
        val f = Frame(lat, lon)
        val from = (idx - 1).coerceIn(0, pts.size - 2)
        val to = min(pts.size - 2, idx + max(0, lookahead))
        var best = Double.MAX_VALUE
        for (i in from..max(from, to)) best = min(best, segDistM(f, 0.0, 0.0, pts[i], pts[i + 1]))
        return best
    }

    class Progress(
        /** The target index (pts.size = arrived). */
        val next: Int,
        val toNextM: Double,
        val leftM: Double,
        val offPathM: Double,
        /** Bearing from the position to the target, null when arrived. */
        val bearingDeg: Double?,
        val arrived: Boolean,
    )

    fun progress(pts: List<P>, idx: Int, lat: Double, lon: Double, accM: Double, radiusM: Double, lookahead: Int): Progress {
        val n = advance(pts, idx, lat, lon, accM, radiusM, lookahead)
        if (n >= pts.size) return Progress(pts.size, 0.0, 0.0, 0.0, null, true)
        val t = pts[n]
        val toNext = Geo.distanceM(lat, lon, t.lat, t.lon)
        return Progress(n, toNext, toNext + lengthM(pts, n), offPathM(pts, n, lat, lon, lookahead),
            bearingDeg(lat, lon, t.lat, t.lon), false)
    }

    // ---------------------------------------------------------------- D8-4 hand-off

    /** A plain geo: link to one point (the destination or the start of the way back). */
    fun geoUri(lat: Double, lon: Double): String = String.format(Locale.US, "geo:%.6f,%.6f?q=%.6f,%.6f", lat, lon, lat, lon)

    /**
     * At most [max] intermediate points of [pts] (never the first or the last), evenly spaced along the point list, in order.
     * For apps that accept a directions link with waypoints.
     */
    fun evenWaypoints(pts: List<P>, max: Int): List<P> {
        val inner = pts.size - 2
        if (inner <= 0 || max <= 0) return emptyList()
        val n = min(max, inner)
        val out = ArrayList<P>(n)
        var prev = 0
        for (i in 1..n) {
            val idx = Math.round(i.toDouble() * (pts.size - 1) / (n + 1)).toInt().coerceIn(prev + 1, pts.size - 2)
            if (idx <= prev) continue
            out.add(pts[idx]); prev = idx
        }
        return out
    }

    /**
     * A web directions link: destination = the last point of [pts], up to [max] waypoints, walking mode. The caller shows it
     * as a separate, clearly labelled option; the app that opens it computes its own route.
     */
    fun directionsUrl(pts: List<P>, max: Int): String {
        val dest = pts.last()
        fun c(p: P) = String.format(Locale.US, "%.6f,%.6f", p.lat, p.lon)
        val wp = evenWaypoints(pts, max)
        val sb = StringBuilder("https://www.google.com/maps/dir/?api=1&travelmode=walking&destination=").append(c(dest))
        if (wp.isNotEmpty()) sb.append("&waypoints=").append(wp.joinToString("%7C") { c(it) })
        return sb.toString()
    }

}

/** D8: the reference values of the way back. They are SETTINGS (Advanced); these are only their defaults. */
class ReturnParams(
    /** The next point is reached within this radius (m), never less than the current accuracy. */
    val advanceM: Double = 15.0,
    /** Light simplification tolerance (m) of the reversed line. */
    val simplifyM: Double = 5.0,
    /** Fix interval of the lease while the arrow screen is open. */
    val fixIntervalMs: Long = 5_000L,
    /** "You are N m away from the path" is said from this distance (m), never less than the accuracy. */
    val offPathM: Double = 30.0,
    /** At most this many waypoints in a directions link. */
    val maxWaypoints: Int = 9,
    /** How many points further the target may jump when the user skipped some. */
    val lookahead: Int = 4,
)
