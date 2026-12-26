package io.github.vipemee.hopmap.trace

import io.github.vipemee.hopmap.util.Geo
import org.json.JSONArray
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Geometry of the "My trace" screen, computed off the main thread (pure: no map, no UI).
 *
 * F4-2: the whole trace is drawn as a SIMPLIFIED line (Douglas-Peucker, tolerance in metres, with a
 * cap on the number of points) when zoomed out; the full detail line is only a second source shown
 * when zoomed in. The heat segments (density per cell) are computed on the simplified cluster points.
 * Every threshold is a user setting passed in [Params] (AGENTS.md rule).
 */
object TraceGeometry {

    /** A position of the trace: [acc] is the accuracy radius in metres. */
    /** UI-A3b: [row] = the index of the row in TraceData (-1 when not from rows), [motion] = the stored movement word (or null). */
    class P(val lat: Double, val lon: Double, val acc: Double, val t: Long = 0L, val until: Long = 0L, val row: Int = -1, val motion: String? = null)

    class Params(
        /** Douglas-Peucker tolerance (m) of the line drawn when zoomed out. */
        val toleranceM: Double,
        /** Most points kept in the simplified line (the tolerance grows until it fits). */
        val maxPoints: Int,
        /** Most points (the newest) of the detail line shown when zoomed in. */
        val detailMaxPoints: Int,
        /** Minimum visible width (m) of the initial camera. */
        val minWidthM: Double,
        /** UI-A3: gaps and stays (null = one line through everything, as before). */
        val design: TraceDesign.Params? = null,
        /** UI-A3b: most vertices of all the hop arcs together (the samples per arc shrink on long traces, down to a straight hop). */
        val arcVertexBudget: Int = 40_000,
        /** UI-A3b-8B: the screen opens on the last movement: this long before the last moving pad (Advanced setting). */
        val openWindowMs: Long = 3 * 3_600_000L,
        /** OF-A7: the effective activity at a time (the trip's mode, or "stopped"); null = unknown, the point's own movement word is used. */
        val activityAt: ((Long) -> String?)? = null,
    )

    class Result(
        /** Heat segments (FeatureCollection, property "a" = opacity 0..1). */
        val segmentsJson: String,
        /** Simplified line over the whole trace (LineString feature or empty collection). */
        val lineJson: String,
        /** Detail line of the newest points (shown when zoomed in). */
        val detailJson: String,
        val cLat: Double,
        val cLon: Double,
        val latHalf: Double,
        val lonHalf: Double,
        val firstLat: Double,
        val firstLon: Double,
        /** Positions of the trace. */
        val pointCount: Int,
        /** Points of the simplified line. */
        val lineCount: Int,
        /** Heat segments. */
        val segmentCount: Int,
        /** UI-A3: MultiLineString of the grey dashed gap lines, and the stay markers (points). */
        val gapsJson: String = EMPTY,
        val staysJson: String = EMPTY,
        /** UI-A3b: the pond (TracePond): pads (one per point, one per stay) and the dashed hop arcs coloured by activity. */
        val padsJson: String = EMPTY,
        val arcsJson: String = EMPTY,
        val pads: List<TracePond.Pad> = emptyList(),
        /** For each pad, the TraceData row of its first point (-1 when the points did not come from rows). */
        val padRow: IntArray = IntArray(0),
        /** For each TraceData row, the index of its pad (-1 for an event or a row past the end). */
        val padOfRow: IntArray = IntArray(0),
        /** UI-A3b-8B: camera frame of the last movement (centre lat, centre lon, half height, half width), null without pads. */
        val openFrame: DoubleArray? = null,
    )

    /** Positions of a GeoJSON feature array in order; events (null geometry) are skipped. */
    fun extract(points: JSONArray): List<P> {
        val out = ArrayList<P>(points.length())
        for (i in 0 until points.length()) {
            val f = points.optJSONObject(i) ?: continue
            if (f.isNull("geometry")) continue // trace event (wake-up, movement change...), not a position
            val c = f.getJSONObject("geometry").getJSONArray("coordinates")
            val acc = f.optJSONObject("properties")?.optDouble("accuracy_m", Double.NaN)?.takeIf { !it.isNaN() } ?: 50.0
            out.add(P(c.getDouble(1), c.getDouble(0), acc))
        }
        return out
    }

