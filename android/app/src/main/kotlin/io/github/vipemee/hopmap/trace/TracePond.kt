package io.github.vipemee.hopmap.trace

import io.github.vipemee.hopmap.days.ActivityStyle
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * UI-A3b: the viewer's pond look for My trace (hopmap-viewer src/trace-render.mjs `addHopTrace`, design item D3), pure and
 * unit-tested; the map code only hands the JSON to MapLibre.
 * - a LILY PAD per point, fading with age (oldest faint, newest full), in the pad colours of the user's animal;
 * - ONE bigger pad per stay (TraceDesign.stays), never a pile of pads;
 * - a dashed HOP ARC between two successive pads (viewer `hopArc`: a quadratic curve bulging north, height 0.28 x the hop),
 *   coloured by the activity of the hop with the shared U3 palette (ActivityStyle, the same table as the viewer's
 *   activity-style.mjs), fading with age like the pads;
 * - no arc across a gap (TraceDesign.gaps): the grey long dash of TraceGeometry stays there.
 * The animal hops from pad to pad: [TraceHop] gives the next pad, [arcPoint] the path of the jump.
 */
object TracePond {

    /** Pad fill and pad stroke of each animal, in the order of AnimalStyles.STYLES (viewer DEVICE_STYLES `pad` and `stroke`). */
    val PAD_FILL = listOf("#5fae7a", "#e3b95f", "#82b6da", "#cb96e2", "#eba194", "#7fd3c8", "#eda9c8", "#a9b8c6")
    val PAD_STROKE = listOf("#1d6b42", "#8a5a07", "#1f5f8b", "#6d2f8c", "#9a3426", "#16786d", "#9c3d6c", "#3f5266")

    /** Age buckets of the arcs (viewer BUCKETS): one line feature per activity colour and bucket. */
    const val BUCKETS = 6

    /** Bulge of a hop arc, as a share of the hop length (viewer `hopArc`). */
    const val BULGE = 0.28

    /**
     * A pad: [first]..[last] are the indices (in the point list) it stands for (one point, or a whole stay); [lat], [lon] its
     * centre; [t0]..[t1] the time it covers; [gapBefore] = a data hole comes before it (no arc, the grey dash instead);
     * [activity] = the activity word of the hop that lands on it ("walk", "vehicle", or null when unknown or still).
     */
    class Pad(
        val lat: Double, val lon: Double, val first: Int, val last: Int, val stay: Boolean,
        val t0: Long, val t1: Long, val gapBefore: Boolean, val activity: String?,
    )

    /** The point's movement word (stored `movement`: walking, vehicle, stopped) or the mode of its trip (OF-A7) as an activity of the U3 palette; null = no activity. */
    fun activityOfMovement(m: String?): String? = when (m) {
        "walking" -> "walk"
        else -> m?.takeIf { it in ActivityStyle.pickerModes }
    }

    /**
     * The pads of [pts] (time order): one per point, one per stay. [motions] = the stored movement word of each point (null
     * when absent; a missing word carries the previous one on, as the viewer's motionsOf).
     */
    fun pads(pts: List<TraceDesign.Pt>, motions: List<String?>, gaps: List<TraceDesign.Gap>, stays: List<TraceDesign.Stay>): List<Pad> {
        val gapAt = HashSet<Int>(); gaps.forEach { gapAt.add(it.i) }
        val stayAt = HashMap<Int, TraceDesign.Stay>(); stays.forEach { stayAt[it.from] = it }
        val carried = arrayOfNulls<String>(pts.size)
        var prev: String? = null
        for (i in pts.indices) { motions.getOrNull(i)?.takeIf { it.isNotEmpty() }?.let { prev = it }; carried[i] = prev }
        val out = ArrayList<Pad>(pts.size)
        var i = 0
        while (i < pts.size) {
            val s = stayAt[i]
            if (s != null) {
                out.add(Pad(s.lat, s.lon, s.from, s.to, true, s.t0Ms, s.t1Ms, i in gapAt, activityOfMovement(carried[i])))
                i = s.to + 1
            } else {
                val p = pts[i]
                out.add(Pad(p.lat, p.lon, i, i, false, p.tMs, max(p.tMs, p.untilMs), i in gapAt, activityOfMovement(carried[i])))
                i++
            }
        }
        return out
    }

