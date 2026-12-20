package io.github.vipemee.hopmap.trace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

/** UI-A3: gaps, stays and runs of the trace screen. Invented positions on a local grid (no real places). */
class TraceDesignTest {
    private val p = TraceDesign.Params(
        gapMs = 600_000L, samePlaceM = 100.0, gapLongMs = 12 * 3_600_000L, gapMaxMps = 55.0, gapMinDistM = 200.0,
        stayMinMs = 600_000L, stayMinRadiusM = 30.0, stayMaxRadiusM = 100.0,
    )
    private val min = 60_000L
    /** [eastM] metres east of an invented origin. */
    private fun pt(tMin: Long, eastM: Double, acc: Double = 10.0, untilMin: Long? = null) =
        TraceDesign.Pt(50.0, 4.0 + eastM / (111_320.0 * Math.cos(Math.toRadians(50.0))), acc, tMin * min, (untilMin ?: tMin) * min)

    @Test fun `a time hole with a move is a gap, the same hole at the same place is not`() {
        val moved = listOf(pt(0, 0.0), pt(1, 50.0), pt(30, 5_000.0))
        assertEquals(listOf(2), TraceDesign.gaps(moved, p).map { it.i })
        val same = listOf(pt(0, 0.0), pt(1, 5.0), pt(30, 20.0))
        assertTrue(TraceDesign.gaps(same, p).isEmpty())
        // a long silence (13 h) is a gap even at the same place
        val dead = listOf(pt(0, 0.0), pt(13 * 60, 10.0))
        assertEquals(1, TraceDesign.gaps(dead, p).size)
    }

    @Test fun `a stay kept as one point with a replaced time is a stay and not a hole`() {
        // the point at minute 0 stands for the phone staying there until minute 120; the next point at 125 is 40 m away
        val pts = listOf(pt(0, 0.0, untilMin = 120), pt(125, 40.0))
        assertTrue("no gap: the stay covers the time", TraceDesign.gaps(pts, p).isEmpty())
        val stays = TraceDesign.stays(pts, emptyList(), p)
        assertEquals(1, stays.size)
        assertEquals(0, stays[0].t0Ms)
        assertTrue(stays[0].t1Ms >= 120 * min)
    }

    @Test fun `a pile of points in one place is one stay and the line keeps only its two ends`() {
        val pts = (0..10).map { pt(it * 5L, (it % 3) * 4.0) } + listOf(pt(60, 500.0))
        val gaps = TraceDesign.gaps(pts, p)
        val stays = TraceDesign.stays(pts, gaps, p)
        assertEquals(1, stays.size)
        assertEquals(0, stays[0].from); assertEquals(10, stays[0].to)
        val runs = TraceDesign.runs(pts.size, gaps, stays)
        assertEquals(listOf(listOf(0, 10, 11)), runs)
    }

    @Test fun `runs are cut at a gap and every run keeps its last real fix before the hole`() {
        val pts = listOf(pt(0, 0.0), pt(1, 300.0), pt(2, 600.0), pt(40, 9_000.0), pt(41, 9_300.0))
        val gaps = TraceDesign.gaps(pts, p)
        assertEquals(listOf(3), gaps.map { it.i })
        assertEquals(listOf(listOf(0, 1, 2), listOf(3, 4)), TraceDesign.runs(pts.size, gaps, emptyList()))
    }

    @Test fun `an impossible speed is a gap even without a long time hole`() {
        val pts = listOf(pt(0, 0.0), pt(1, 9_000.0)) // 9 km in 60 s
        assertEquals(1, TraceDesign.gaps(pts, p).size)
    }
}

class TraceHopTest {
    @Test fun `with thirds the left third is previous, the right third is next, the middle is nothing`() {
        val t = 1f / 3f
        assertEquals(-1, TraceHop.zone(100f, 1080f, t)); assertEquals(0, TraceHop.zone(540f, 1080f, t)); assertEquals(1, TraceHop.zone(1000f, 1080f, t))
        assertEquals(0, TraceHop.zone(400f, 1080f, t)); assertEquals(0, TraceHop.zone(700f, 1080f, t))
    }