    /** Douglas-Peucker on a local planar projection; first and last points are always kept. Iterative (no recursion depth issue). */
    fun simplify(pts: List<P>, toleranceM: Double): List<P> {
        val n = pts.size
        if (n <= 2 || toleranceM <= 0.0) return pts
        val lat0 = pts[0].lat
        val kx = 111_320.0 * cos(Math.toRadians(lat0))
        val ky = 110_540.0
        val x = DoubleArray(n) { pts[it].lon * kx }
        val y = DoubleArray(n) { pts[it].lat * ky }
        val keep = BooleanArray(n)
        keep[0] = true
        keep[n - 1] = true
        val stack = ArrayDeque<IntArray>()
        stack.addLast(intArrayOf(0, n - 1))
        while (stack.isNotEmpty()) {
            val (a, b) = stack.removeLast()
            if (b <= a + 1) continue
            var maxD = -1.0
            var idx = -1
            val dx = x[b] - x[a]
            val dy = y[b] - y[a]
            val len = hypot(dx, dy)
            for (i in a + 1 until b) {
                val d = if (len == 0.0) hypot(x[i] - x[a], y[i] - y[a])
                else abs(dy * (x[i] - x[a]) - dx * (y[i] - y[a])) / len
                if (d > maxD) { maxD = d; idx = i }
            }
            if (maxD > toleranceM && idx > 0) {
                keep[idx] = true
                stack.addLast(intArrayOf(a, idx))
                stack.addLast(intArrayOf(idx, b))
            }
        }
        val out = ArrayList<P>()
        for (i in 0 until n) if (keep[i]) out.add(pts[i])
        return out
    }

    /** [simplify] with a growing tolerance until at most [maxPoints] remain. */
    fun simplifyCapped(pts: List<P>, toleranceM: Double, maxPoints: Int): List<P> {
        var tol = max(toleranceM, 0.0)
        var out = simplify(pts, tol)
        var guard = 0
        while (out.size > max(maxPoints, 2) && guard++ < 24) {
            tol = if (tol <= 0.0) 1.0 else tol * 1.6
            out = simplify(pts, tol)
        }
        return out
    }

    /** Cluster of adjacent points within the accuracy circle -> first + last (static stops do not skew the heat). */
    fun clusterStops(pts: List<P>): List<P> {
        if (pts.isEmpty()) return pts
        val filtered = ArrayList<P>()
        var first = pts[0]
        var last = pts[0]
        for (i in 1 until pts.size) {
            val p = pts[i]
            val acc = maxOf(first.acc, p.acc, 20.0)
            if (Geo.distanceM(first.lat, first.lon, p.lat, p.lon) <= acc) {
                last = p
            } else {
                filtered.add(first)
                if (last !== first) filtered.add(last)
                first = p
                last = p
            }
        }
        filtered.add(first)
        if (last !== first) filtered.add(last)
        return filtered
    }

    private const val CELL = 0.005 // ~500 m

    private fun rasterize(a: P, b: P): List<Long> {
        val out = LinkedHashSet<Long>()
        val d = Geo.distanceM(a.lat, a.lon, b.lat, b.lon)
        val steps = max(1, (d / (CELL * 111000.0) * 2).toInt())
        for (s in 0..steps) {
            val t = s.toDouble() / steps
            val lat = a.lat + (b.lat - a.lat) * t
            val lon = a.lon + (b.lon - a.lon) * t
            out.add(((lat / CELL).toInt().toLong() shl 32) xor ((lon / CELL).toInt().toLong() and 0xffffffffL))
        }
        return out.toList()
    }

    /** Appends `[lon,lat]` with 6 decimals (about 0.1 m) without String.format (slow on a phone). */
    private fun appendCoord(sb: StringBuilder, p: P) {
        sb.append('['); appendFixed6(sb, p.lon); sb.append(','); appendFixed6(sb, p.lat); sb.append(']')
    }

    private fun appendFixed6(sb: StringBuilder, v: Double) {
        var n = Math.round(v * 1_000_000.0)
        if (n < 0) { sb.append('-'); n = -n }
        sb.append(n / 1_000_000)
        sb.append('.')
        val s = (n % 1_000_000).toInt().toString()
        for (i in s.length until 6) sb.append('0')
        sb.append(s)
    }

    private fun lineJson(pts: List<P>): String =
        if (pts.size > 1) {
            val sb = StringBuilder(pts.size * 24 + 100)
            sb.append("""{"type":"Feature","properties":{},"geometry":{"type":"LineString","coordinates":[""")
            for (i in pts.indices) { if (i > 0) sb.append(','); appendCoord(sb, pts[i]) }
            sb.append("]}}").toString()
        } else {
            EMPTY
        }

