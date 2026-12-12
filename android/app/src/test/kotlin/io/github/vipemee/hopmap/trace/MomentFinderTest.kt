package io.github.vipemee.hopmap.trace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** U8: closest point by binary search, the gap rule, ties, DST and the picker bounds (synthetic times only). */
class MomentFinderTest {
    private val gap = 600_000L // 10 min
    private val t = longArrayOf(1_000_000, 1_060_000, 1_120_000, 1_180_000, 5_000_000, 5_060_000)

    @Test
    fun `empty array gives nothing`() {
        assertNull(MomentFinder.find(LongArray(0), 5, gap))
    }

    @Test
    fun `an exact time wins and the last of equal times is the one drawn`() {
        val r = MomentFinder.find(t, 1_120_000, gap)!!
        assertEquals(2, r.index); assertTrue(r.exact); assertEquals(0L, r.offsetMs); assertFalse(r.inGap)
        val dup = longArrayOf(10, 20, 20, 20, 30)
        val d = MomentFinder.find(dup, 20, 100)!!
        assertEquals(3, d.index); assertEquals(0, d.before); assertEquals(4, d.after)
    }

    @Test
    fun `the closer neighbour wins, on equal distance the earlier one`() {
        val a = MomentFinder.find(t, 1_070_000, gap)!!
        assertEquals(1, a.index); assertEquals(-10_000L, a.offsetMs); assertFalse(a.exact)
        val b = MomentFinder.find(t, 1_110_000, gap)!!
        assertEquals(2, b.index); assertEquals(10_000L, b.offsetMs)
        val tie = MomentFinder.find(longArrayOf(0, 100), 50, 1000)!!
        assertEquals(0, tie.index)
    }

    @Test
    fun `before the first and after the last point there is one neighbour only`() {
        val a = MomentFinder.find(t, 0, gap)!!
        assertEquals(0, a.index); assertNull(a.before); assertEquals(0, a.after); assertFalse(a.inGap)
        val b = MomentFinder.find(t, 9_000_000, gap)!!
        assertEquals(5, b.index); assertEquals(5, b.before); assertNull(b.after); assertFalse(b.inGap)
    }

    @Test
    fun `a moment inside a long silence shows both neighbours`() {
        val r = MomentFinder.find(t, 3_000_000, gap)!!
        assertTrue(r.inGap)
        assertEquals(3, r.before); assertEquals(4, r.after)
        assertEquals(3, r.index) // 1,820,000 ms from before, 2,000,000 from after
        // The same silence but shorter than the setting is not a gap.
        assertFalse(MomentFinder.find(t, 3_000_000, 10_000_000L)!!.inGap)
        // A flagged gap before the next point (F5) is a gap whatever its length.
        assertTrue(MomentFinder.find(t, 1_090_000, gap, flaggedGapBefore = { it == 2 })!!.inGap)
        assertFalse(MomentFinder.find(t, 1_090_000, gap, flaggedGapBefore = { it == 3 })!!.inGap)
    }

    @Test
    fun `a moment inside a still period is answered by the point that stands for it`() {
        // Point 1 stayed from 1,060,000 until 4,000,000 (replaced time): the silence to point 4 is not a gap.
        val r = MomentFinder.find(t, 3_000_000, gap, stayUntil = { if (it == 3) 4_000_000L else t[it] })!!
        assertTrue(r.inStay); assertFalse(r.inGap); assertEquals(3, r.index)
        assertFalse(MomentFinder.find(t, 4_500_000, gap, stayUntil = { if (it == 3) 4_000_000L else t[it] })!!.inStay)
    }

