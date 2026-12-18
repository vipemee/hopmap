package io.github.vipemee.hopmap.trace

import io.github.vipemee.hopmap.days.ActivityStyle
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** UI-A3b: the pond look of My trace (pads, hop arcs, prev/next over pads). Invented positions on a local grid (no real places). */
class TracePondTest {
    private val p = TraceDesign.Params(
        gapMs = 600_000L, samePlaceM = 100.0, gapLongMs = 12 * 3_600_000L, gapMaxMps = 55.0, gapMinDistM = 200.0,
        stayMinMs = 600_000L, stayMinRadiusM = 30.0, stayMaxRadiusM = 100.0,
    )
    private val min = 60_000L
    private val kx = 111_320.0 * Math.cos(Math.toRadians(50.0))
    private fun pt(tMin: Long, eastM: Double, acc: Double = 10.0) = TraceDesign.Pt(50.0, 4.0 + eastM / kx, acc, tMin * min, tMin * min)

    private fun pond(pts: List<TraceDesign.Pt>, motions: List<String?> = pts.map { null }): List<TracePond.Pad> {
        val gaps = TraceDesign.gaps(pts, p)
        return TracePond.pads(pts, motions, gaps, TraceDesign.stays(pts, gaps, p))
    }

    @Test fun `the hop arc starts and ends on the pads and bulges north like the viewer`() {
        val a = TracePond.arc(50.0, 4.0, 50.0, 4.01, 10)
        assertEquals(11, a.size)
        assertEquals(50.0, a.first()[0], 1e-12); assertEquals(4.0, a.first()[1], 1e-12)
        assertEquals(50.0, a.last()[0], 1e-12); assertEquals(4.01, a.last()[1], 1e-12)
        val mid = TracePond.arcPoint(50.0, 4.0, 50.0, 4.01, 0.5)
        assertTrue("an east-west hop bulges north", mid[0] > 50.0)
        // viewer hopArc: control point at 0.28 x the length, the curve's middle is half way to it
        val len = 0.01 * Math.cos(Math.toRadians(50.0))
        assertEquals(0.5 * TracePond.BULGE * len, mid[0] - 50.0, 1e-9)
        assertEquals(4.005, mid[1], 1e-9)
        // the same arc whichever way the frog hops (north side in both directions)
        assertTrue(TracePond.arcPoint(50.0, 4.01, 50.0, 4.0, 0.5)[0] > 50.0)
        // a north-south hop bulges east; a hop of zero length stays on the pad
        assertTrue(TracePond.arcPoint(50.0, 4.0, 50.01, 4.0, 0.5)[1] > 4.0)
        assertArrayEquals(doubleArrayOf(50.0, 4.0), TracePond.arcPoint(50.0, 4.0, 50.0, 4.0, 0.3), 1e-12)
    }

    @Test fun `one pad per point, one pad per stay, and every point knows its pad`() {
        // walk, then 30 min in one place (a stay of 4 points), then walk on
        val pts = listOf(pt(0, 0.0), pt(1, 80.0), pt(2, 160.0), pt(12, 162.0), pt(22, 158.0), pt(32, 161.0), pt(33, 240.0), pt(34, 320.0))
        val pads = pond(pts)
        assertEquals(5, pads.size)
        val stay = pads[2]
        assertTrue(stay.stay); assertEquals(2, stay.first); assertEquals(5, stay.last)
        assertEquals(2 * min, stay.t0); assertEquals(32 * min, stay.t1)
        assertEquals(listOf(0, 1, 2, 2, 2, 2, 3, 4), TracePond.padOfPoint(pts.size, pads).toList())
        assertFalse(pads.any { it.gapBefore })
    }

    @Test fun `prev and next walk over pads, a stay is one hop and a gap is hopped across`() {
        // a gap (5 km after 30 min) between pad 1 and pad 2, and a stay after it
        val pts = listOf(pt(0, 0.0), pt(1, 80.0), pt(31, 5_000.0), pt(41, 5_002.0), pt(51, 4_999.0), pt(52, 5_080.0))
        val pads = pond(pts)
        assertEquals(4, pads.size)
        assertTrue(pads[2].gapBefore); assertTrue(pads[2].stay)
        val n = pads.size
        // from the newest pad, back over the stay (ONE hop), across the gap, to the first pad
        var k = TraceHop.hop(-1, -1, n); assertEquals(3, k)
        k = TraceHop.hop(k, -1, n); assertEquals(2, k)
        k = TraceHop.hop(k, -1, n); assertEquals(1, k)
        k = TraceHop.hop(k, -1, n); assertEquals(0, k)
        assertEquals(0, TraceHop.hop(k, -1, n))
        assertEquals(1, TraceHop.hop(0, 1, n))
    }

    @Test fun `no arc across a gap, arcs coloured by activity and grouped by age`() {
        val pts = listOf(pt(0, 0.0), pt(1, 80.0), pt(2, 160.0), pt(40, 9_000.0), pt(41, 9_080.0))
        val motions = listOf("walking", null, "walking", "vehicle", null)
        val pads = pond(pts, motions)
        assertEquals(5, pads.size)
        assertTrue(pads[3].gapBefore)
        assertEquals("walk", pads[1].activity) // a missing word carries the previous one on
        assertEquals("vehicle", pads[4].activity)
        val json = TracePond.arcsJson(pads, 4)
        // 3 arcs (1, 2 and 4; none lands on 3 after the gap), 5 samples each
        assertEquals(3, json.split("[[[").size - 1 + json.split("]],[[").size - 1)
        assertTrue(json.contains(TracePond.arcColor("walk")))
        assertTrue(json.contains(TracePond.arcColor("vehicle")))
        assertEquals(String.format(java.util.Locale.ROOT, "#%06x", ActivityStyle.color("walk", false) and 0xFFFFFF), TracePond.arcColor("walk"))
        assertEquals(TracePond.arcColor("other"), TracePond.arcColor(null)) // still or unknown: the palette's Other, never invented
        assertEquals("walk", TracePond.activityOfMovement("walking")); assertEquals(null, TracePond.activityOfMovement("stopped"))
    }

