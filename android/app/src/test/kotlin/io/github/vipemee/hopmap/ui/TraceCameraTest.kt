package io.github.vipemee.hopmap.ui

import io.github.vipemee.hopmap.ui.TraceCamera.Move
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** U9 and OF-C3: which camera moves happen, in the order the Map screen really asks for them, and where the camera lands. */
class TraceCameraTest {

    /** A tap on a place, a trip or a period: the screen opens in trace mode, then two background jobs race. */
    @Test fun `the own position drawn before the trace is loaded does not take the place of the trace`() {
        val c = TraceCamera()
        c.openTrace()                              // style ready: showTrace()
        assertFalse(c.allows(Move.FOLLOW_OWN))     // refreshPositions(): the last known position comes first...
        assertTrue(c.allows(Move.FIT_TRACE))       // ...and the trace is still fitted when it is loaded
        c.fitted()
    }

    @Test fun `the own position drawn after the trace does not move the camera`() {
        val c = TraceCamera()
        c.openTrace(); assertTrue(c.allows(Move.FIT_TRACE)); c.fitted()
        repeat(3) { assertFalse(c.allows(Move.FOLLOW_OWN)) } // fresh GPS fix, sync, poll
        assertFalse(c.allows(Move.FIT_TRACE))                // a new point draws the trace again: the camera stays
    }

    @Test fun `after the user moved the map nothing brings it back`() {
        val c = TraceCamera()
        c.openTrace(); c.fitted()
        assertTrue(c.userGesture()); assertFalse(c.userGesture())
        assertFalse(c.allows(Move.FIT_TRACE)); assertFalse(c.allows(Move.FOLLOW_OWN))
    }

    @Test fun `a second opening fits again, leaving for live follows again`() {
        val c = TraceCamera()
        c.openTrace(); c.fitted(); c.userGesture()
        c.openTrace(); assertTrue(c.allows(Move.FIT_TRACE)); c.fitted()
        c.openLive(); assertTrue(c.allows(Move.FOLLOW_OWN)); assertFalse(c.allows(Move.FIT_TRACE))
        c.userGesture(); assertFalse(c.allows(Move.FOLLOW_OWN))
    }

    @Test fun `a move the user asked for is always done, and ends the following`() {
        val c = TraceCamera()
        c.openLive(); assertTrue(c.allows(Move.USER_ASKED)); assertFalse(c.allows(Move.FOLLOW_OWN))
        c.openTrace(); c.fitted(); assertTrue(c.allows(Move.USER_ASKED))
    }

    // --- where the camera lands ---

    private val w = 393.0; private val h = 700.0; private val top = 90.0; private val bottom = 470.0; private val margin = 24.0

    private fun check(lat: Double, lon: Double, latHalf: Double, lonHalf: Double): TraceFit.Camera {
        val c = TraceFit.camera(lat, lon, latHalf, lonHalf, w, h, top, bottom, margin)!!
        val nw = TraceFit.screen(c, lat + latHalf, lon - lonHalf, w, h)
        val se = TraceFit.screen(c, lat - latHalf, lon + lonHalf, w, h)
        val e = 0.01
        assertTrue("left ${nw[0]}", nw[0] >= margin - e); assertTrue("right ${se[0]}", se[0] <= w - margin + e)
        assertTrue("top ${nw[1]}", nw[1] >= top + margin - e); assertTrue("bottom ${se[1]}", se[1] <= bottom - margin + e)
        return c
    }

    @Test fun `the whole box is inside the free part and fills it`() {
        for ((lat, half) in listOf(10.0 to 0.02, 50.0 to 0.3, -35.0 to 2.0, 65.0 to 5.0)) {
            for (ratio in listOf(0.2, 1.0, 5.0)) {
                val c = check(lat, 20.0, half, half * ratio)
                val nw = TraceFit.screen(c, lat + half, 20.0 - half * ratio, w, h)
                val se = TraceFit.screen(c, lat - half, 20.0 + half * ratio, w, h)
                val used = maxOf((se[0] - nw[0]) / (w - 2 * margin), (se[1] - nw[1]) / (bottom - top - 2 * margin))
                assertEquals("not smaller than needed", 1.0, used, 0.001)
            }
        }
    }

    @Test fun `a place of 150 m gets a close zoom centred in the free part`() {
        val half = 75.0 / 111_320.0
        val c = check(45.0, 5.0, half, half / Math.cos(Math.toRadians(45.0)))
        assertTrue("zoom ${c.zoom}", c.zoom in 15.5..18.0)
        val s = TraceFit.screen(c, 45.0, 5.0, w, h)
        assertEquals(w / 2, s[0], 0.5); assertEquals((top + bottom) / 2, s[1], 0.5)
    }

    @Test fun `one single point has a finite zoom, a map without a size has no answer`() {
        assertEquals(18.0, TraceFit.camera(45.0, 5.0, 0.0, 0.0, w, h, top, bottom, margin)!!.zoom, 0.0)
        assertNull(TraceFit.camera(45.0, 5.0, 0.1, 0.1, 0.0, 0.0, top, bottom, margin))
    }

    // --- the screen itself cannot run here: at least nobody may move the camera without asking ---

    @Test fun `every camera move of the Map goes through the one gate`() {
        val f = listOf("src/main/kotlin", "app/src/main/kotlin").map { File(it, "io/github/vipemee/hopmap/ui/MapActivity.kt") }.first { it.exists() }
        val moves = Regex("""\.(moveCamera|animateCamera|easeCamera)\(|\.cameraPosition\s*=""").findAll(f.readText()).count()
        assertEquals("camera calls in MapActivity (one animated, one direct, both in moveMap)", 2, moves)
    }
}