    /**
     * UI-A3b-8B (owner 2026-12-18): the pads My trace opens on = the LAST HOURS OF MOVEMENT. The last moving pad (not a stay) and
     * every pad up to [windowMs] before it, plus what follows it (the final stay, however long). A trace that ends with a stay of
     * several days thus opens on the walk or the drive that led there, not on one lone pad. Without any moving pad: the last pad.
     * Empty when there is no pad.
     */
    fun lastMovementRange(pads: List<Pad>, windowMs: Long): IntRange {
        if (pads.isEmpty()) return IntRange.EMPTY
        val last = pads.size - 1
        val move = (last downTo 0).firstOrNull { !pads[it].stay } ?: return last..last
        val from = pads[move].t1 - max(0L, windowMs)
        var k = move
        while (k > 0 && pads[k - 1].t1 >= from) k--
        return k..last
    }

    /**
     * Camera frame (centre lat, centre lon, half height, half width in degrees) of pads [r], never narrower than [minWidthM]
     * (the trace minimum width setting); null for an empty range.
     */
    fun frame(pads: List<Pad>, r: IntRange, minWidthM: Double): DoubleArray? {
        if (r.isEmpty()) return null
        var minLat = Double.MAX_VALUE; var maxLat = -Double.MAX_VALUE
        var minLon = Double.MAX_VALUE; var maxLon = -Double.MAX_VALUE
        for (k in r) { val p = pads[k]; minLat = min(minLat, p.lat); maxLat = max(maxLat, p.lat); minLon = min(minLon, p.lon); maxLon = max(maxLon, p.lon) }
        val cLat = (minLat + maxLat) / 2
        val cLon = (minLon + maxLon) / 2
        val span = minWidthM / 111_320.0
        return doubleArrayOf(cLat, cLon, max((maxLat - minLat) / 2, span / 2), max((maxLon - minLon) / 2, span / 2 / cos(Math.toRadians(cLat)).coerceAtLeast(0.01)))
    }

    /** For each point index, the index of its pad (every point belongs to exactly one pad). */
    fun padOfPoint(nPts: Int, pads: List<Pad>): IntArray {
        val out = IntArray(nPts) { -1 }
        for ((k, p) in pads.withIndex()) for (i in p.first..min(p.last, nPts - 1)) out[i] = k
        return out
    }

    /** Age of pad [k] among [n]: 0 = oldest, 1 = newest (viewer `fade`). */
    fun fade(k: Int, n: Int): Double = if (n > 1) k.toDouble() / (n - 1) else 1.0

    /** Age bucket 0..BUCKETS-1 of the arc landing on pad [k] (viewer: by the index of the arc's end). */
    fun bucket(k: Int, n: Int): Int = min(BUCKETS - 1, ((k - 1).coerceAtLeast(0).toDouble() / max(1, n - 1) * BUCKETS).toInt())

    /** Opacity of an arc bucket (viewer: 0.3 + 0.7 x b / (BUCKETS - 1)). */
    fun bucketOpacity(b: Int): Double = 0.3 + 0.7 * b / (BUCKETS - 1)

    /**
     * The point at [t] (0..1) on the hop arc from a to b: quadratic Bezier through a control point that bulges north (east for
     * a north-south hop) by [BULGE] x the hop length (viewer `hopArc`). Returns (lat, lon).
     */
    fun arcPoint(aLat: Double, aLon: Double, bLat: Double, bLon: Double, t: Double): DoubleArray {
        val k = cos(Math.toRadians((aLat + bLat) / 2)).let { if (it == 0.0) 1.0 else it } // lon degrees to the scale of lat
        val dx = (bLon - aLon) * k
        val dy = bLat - aLat
        val len = hypot(dx, dy)
        val u = 1 - t
        if (len == 0.0) return doubleArrayOf(aLat + (bLat - aLat) * t, aLon + (bLon - aLon) * t)
        var px = -dy / len
        var py = dx / len
        if (py < 0 || (py == 0.0 && px < 0)) { px = -px; py = -py }
        val h = BULGE * len
        val cLat = (aLat + bLat) / 2 + py * h
        val cLon = (aLon + bLon) / 2 + (px * h) / k
        return doubleArrayOf(u * u * aLat + 2 * u * t * cLat + t * t * bLat, u * u * aLon + 2 * u * t * cLon + t * t * bLon)
    }