    /** UI-A3: the runs as ONE MultiLineString feature (a run of one point draws nothing). */
    private fun linesJson(runs: List<List<P>>): String {
        val drawn = runs.filter { it.size > 1 }
        if (drawn.isEmpty()) return EMPTY
        val sb = StringBuilder(drawn.sumOf { it.size } * 24 + 100)
        sb.append("""{"type":"Feature","properties":{},"geometry":{"type":"MultiLineString","coordinates":[""")
        for ((k, r) in drawn.withIndex()) {
            if (k > 0) sb.append(',')
            sb.append('[')
            for (i in r.indices) { if (i > 0) sb.append(','); appendCoord(sb, r[i]) }
            sb.append(']')
        }
        return sb.append("]}}").toString()
    }

    /** UI-A3: the line across each hole (a MultiLineString of two-point lines), drawn grey and dashed. */
    private fun gapsJson(pairs: List<Pair<P, P>>): String {
        if (pairs.isEmpty()) return EMPTY
        val sb = StringBuilder(pairs.size * 60 + 100)
        sb.append("""{"type":"Feature","properties":{},"geometry":{"type":"MultiLineString","coordinates":[""")
        for ((k, pr) in pairs.withIndex()) {
            if (k > 0) sb.append(',')
            sb.append('['); appendCoord(sb, pr.first); sb.append(','); appendCoord(sb, pr.second); sb.append(']')
        }
        return sb.append("]}}").toString()
    }

    /** UI-A3: one point per stay (MultiPoint), the one marker of the place. */
    private fun staysJson(stays: List<TraceDesign.Stay>): String {
        if (stays.isEmpty()) return EMPTY
        val sb = StringBuilder(stays.size * 30 + 100)
        sb.append("""{"type":"Feature","properties":{},"geometry":{"type":"MultiPoint","coordinates":[""")
        for ((k, s) in stays.withIndex()) {
            if (k > 0) sb.append(',')
            appendCoord(sb, P(s.lat, s.lon, 0.0))
        }
        return sb.append("]}}").toString()
    }

    /** [simplify] on every run with one tolerance, grown until at most [maxPoints] remain in all; each run keeps its first and last point. */
    fun simplifyRunsCapped(runs: List<List<P>>, toleranceM: Double, maxPoints: Int): List<List<P>> {
        var tol = max(toleranceM, 0.0)
        var out = runs.map { simplify(it, tol) }
        var guard = 0
        while (out.sumOf { it.size } > max(maxPoints, 2) && guard++ < 24) {
            tol = if (tol <= 0.0) 1.0 else tol * 1.6
            out = runs.map { simplify(it, tol) }
        }
        return out
    }

    const val EMPTY ="""{"type":"FeatureCollection","features":[]}"""

    /** Everything the screen draws. Null when there is no position. */
    fun compute(points: JSONArray, p: Params): Result? = compute(extract(points), p)

    /** Same, from the stored JSON text of the features (no JSON parse; events are skipped). */
    fun compute(data: TraceData, p: Params): Result? {
        val pts = arrayOfNulls<P>(data.rows.size)
        java.util.stream.IntStream.range(0, pts.size).parallel().forEach { i -> 
            val q = TraceFields.position(data.rows[i], i)
            val act = if (q == null || q.t <= 0L) null else p.activityAt?.invoke(q.t)
            pts[i] = if (q == null || act == null) q else P(q.lat, q.lon, q.acc, q.t, q.until, q.row, act)
        }
        return compute(pts.filterNotNull(), p)
    }

