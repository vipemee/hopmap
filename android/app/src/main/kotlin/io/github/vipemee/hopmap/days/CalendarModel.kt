package io.github.vipemee.hopmap.days

import io.github.vipemee.hopmap.util.Tr
import io.github.vipemee.hopmap.R
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth

/**
 * U2: the month calendar of the Days screen, pure (no Android class). Same rules as the viewer module (calendar.mjs):
 *  - one dot per activity FAMILY per recorded day (all trips of the family grouped, from the day summary's byMode);
 *  - the size steps with the time of the family that day, four buckets, not a continuous area:
 *    under 15 min, up to 1 h, up to 3 h, over 3 h; under 1 minute draws no dot;
 *  - each family sits in its FIXED slot of the cell (ActivityStyle slot), so it can be read by position, not only by colour;
 *  - a day WITHOUT summary gets no dot and no marker ("not recorded" is never drawn as data);
 *  - a recorded day with no trip gets a faint hollow ring (data exists, there was just no trip);
 *  - days before the first summary or after today are outside the recorded period (shown grey).
 * The first day of the week comes from the caller (the locale).
 */
object CalendarModel {

    /** Time under this draws no dot. */
    const val MIN_DOT_S = 60L

    /** Upper bounds (exclusive) of buckets 1 to 3, in seconds; bucket 4 is everything above. */
    val BUCKET_LIMITS_S = longArrayOf(15 * 60L, 60 * 60L, 3 * 3600L)

    /** Dot diameters in dp for the buckets 1 to 4. */
    val BUCKET_DP = intArrayOf(6, 9, 12, 15)

    /** 0 = no dot (under a minute), else 1 to 4. */
    fun bucketOf(seconds: Long): Int {
        if (seconds < MIN_DOT_S) return 0
        for (i in BUCKET_LIMITS_S.indices) if (seconds < BUCKET_LIMITS_S[i]) return i + 1
        return 4
    }

    fun sizeDp(bucket: Int): Int = if (bucket in 1..4) BUCKET_DP[bucket - 1] else 0

    class Dot(val family: ActivityStyle.Family, val seconds: Long, val bucket: Int) {
        val slot: Int get() = family.slot
    }

    enum class State { RECORDED, EMPTY, NONE, OUTSIDE }

    class Cell(val date: LocalDate, val inMonth: Boolean, val state: State, val dots: List<Dot>, val summary: DaySummary?)

    class Month(val ym: YearMonth, val weekdays: List<DayOfWeek>, val weeks: List<List<Cell>>)

    /** The dots of a day: families in slot order, only those with a visible time. */
    fun dotsOf(d: DaySummary): List<Dot> {
        val perFamily = LinkedHashMap<ActivityStyle.Family, Long>()
        for ((mode, t) in d.byMode) {
            val f = ActivityStyle.familyOf(mode)
            perFamily[f] = (perFamily[f] ?: 0L) + t.s
        }
        return perFamily.entries.sortedBy { it.key.slot }
            .map { Dot(it.key, it.value, bucketOf(it.value)) }
            .filter { it.bucket > 0 }
    }

    /** First and last month that can be shown: month of the first summary to the month of today (or of the last summary). */
    fun monthRange(days: List<DaySummary>, today: LocalDate): Pair<YearMonth, YearMonth>? {
        val dates = days.map { LocalDate.parse(it.date) }.sorted()
        if (dates.isEmpty()) return null
        val last = if (today.isAfter(dates.last())) today else dates.last()
        return YearMonth.from(dates.first()) to YearMonth.from(last)
    }

    /** The grid of a month; the days of the neighbouring months that complete the first and last week are cells with inMonth false. */
    fun month(ym: YearMonth, days: List<DaySummary>, today: LocalDate, firstDay: DayOfWeek): Month {
        val by = days.associateBy { it.date }
        val dates = days.map { LocalDate.parse(it.date) }.sorted()
        val first = dates.firstOrNull()
        val last = dates.lastOrNull()?.let { if (today.isAfter(it)) today else it }
        val start = ym.atDay(1)
        val lead = ((start.dayOfWeek.value - firstDay.value) + 7) % 7
        val total = (((lead + ym.lengthOfMonth()) + 6) / 7) * 7
        var d = start.minusDays(lead.toLong())
        val weeks = ArrayList<List<Cell>>()
        var i = 0
        while (i < total) {
            val week = ArrayList<Cell>(7)
            repeat(7) {
                val s = by[d.toString()]
                val cell = if (s != null) {
                    val dots = dotsOf(s)
                    Cell(d, YearMonth.from(d) == ym, if (dots.isNotEmpty()) State.RECORDED else State.EMPTY, dots, s)
                } else {
                    val outside = first == null || last == null || d.isBefore(first) || d.isAfter(last)
                    Cell(d, YearMonth.from(d) == ym, if (outside) State.OUTSIDE else State.NONE, emptyList(), null)
                }
                week += cell
                d = d.plusDays(1)
            }
            weeks += week
            i += 7
        }
        return Month(ym, (0 until 7).map { firstDay.plus(it.toLong()) }, weeks)
    }

    /** "Walk 1 h 10" */
    fun dotText(d: Dot): String = d.family.title + " " + DayText.duration(d.seconds)

    /** The spoken label of a cell: "12 December: Walk 1 h 10, Car 25 min, 8,412 steps". */
    fun label(c: Cell, today: LocalDate, dateText: String): String {
        val name = when (c.date) { today -> Tr.s(R.string.cal_today_date, dateText); today.minusDays(1) -> Tr.s(R.string.cal_yesterday_date, dateText); else -> dateText }
        return when (c.state) {
            State.RECORDED -> Tr.s(R.string.cal_day_content, name, (c.dots.map { dotText(it) } + listOfNotNull(c.summary?.steps?.takeIf { it > 0 }?.let { DayText.steps(it) })).joinToString(", "))
            State.EMPTY -> Tr.s(R.string.cal_day_no_trip, name) + (c.summary?.steps?.takeIf { it > 0 }?.let { ", " + DayText.steps(it) } ?: "")
            State.NONE -> Tr.s(R.string.cal_day_not_recorded, name)
            State.OUTSIDE -> Tr.s(R.string.cal_day_outside, name)
        }
    }
}