    /** [n] + 1 samples (lat, lon) of the hop arc from a to b, ends included (viewer `hopArc(a, b, n)`). */
    fun arc(aLat: Double, aLon: Double, bLat: Double, bLon: Double, n: Int): List<DoubleArray> {
        val m = max(1, n)
        return (0..m).map { arcPoint(aLat, aLon, bLat, bLon, it.toDouble() / m) }
    }

    /** Samples per arc so that all arcs together stay under [vertexBudget] vertices: 10 (viewer, small traces) down to 1 (a straight hop). */
    fun samplesPerArc(arcCount: Int, vertexBudget: Int): Int = if (arcCount <= 0) 10 else (vertexBudget / arcCount - 1).coerceIn(1, 10)

    /** Colour (#rrggbb) of a hop by activity, from the shared U3 palette, light map theme; no activity = the palette's Other. */
    fun arcColor(activity: String?): String = hex(ActivityStyle.color(activity, false))

    private fun hex(argb: Int): String = String.format(java.util.Locale.ROOT, "#%06x", argb and 0xFFFFFF)

    /** The pads as GeoJSON: one Point feature per pad with `i` (pad index), `o` (age opacity 0..1) and `s` (1 for a stay). */
    fun padsJson(pads: List<Pad>): String {
        if (pads.isEmpty()) return TraceGeometry.EMPTY
        val sb = StringBuilder(pads.size * 90 + 60)
        sb.append("""{"type":"FeatureCollection","features":[""")
        for ((k, p) in pads.withIndex()) {
            if (k > 0) sb.append(',')
            sb.append("""{"type":"Feature","properties":{"i":""").append(k)
                .append(""","o":""").append(Math.round(fade(k, pads.size) * 100) / 100.0)
                .append(""","s":""").append(if (p.stay) 1 else 0)
                .append("""},"geometry":{"type":"Point","coordinates":[""")
            fixed6(sb, p.lon); sb.append(','); fixed6(sb, p.lat); sb.append("]}}")
        }
        return sb.append("]}").toString()
    }

    /**
     * The hop arcs as GeoJSON: one MultiLineString feature per (colour, age bucket) with `c` (colour) and `o` (opacity), so the
     * map has a handful of features whatever the trace length. No arc lands on a pad that follows a gap.
     */
    fun arcsJson(pads: List<Pad>, samples: Int): String {
        if (pads.size < 2) return TraceGeometry.EMPTY
        val groups = LinkedHashMap<String, StringBuilder>()
        for (k in 1 until pads.size) {
            val b = pads[k]
            if (b.gapBefore) continue
            val a = pads[k - 1]
            val key = arcColor(b.activity) + "|" + bucket(k, pads.size)
            val sb = groups.getOrPut(key) { StringBuilder() }
            if (sb.isNotEmpty()) sb.append(',')
            sb.append('[')
            for ((j, q) in arc(a.lat, a.lon, b.lat, b.lon, samples).withIndex()) {
                if (j > 0) sb.append(',')
                sb.append('['); fixed6(sb, q[1]); sb.append(','); fixed6(sb, q[0]); sb.append(']')
            }
            sb.append(']')
        }
        if (groups.isEmpty()) return TraceGeometry.EMPTY
        val out = StringBuilder(groups.values.sumOf { it.length } + groups.size * 120 + 60)
        out.append("""{"type":"FeatureCollection","features":[""")
        var first = true
        for ((key, coords) in groups) {
            val (c, bs) = key.split('|')
            if (!first) out.append(',')
            first = false
            out.append("""{"type":"Feature","properties":{"c":"""").append(c).append("""","o":""")
                .append(Math.round(bucketOpacity(bs.toInt()) * 100) / 100.0)
                .append("""},"geometry":{"type":"MultiLineString","coordinates":[""").append(coords).append("]}}")
        }
        return out.append("]}").toString()
    }

    private fun fixed6(sb: StringBuilder, v: Double) {
        var n = Math.round(v * 1_000_000.0)
        if (n < 0) { sb.append('-'); n = -n }
        sb.append(n / 1_000_000).append('.')
        val s = (n % 1_000_000).toString()
        for (i in s.length until 6) sb.append('0')
        sb.append(s)
    }
}
