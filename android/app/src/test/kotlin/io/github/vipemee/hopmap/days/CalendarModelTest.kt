package io.github.vipemee.hopmap.days

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth

/** U2: dot buckets, grouping by family, fixed slots, month layout (month starts, 28 to 31 days, DST days) and labels. */
class CalendarModelTest {
    init { io.github.vipemee.hopmap.i18n.TestStrings.install() }


    private fun day(date: String, steps: Long?, vararg modes: Pair<String, Long>) = DaySummary(
        date, 0, 1, 0L, true, false, steps, Totals(modes.sumOf { it.second }, 0, 0, 1000),
        modes.groupBy({ it.first }, { it.second }).mapValues { (_, v) -> ModeTotals(v.sum(), 1000, 1, emptyList()) },
        emptyList(), emptyList(), modes.isEmpty(),
    )

    private val today = LocalDate.of(2026, 12, 12)

    @Test fun `buckets follow the viewer thresholds`() {
        assertEquals(0, CalendarModel.bucketOf(59))
        assertEquals(1, CalendarModel.bucketOf(60))
        assertEquals(1, CalendarModel.bucketOf(15 * 60 - 1))
        assertEquals(2, CalendarModel.bucketOf(15 * 60))
        assertEquals(2, CalendarModel.bucketOf(3600 - 1))
        assertEquals(3, CalendarModel.bucketOf(3600))
        assertEquals(3, CalendarModel.bucketOf(3 * 3600 - 1))
        assertEquals(4, CalendarModel.bucketOf(3 * 3600))
        assertTrue(CalendarModel.sizeDp(1) < CalendarModel.sizeDp(2) && CalendarModel.sizeDp(3) < CalendarModel.sizeDp(4))
        assertEquals(0, CalendarModel.sizeDp(0))
    }

    @Test fun `trips of one family are grouped in one dot and the slot order is fixed`() {
        val d = day("2026-12-10", null, "train" to 600L, "car" to 1200L, "bus" to 700L, "vehicle" to 300L, "walk" to 100L)
        val dots = CalendarModel.dotsOf(d)
        assertEquals(listOf(ActivityStyle.Family.WALK, ActivityStyle.Family.CAR, ActivityStyle.Family.PUBLIC), dots.map { it.family })
        assertEquals(listOf(0, 3, 4), dots.map { it.slot })
        assertEquals(1300L, dots[2].seconds)
        assertEquals(1500L, dots[1].seconds)
        assertEquals(1, dots[0].bucket)
        assertEquals(2, dots[1].bucket)
    }

    @Test fun `under a minute draws no dot and a day without trip is a ring`() {
        val tiny = day("2026-12-10", null, "walk" to 30L)
        assertTrue(CalendarModel.dotsOf(tiny).isEmpty())
        val m = CalendarModel.month(YearMonth.of(2026, 12), listOf(tiny, day("2026-12-11", 500L)), today, DayOfWeek.MONDAY)
        val cells = m.weeks.flatten().associateBy { it.date.toString() }
        assertEquals(CalendarModel.State.EMPTY, cells["2026-12-10"]!!.state)
        assertEquals(CalendarModel.State.EMPTY, cells["2026-12-11"]!!.state)
    }

    @Test fun `recorded none and outside`() {
        val days = listOf(day("2026-12-05", null, "walk" to 600L), day("2026-12-09", null, "bike" to 4000L))
        val cells = CalendarModel.month(YearMonth.of(2026, 12), days, today, DayOfWeek.MONDAY).weeks.flatten().associateBy { it.date.toString() }
        assertEquals(CalendarModel.State.RECORDED, cells["2026-12-09"]!!.state)
        assertEquals(CalendarModel.State.NONE, cells["2026-12-07"]!!.state)
        assertEquals(CalendarModel.State.NONE, cells["2026-12-12"]!!.state)
        assertEquals(CalendarModel.State.OUTSIDE, cells["2026-12-03"]!!.state)
        assertEquals(CalendarModel.State.OUTSIDE, cells["2026-12-20"]!!.state)
        assertTrue(cells["2026-12-07"]!!.dots.isEmpty())
    }

    @Test fun `month layouts for 28 29 30 31 days and either first weekday`() {
        fun weeks(y: Int, mo: Int, first: DayOfWeek) = CalendarModel.month(YearMonth.of(y, mo), emptyList(), today, first).weeks
        assertEquals(4, weeks(2027, 2, DayOfWeek.MONDAY).size)   // 1 Feb 2027 is a Monday, 28 days
        assertEquals(5, weeks(2027, 2, DayOfWeek.SUNDAY).size)
        val feb = weeks(2028, 2, DayOfWeek.MONDAY)               // leap month, 29 days, starts on a Tuesday
        assertEquals(5, feb.size)
        assertEquals(29, feb.flatten().count { it.inMonth })
        assertEquals(LocalDate.of(2028, 1, 31), feb[0][0].date)
        val oct = weeks(2026, 10, DayOfWeek.MONDAY)              // 31 days starting on a Thursday
        assertEquals(31, oct.flatten().count { it.inMonth })
        assertEquals(30, weeks(2026, 11, DayOfWeek.MONDAY).flatten().count { it.inMonth })
        val aug = weeks(2026, 8, DayOfWeek.MONDAY)               // 1 Aug 2026 is a Saturday: 31 days need 6 weeks
        assertEquals(6, aug.size)
        val all = aug.flatten()
        for (i in 1 until all.size) assertEquals(all[i - 1].date.plusDays(1), all[i].date)
        assertTrue(all.all { true } && aug.all { it.size == 7 })
        assertEquals(DayOfWeek.SUNDAY, CalendarModel.month(YearMonth.of(2026, 10), emptyList(), today, DayOfWeek.SUNDAY).weekdays[0])
    }

    @Test fun `daylight saving days stay one cell each`() {
        val m = CalendarModel.month(YearMonth.of(2026, 3), emptyList(), today, DayOfWeek.MONDAY).weeks.flatten().map { it.date }
        assertTrue(m.contains(LocalDate.of(2026, 3, 29)))
        assertEquals(m.size, m.toSet().size)
        val o = CalendarModel.month(YearMonth.of(2026, 10), emptyList(), today, DayOfWeek.MONDAY).weeks.flatten().map { it.date }
        assertTrue(o.contains(LocalDate.of(2026, 10, 25)))
        assertEquals(o.size, o.toSet().size)
    }

    @Test fun `month range runs from the first summary to today`() {
        val r = CalendarModel.monthRange(listOf(day("2026-10-03", null, "walk" to 600L)), today)!!
        assertEquals(YearMonth.of(2026, 10), r.first)
        assertEquals(YearMonth.of(2026, 12), r.second)
        assertNull(CalendarModel.monthRange(emptyList(), today))
    }

    @Test fun `spoken label names activities times and steps`() {
        val d = day("2026-12-10", 8412L, "walk" to 4200L, "car" to 1500L)
        val cells = CalendarModel.month(YearMonth.of(2026, 12), listOf(d), today, DayOfWeek.MONDAY).weeks.flatten()
        assertEquals("10 December: Walk 1 h 10, Vehicle 25 min, 8,412 steps", CalendarModel.label(cells.first { it.date.toString() == "2026-12-10" }, today, "10 December"))
        assertEquals("Today, 12 December: not recorded", CalendarModel.label(cells.first { it.date.toString() == "2026-12-12" }, today, "12 December"))
    }
}
