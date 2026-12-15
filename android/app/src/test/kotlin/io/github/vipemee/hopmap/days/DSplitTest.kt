package io.github.vipemee.hopmap.days

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

/** D-SPLIT: a trip is split at a data hole longer than 20 minutes (the 15 December "98 min trip over the 85 min hole"). Synthetic. */
class DSplitTest {
    private val utc = ZoneOffset.UTC
    private val now = java.time.Instant.parse("2026-12-20T12:00:00Z").toEpochMilli()

    private fun day(s: Sim, p: DayParams = DayParams()): DaySummary =
        DayBuilder.build(s.fixes, p, utc, PlaceTable(emptyList(), p.stayRadiusM), now, emptyMap(), emptyMap())["2026-12-10"]!!

    private fun holeDrive(holeMin: Int, p: DayParams = DayParams()): DaySummary {
        val s = Sim("2026-12-10T08:00:00Z")
        s.still(10)
        s.move(8, 40.0, "vehicle")
        s.gap(holeMin, "no_gps_fix", metres = 9000.0, movement = "vehicle")
        s.move(8, 40.0, "vehicle")
        s.still(10)
        return day(s, p)
    }

    @Test
    fun `an 85 minute hole inside a drive gives a trip before it and a trip after it`() {
        val d = holeDrive(85)
        val real = d.trips.filter { !it.gapOnly }
        assertEquals(2, real.size)
        val hole = d.trips.single { it.gapOnly }
        assertTrue(Math.abs(hole.end - hole.start - 85 * 60_000L) < 20_000L)
        assertTrue("the first trip ends at the hole", real[0].end <= hole.start + 1)
        assertTrue("the second starts after it", real[1].start >= hole.end - 1)
        for (t in real) { assertEquals("vehicle", t.mode); assertTrue(t.distanceM > 3000); assertTrue("no gap inside", t.gaps.isEmpty()) }
        assertEquals("no_gps_fix", hole.gaps.single().reason)
        assertTrue("each trip is about 8 minutes, not 98", real.all { (it.end - it.start) < 15 * 60_000L })
    }

    @Test
    fun `a shorter hole keeps one trip with its flagged gap`() {
        val d = holeDrive(10)
        val real = d.trips.filter { !it.gapOnly }
        assertEquals(1, real.size)
        assertEquals(1, real[0].gaps.size)
    }

    @Test
    fun `the setting 0 never splits`() {
        val d = holeDrive(85, DayParams(splitGapS = 0))
        assertEquals(1, d.trips.count { !it.gapOnly })
    }

    @Test
    fun `the threshold is a setting`() {
        assertEquals(2, holeDrive(15, DayParams(splitGapS = 600)).trips.count { !it.gapOnly })
        assertEquals(1, holeDrive(15, DayParams(splitGapS = 1200)).trips.count { !it.gapOnly })
    }

    @Test
    fun `totals add up and the day still says at least`() {
        val d = holeDrive(85)
        assertEquals(d.trips.filter { !it.gapOnly }.sumOf { it.distanceM }, d.totals.distanceM)
        assertTrue(d.atLeast)
    }
}
