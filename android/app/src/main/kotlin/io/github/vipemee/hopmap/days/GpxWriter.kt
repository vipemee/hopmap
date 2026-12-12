package io.github.vipemee.hopmap.days

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * D4: GPX 1.1 of trips (docs/DAYS.md section 7). Pure, unit-tested.
 * One `<trk>` per trip in time order; one `<trkseg>` per continuous part: a flagged gap, or any silence longer
 * than [DayParams.hardGapS], ends the segment and starts a new one, points are never joined across a gap.
 * Points come from the FILTERED trace only; `<time>` is UTC; `<ele>` only when the point has one; coordinates
 * are rounded to 6 decimals; no extension, no account data.
 */
object GpxWriter {

    class Track(val name: String, val segments: List<List<Fix>>)

    private val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).withZone(ZoneId.of("UTC"))
    private val NAME_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.US)

    /** Splits the points of [fixes] (time order) into continuous parts. */
    fun segments(fixes: List<Fix>, hardGapS: Long): List<List<Fix>> {
        val out = ArrayList<List<Fix>>()
        var cur = ArrayList<Fix>()
        for ((i, f) in fixes.withIndex()) {
            val gap = i > 0 && (f.gapReason != null || (f.t - fixes[i - 1].t) / 1000 > hardGapS)
            if (gap && cur.isNotEmpty()) { out.add(cur); cur = ArrayList() }
            cur.add(f)
        }
        if (cur.isNotEmpty()) out.add(cur)
        return out
    }

    /** "Walk 2026-12-11 08:42": the effective mode and the LOCAL start time. */
    fun trackName(modeLabel: String, startMs: Long, zone: ZoneId): String =
        modeLabel + " " + NAME_TIME.format(Instant.ofEpochMilli(startMs).atZone(zone))

    fun write(tracks: List<Track>, withTime: Boolean = true): String {
        val sb = StringBuilder(4096)
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        sb.append("<gpx version=\"1.1\" creator=\"HopMap\" xmlns=\"http://www.topografix.com/GPX/1/1\" ")
        sb.append("xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" ")
        sb.append("xsi:schemaLocation=\"http://www.topografix.com/GPX/1/1 http://www.topografix.com/GPX/1/1/gpx.xsd\">\n")
        for (t in tracks) {
            if (t.segments.all { it.isEmpty() }) continue
            sb.append("  <trk>\n    <name>").append(escape(t.name)).append("</name>\n")
            for (seg in t.segments) {
                if (seg.isEmpty()) continue
                sb.append("    <trkseg>\n")
                for (f in seg) {
                    sb.append("      <trkpt lat=\"").append(fixed6(f.lat)).append("\" lon=\"").append(fixed6(f.lon)).append("\">")
                    if (f.ele != null) sb.append("<ele>").append(String.format(Locale.US, "%.1f", f.ele)).append("</ele>")
                    if (withTime) sb.append("<time>").append(TIME.format(Instant.ofEpochMilli(f.t))).append("</time>")
                    sb.append("</trkpt>\n")
                }
                sb.append("    </trkseg>\n")
            }
            sb.append("  </trk>\n")
        }
        sb.append("</gpx>\n")
        return sb.toString()
    }

    private fun fixed6(v: Double): String = String.format(Locale.US, "%.6f", v)

    fun escape(s: String): String = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&apos;")
}
