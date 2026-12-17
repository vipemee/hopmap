package io.github.vipemee.hopmap.days

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/** F4: a brisk walk is not a bike when the step counter is silent, and a GPS excursion does not inflate a walk. Synthetic trips only. */
class F4GuessTest {
    private val utc: ZoneId = ZoneId.of("UTC")
    private val p = DayParams()
    private val now = java.time.Instant.parse("2027-01-01T00:00:00Z").toEpochMilli()

    private fun trips(s: Sim): List<Trip> =
        DayBuilder.build(s.fixes, p, utc, PlaceTable(emptyList(), p.stayRadiusM), now, emptyMap(), emptyMap())["2026-12-10"]!!.trips.filter { !it.gapOnly }

    private fun walk(kmh: Double, minutes: Int, stepsPerS: Double?, spike: Boolean = false): Trip {
        val s = Sim("2026-12-10T08:00:00Z")
        s.still(10)
        if (!spike) s.move(minutes, kmh, "walking", stepsPerS = stepsPerS)
        else {
            s.move(minutes / 2, kmh, "walking", stepsPerS = stepsPerS)
            // one glitch: 379 m away for one reading 94 s after the previous one, then back where the walk is
            s.t += 94_000L; s.lat += 379.0 / 111_320.0; s.add("walking", stepsPerS?.let { Math.round(it * 94) })
            s.t += 94_000L; s.lat -= 379.0 / 111_320.0 - kmh / 3.6 * 188 / 111_320.0; s.add("walking", stepsPerS?.let { Math.round(it * 94) })
            s.move(minutes / 2, kmh, "walking", stepsPerS = stepsPerS)
        }
        s.still(10)
        val t = trips(s)
        assertEquals(1, t.size)
        return t[0]
    }

    @Test fun `p50 5_9 km per h with a counter that reads zero is a walk, not a bike (the 17 December shape)`() {
        val t = walk(5.9, 13, stepsPerS = 0.0)
        assertEquals("walk", t.modeGuess); assertTrue("conf ${t.confidence}", t.confidence!! <= 0.4)
    }

    @Test fun `p50 5_9 km per h with no step data at all is a walk with a lower confidence`() {
        val known = walk(3.0, 13, stepsPerS = 1.5)
        val unknown = walk(3.0, 13, stepsPerS = null)
        assertEquals("walk", unknown.modeGuess)
        assertTrue("unknown ${unknown.confidence} < known ${known.confidence}", unknown.confidence!! < known.confidence!!)
        assertEquals("walk", walk(5.9, 13, stepsPerS = null).modeGuess)
    }

    @Test fun `a real slow bike at 9 km per h with a live counter that counts none is still a bike`() {
        assertEquals("bike", walk(9.0, 20, stepsPerS = 0.0).modeGuess)
    }

    @Test fun `an out-and-back GPS excursion does not inflate the distance or the speed`() {
        val clean = walk(3.0, 12, stepsPerS = 1.4)
        val glitch = walk(3.0, 12, stepsPerS = 1.4, spike = true)
        assertTrue("clean ${clean.distanceM} m, with the glitch ${glitch.distanceM} m", glitch.distanceM <= clean.distanceM * 1.25 + 60)
        assertTrue("p95 ${glitch.p95Kmh}", glitch.p95Kmh < 8.0)
        assertEquals("walk", glitch.modeGuess)
    }

    @Test fun `an impossible speed segment is dropped`() {
        val s = Sim("2026-12-10T08:00:00Z")
        s.still(10)
        s.move(6, 4.0, "walking")
        s.t += 5_000L; s.lat += 600.0 / 111_320.0; s.add("walking") // 120 m/s
        s.move(6, 4.0, "walking")
        s.still(10)
        val t = trips(s)
        assertTrue(t.isNotEmpty())
        assertTrue("p95 ${t[0].p95Kmh}", t[0].p95Kmh < 20.0)
    }
}
