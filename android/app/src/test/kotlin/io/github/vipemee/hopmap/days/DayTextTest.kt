package io.github.vipemee.hopmap.days

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/** B-2: tiny values read naturally and "at least" only appears before a real figure over a real gap. */
class DayTextTest {
    private val utc: ZoneId = ZoneId.of("UTC")

    private fun trip(movingS: Long, distanceM: Long, gap: Boolean) = Trip(
        1L, 1L, 2L, "walk", 0.4, null, distanceM, movingS, 1.0, 1.0, 1.0, 1.0, emptyList(), null,
        if (gap) listOf(Gap(10, 400_000, "no_fix", null)) else emptyList(),
    )

    private fun day(movingS: Long, distanceM: Long, atLeast: Boolean, trips: List<Trip> = emptyList()) = DaySummary(
        "2026-12-10", 0, 1, 0L, true, atLeast, null, Totals(movingS, 0, 0, distanceM), emptyMap(), emptyList(), trips,
    )

    @Test fun `tiny distances read about N m`() {
        assertEquals("under 1 m", DayText.distanceApprox(0))
        assertEquals("about 2 m", DayText.distanceApprox(2))
        assertEquals("about 9 m", DayText.distanceApprox(9))
        assertEquals("10 m", DayText.distanceApprox(10))
        assertEquals("1.5 km", DayText.distanceApprox(1500))
    }

    @Test fun `a noise day is no trip even with a gap`() {
        assertEquals("no trip", DayText.dayDetail(day(0, 0, atLeast = true)))
        assertEquals("no trip", DayText.dayDetail(day(30, 2, atLeast = true)))
        val d = DayText.dayDetail(day(0, 0, atLeast = false))
        assertEquals("no trip", d)
    }

    @Test fun `at least only before a real figure`() {
        assertEquals("at least 4.1 km - 40 min in transit", DayText.dayDetail(day(2400, 4100, atLeast = true)))
        assertEquals("4.1 km - 40 min in transit", DayText.dayDetail(day(2400, 4100, atLeast = false)))
        // Tiny figure over a gap: no "at least" (a lower bound of "under 1 min" says nothing).
        val tiny = DayText.tripNumbers(trip(20, 2, gap = true))
        assertEquals("about 2 m - under 1 min", tiny)
        assertFalse(tiny.contains("at least"))
        assertEquals("at least 1.2 km - 15 min - 5 km/h avg", DayText.tripNumbers(trip(900, 1200, gap = true).let {
            Trip(it.id, it.start, it.end, it.modeGuess, it.confidence, it.modeUser, it.distanceM, it.movingS, 4.8, 1.0, 1.0, 1.0, it.hist, it.steps, it.gaps)
        }))
    }

    @Test fun `a timeline row for a tiny trip has no at least`() {
        val t = trip(20, 2, gap = true)
        assertEquals("under 1 min - about 2 m", DayText.tripRight(t))
        assertTrue(DayText.tripRight(trip(900, 1200, gap = true)).startsWith("at least 15 min"))
        val m = ModeStats("walk", 20, 2, 1, 1, 1.0, 1.0, 1.0, 1.0)
        assertEquals("under 1 min - about 2 m", DayText.statsTotals(m, atLeast = true))
    }

    @Test fun `a noise trip is not in the statistics`() {
        val (byMode, moving, dist) = DayBuilder.aggregate(listOf(trip(20, 2, gap = true), trip(900, 1200, gap = false)))
        assertEquals(1, byMode["walk"]!!.trips)
        assertEquals(900L, moving); assertEquals(1200L, dist)
    }
}