    fun compute(pts: List<P>, p: Params): Result? {
        if (pts.isEmpty()) return null
        // UI-A3: the runs the line is drawn in (cut at the gaps, a stay keeps only its two ends); without a design one run, as before.
        var gapsOut = EMPTY
        var staysOut = EMPTY
        var pondGaps: List<TraceDesign.Gap> = emptyList()
        var pondStays: List<TraceDesign.Stay> = emptyList()
        val runs: List<List<P>> = if (p.design == null || pts.any { it.t <= 0L }) listOf(pts) else {
            val dp = pts.map { TraceDesign.Pt(it.lat, it.lon, it.acc, it.t, it.until) }
            val gaps = TraceDesign.gaps(dp, p.design)
            val stays = TraceDesign.stays(dp, gaps, p.design)
            pondGaps = gaps; pondStays = stays
            gapsOut = gapsJson(gaps.map { pts[it.i - 1] to pts[it.i] })
            staysOut = staysJson(stays)
            TraceDesign.runs(pts.size, gaps, stays).map { r -> r.map { pts[it] } }
        }
        // UI-A3b: the pond (pads, one per stay, and the hop arcs between them; no arc across a gap).
        val dpAll = pts.map { TraceDesign.Pt(it.lat, it.lon, it.acc, it.t, it.until) }
        val pads = TracePond.pads(dpAll, pts.map { it.motion }, pondGaps, pondStays)
        val arcCount = (1 until pads.size).count { !pads[it].gapBefore }
        val padsOut = TracePond.padsJson(pads)
        val arcsOut = TracePond.arcsJson(pads, TracePond.samplesPerArc(arcCount, p.arcVertexBudget))
        val padRow = IntArray(pads.size) { pts[pads[it].first].row }
        val maxRow = pts.maxOf { it.row }
        val padOfRow = IntArray(if (maxRow < 0) 0 else maxRow + 1) { -1 }
        for ((k, pd) in pads.withIndex()) for (i in pd.first..pd.last) { val r = pts[i].row; if (r >= 0) padOfRow[r] = k }
        // Heat: cluster the stops, simplify, then density per ~500 m cell (inside a run only: no heat across a hole).
        val heatRuns = runs.map { simplify(clusterStops(it), p.toleranceM) }
        val heatSegs = ArrayList<Pair<P, P>>()
        for (hr in heatRuns) for (i in 0 until hr.size - 1) heatSegs.add(hr[i] to hr[i + 1])
        val cellCount = HashMap<Long, Int>()
        val segCells = ArrayList<List<Long>>()
        for ((a0, b0) in heatSegs) {
            val cells = rasterize(a0, b0)
            segCells.add(cells)
            for (c in cells) cellCount[c] = (cellCount[c] ?: 0) + 1
        }
        val maxCount = cellCount.values.maxOrNull()?.coerceAtLeast(1) ?: 1
        val seg = StringBuilder("""{"type":"FeatureCollection","features":[""")
        for (i in segCells.indices) {
            val segMax = segCells[i].maxOfOrNull { cellCount[it] ?: 0 } ?: 0
            val t = segMax.toDouble() / maxCount
            val a = (50 + 205 * t).coerceIn(50.0, 255.0) / 255.0 // 50 semi-transparent -> 255 opaque
            if (i > 0) seg.append(',')
            seg.append("""{"type":"Feature","properties":{"a":""").append(Math.round(a * 1000) / 1000.0)
                .append("""},"geometry":{"type":"LineString","coordinates":[""")
            appendCoord(seg, heatSegs[i].first); seg.append(','); appendCoord(seg, heatSegs[i].second); seg.append("]}}")
        }
        seg.append("]}")

        // The simplified line: every run keeps its first and its last real fix (so the last fix before a hole is never dropped).
        val simpleRuns = simplifyRunsCapped(runs, p.toleranceM, p.maxPoints)
        // The detail line: the newest points, whole runs from the end.
        val detailRuns = ArrayList<List<P>>()
        var budget = max(p.detailMaxPoints, 2)
        for (r in runs.asReversed()) {
            if (budget <= 0) break
            if (r.size <= budget) { detailRuns.add(0, r); budget -= r.size } else { detailRuns.add(0, r.subList(r.size - budget, r.size)); budget = 0 }
        }

        var minLat = Double.MAX_VALUE; var maxLat = -Double.MAX_VALUE
        var minLon = Double.MAX_VALUE; var maxLon = -Double.MAX_VALUE
        for (q in pts) {
            minLat = min(minLat, q.lat); maxLat = max(maxLat, q.lat)
            minLon = min(minLon, q.lon); maxLon = max(maxLon, q.lon)
        }
        val cLat = (minLat + maxLat) / 2
        val cLon = (minLon + maxLon) / 2
        val minSpanDeg = p.minWidthM / 111320.0
        val latHalf = max((maxLat - minLat) / 2, minSpanDeg / 2)
        val lonHalf = max((maxLon - minLon) / 2, minSpanDeg / 2 / cos(Math.toRadians(cLat)).coerceAtLeast(0.01))
        val first = heatRuns.firstOrNull { it.isNotEmpty() }?.first() ?: pts[0]
        return Result(
            seg.toString(), linesJson(simpleRuns), linesJson(detailRuns), cLat, cLon, latHalf, lonHalf, first.lat, first.lon,
            pts.size, simpleRuns.sumOf { it.size }, segCells.size, gapsOut, staysOut, padsOut, arcsOut, pads, padRow, padOfRow,
            TracePond.frame(pads, TracePond.lastMovementRange(pads, p.openWindowMs), p.minWidthM),
        )
    }
}