    @Test
    fun `a 30 day trace answers fast by binary search`() {
        val n = 30 * 24 * 60 // a point a minute
        val big = LongArray(n) { it * 60_000L }
        var worst = 0L
        repeat(2000) { k ->
            val t0 = System.nanoTime()
            val r = MomentFinder.find(big, (k * 21_600L) % (n * 60_000L), gap)!!
            worst = Math.max(worst, System.nanoTime() - t0)
            assertTrue(Math.abs(r.offsetMs) <= 30_000L)
        }
        assertTrue("worst ${worst / 1000} us", worst < 50_000_000L) // far under a second even on a slow machine
    }

    @Test
    fun `picker bounds follow the displayed period and the local zone`() {
        val zone = ZoneId.of("Europe/Paris")
        val first = java.time.ZonedDateTime.of(2026, 12, 10, 8, 15, 0, 0, zone).toInstant().toEpochMilli()
        val last = java.time.ZonedDateTime.of(2026, 12, 12, 17, 40, 0, 0, zone).toInstant().toEpochMilli()
        val b = MomentFinder.Bounds(first, last, zone)
        assertEquals(LocalDate.of(2026, 12, 10), b.firstDate); assertEquals(LocalDate.of(2026, 12, 12), b.lastDate)
        assertEquals(LocalDate.of(2026, 12, 11), b.dateOfPicker(java.time.LocalDate.of(2026, 12, 11).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()))
        assertEquals(LocalTime.of(8, 15), b.earliestTime(LocalDate.of(2026, 12, 10)))
        assertEquals(LocalTime.MIDNIGHT, b.earliestTime(LocalDate.of(2026, 12, 11)))
        assertEquals(LocalTime.of(17, 40), b.latestTime(LocalDate.of(2026, 12, 12)))
        assertEquals(LocalTime.of(23, 59), b.latestTime(LocalDate.of(2026, 12, 11)))
        assertFalse(b.contains(b.instant(LocalDate.of(2026, 12, 10), LocalTime.of(8, 14))))
        assertTrue(b.contains(b.instant(LocalDate.of(2026, 12, 10), LocalTime.of(8, 15))))
        assertFalse(b.contains(b.instant(LocalDate.of(2026, 12, 12), LocalTime.of(17, 41))))
        assertTrue(b.firstUtcDayMs < b.lastUtcDayMs)
        // The pickers give whole minutes: 08:15 holds the first point (08:15:00 here, or 08:15:30), 08:14 does not.
        val withSeconds = MomentFinder.Bounds(first + 30_000L, last, zone)
        assertTrue(withSeconds.containsMinute(b.instant(LocalDate.of(2026, 12, 10), LocalTime.of(8, 15))))
        assertFalse(withSeconds.containsMinute(b.instant(LocalDate.of(2026, 12, 10), LocalTime.of(8, 14))))
    }

    @Test
    fun `daylight saving days have 23 and 25 hours and the nonexistent hour moves ahead`() {
        val zone = ZoneId.of("Europe/Paris")
        val spring = LocalDate.of(2027, 3, 28) // 02:00 -> 03:00
        val autumn = LocalDate.of(2026, 10, 25) // 03:00 -> 02:00
        val b = MomentFinder.Bounds(0, Long.MAX_VALUE / 2, zone)
        assertEquals(23 * 3_600_000L, b.instant(spring.plusDays(1), LocalTime.MIDNIGHT) - b.instant(spring, LocalTime.MIDNIGHT))
        assertEquals(25 * 3_600_000L, b.instant(autumn.plusDays(1), LocalTime.MIDNIGHT) - b.instant(autumn, LocalTime.MIDNIGHT))
        // 02:30 does not exist on the spring day: it reads as 03:30.
        assertEquals(b.instant(spring, LocalTime.of(3, 30)), b.instant(spring, LocalTime.of(2, 30)))
        // 02:30 exists twice on the autumn day: the first one (summer time) is taken.
        val first = b.instant(autumn, LocalTime.of(2, 30))
        assertEquals(java.time.ZoneOffset.ofHours(2), zone.rules.getOffset(java.time.Instant.ofEpochMilli(first)))
    }
}