    @Test fun `UI-A3b default halves the whole map is left or right`() {
        assertEquals(-1, TraceHop.zone(0f, 1080f)); assertEquals(-1, TraceHop.zone(539f, 1080f))
        assertEquals(1, TraceHop.zone(540f, 1080f)); assertEquals(1, TraceHop.zone(1079f, 1080f))
        assertEquals(0, TraceHop.zone(10f, 0f))
    }


    @Test fun `UI-A3b-9A a pad behind the panel is not seen, and the camera centre brings it above the panel`() {
        // map 1440 x 2300 px, free part from 150 (status icons) to 1500 (top of the info panel)
        assertTrue(TraceHop.padSeen(700f, 900f, 1440f, 150f, 1500f, 40f, 120f))
        assertFalse(TraceHop.padSeen(700f, 1700f, 1440f, 150f, 1500f, 40f, 120f))   // behind the panel
        assertFalse(TraceHop.padSeen(700f, 2250f, 1440f, 150f, 1500f, 40f, 120f))   // behind the buttons
        assertFalse(TraceHop.padSeen(700f, 200f, 1440f, 150f, 1500f, 40f, 120f))    // the animal would be under the icons
        assertFalse(TraceHop.padSeen(10f, 900f, 1440f, 150f, 1500f, 40f, 120f))     // at the edge
        assertFalse(TraceHop.padSeen(700f, -300f, 1440f, 150f, 1500f, 40f, 120f))   // off-screen
        // centring on (700, 1700 + 1150 - 825): the pad lands at the middle of the free part (825)
        val c = TraceHop.centreToReveal(700f, 1700f, 2300f, 150f, 1500f)
        assertEquals(700f, c[0], 0.001f); assertEquals(1700f + 1150f - 825f, c[1], 0.001f)
        val y = 1700f - (c[1] - 2300f / 2f) // where the pad is once the camera centre moved to c
        assertTrue(TraceHop.padSeen(700f, y, 1440f, 150f, 1500f, 40f, 120f))
    }

    @Test fun `UI-A3b-11 a redraw keeps the selected pad by time, only a user on the newest pad follows a new one`() {
        val starts = longArrayOf(100, 200, 300, 400)
        val ends = longArrayOf(100, 250, 300, 400)
        assertEquals(1, TraceHop.keepSelection(200, false, starts, ends))           // same trace: same pad
        assertEquals(1, TraceHop.keepSelection(230, false, starts, ends))           // inside a stay span
        // a new point arrived: the user who was three hops back stays there; the one on the newest pad follows
        val s2 = longArrayOf(100, 200, 300, 400, 500); val e2 = longArrayOf(100, 250, 300, 400, 500)
        assertEquals(1, TraceHop.keepSelection(200, false, s2, e2))
        assertEquals(4, TraceHop.keepSelection(400, true, s2, e2))
        // the selected point was merged away (thinning): the last pad that began before it
        assertEquals(2, TraceHop.keepSelection(350, false, starts, ends))
        assertEquals(0, TraceHop.keepSelection(50, false, starts, ends))
        assertEquals(3, TraceHop.keepSelection(null, false, starts, ends))          // nothing selected yet: the newest
        assertEquals(-1, TraceHop.keepSelection(200, false, LongArray(0), LongArray(0)))
    }

    @Test fun `UI-A3b-11 a pan puts the pad in the middle of the free part, whatever the current camera`() {
        // map 2300 px high, free part 150..1500 (middle 825): the pad must sit 325 px above the centre
        val c = TraceHop.centreForPad(50.0, 4.0, 2300f, 150f, 1500f, 0.5)
        assertEquals(50.0 - 325 * 0.5 / 111_320.0, c[0], 1e-12)
        assertEquals(4.0, c[1], 1e-12)
        // free part already centred: the centre is the pad
        assertEquals(50.0, TraceHop.centreForPad(50.0, 4.0, 2000f, 0f, 2000f, 0.5)[0], 1e-12)
    }
    @Test fun `hops stay inside the trace`() {
        assertEquals(4, TraceHop.hop(5, -1, 10)); assertEquals(0, TraceHop.hop(0, -1, 10)); assertEquals(9, TraceHop.hop(9, 1, 10))
        assertEquals(9, TraceHop.hop(-1, -1, 10)); assertEquals(-1, TraceHop.hop(0, 1, 0))
    }
}