    @Test fun `pads fade with age and the arc budget shrinks the samples on long traces`() {
        assertEquals(0.0, TracePond.fade(0, 5), 1e-12); assertEquals(1.0, TracePond.fade(4, 5), 1e-12); assertEquals(1.0, TracePond.fade(0, 1), 1e-12)
        assertEquals(0, TracePond.bucket(1, 100)); assertEquals(TracePond.BUCKETS - 1, TracePond.bucket(99, 100))
        assertEquals(0.3, TracePond.bucketOpacity(0), 1e-12); assertEquals(1.0, TracePond.bucketOpacity(TracePond.BUCKETS - 1), 1e-12)
        assertEquals(10, TracePond.samplesPerArc(100, 40_000))
        assertEquals(1, TracePond.samplesPerArc(24_000, 40_000))
        assertEquals(3, TracePond.samplesPerArc(10_000, 40_000))
        val pads = pond(listOf(pt(0, 0.0), pt(1, 80.0), pt(2, 160.0)))
        val json = TracePond.padsJson(pads)
        assertTrue(json.contains(""""i":0,"o":0.0,"s":0""")); assertTrue(json.contains(""""i":2,"o":1.0,"s":0"""))
    }

    @Test fun `the geometry gives each stored row its pad and each pad its first row`() {
        val rows = listOf(
            feat(0, 0.0, "walking"), """{"type":"Feature","geometry":null,"properties":{"event":"wake"}}""",
            feat(1, 80.0, "walking"), feat(2, 160.0, null), feat(12, 162.0, null), feat(22, 158.0, null), feat(33, 240.0, "walking"),
        )
        val r = TraceGeometry.compute(TraceData(rows), TraceGeometry.Params(5.0, 4000, 8000, 300.0, p))!!
        assertEquals(4, r.pads.size)
        assertEquals(listOf(0, 2, 3, 6), r.padRow.toList())
        assertEquals(listOf(0, -1, 1, 2, 2, 2, 3), r.padOfRow.toList())
        assertTrue(r.arcsJson.contains("MultiLineString")); assertTrue(r.padsJson.contains(""""s":1"""))
    }

    @Test fun `UI-A3b-8B the screen opens on the last hours of movement, skipping a long final stay, never narrower than the minimum width`() {
        val h = 3_600_000L
        val t = 1_700_000_000_000L
        fun pad(lat: Double, lon: Double, t0: Long, t1: Long = t0, stay: Boolean = false) = TracePond.Pad(lat, lon, 0, 0, stay, t0, t1, false, null)
        val pads = listOf(
            pad(50.0, 4.0, t),                    // a morning walk, long before
            pad(50.9, 4.9, t + 2 * h, t + 4 * h, stay = true),
            pad(50.1, 4.1, t + 6 * h), pad(50.2, 4.2, t + 7 * h), pad(50.3, 4.3, t + 8 * h), // the last walk
            pad(50.3, 4.3, t + 8 * h, t + 6 * 24 * h, stay = true),                              // then six days in one place
        )
        // 3 hours before the last move (t + 8 h): the pads from t + 5 h on, the final stay included
        assertEquals(2..5, TracePond.lastMovementRange(pads, 3 * h))
        assertEquals(4..5, TracePond.lastMovementRange(pads, 0L))
        assertEquals(0..5, TracePond.lastMovementRange(pads, 24 * h))
        // only stays: the last pad; nothing: empty
        assertEquals(1..1, TracePond.lastMovementRange(listOf(pads[1], pads[5]), 3 * h))
        assertTrue(TracePond.lastMovementRange(emptyList(), 3 * h).isEmpty())
        val f = TracePond.frame(pads, 2..5, 300.0)!!
        assertEquals(50.2, f[0], 1e-9); assertEquals(4.2, f[1], 1e-9); assertEquals(0.1, f[2], 1e-9); assertEquals(0.1, f[3], 1e-9)
        val one = TracePond.frame(pads, 5..5, 300.0)!!
        assertEquals(300.0 / 111_320.0 / 2, one[2], 1e-12)
        assertEquals(null, TracePond.frame(pads, IntRange.EMPTY, 300.0))
        // the geometry hands the screen this frame
        val rows = listOf(feat(0, 0.0, "walking"), feat(1, 80.0, "walking"))
        assertTrue(TraceGeometry.compute(TraceData(rows), TraceGeometry.Params(5.0, 4000, 8000, 300.0, p))!!.openFrame != null)
    }

    private fun feat(tMin: Long, eastM: Double, mv: String?): String {
        val ts = java.time.Instant.ofEpochMilli(1_700_000_000_000L + tMin * min).toString()
        val lon = 4.0 + eastM / kx
        return """{"type":"Feature","geometry":{"type":"Point","coordinates":[$lon,50.0]},"properties":{"timestamp":"$ts","accuracy_m":10.0""" +
            (if (mv != null) ""","movement":"$mv"""" else "") + "}}"
    }
}
