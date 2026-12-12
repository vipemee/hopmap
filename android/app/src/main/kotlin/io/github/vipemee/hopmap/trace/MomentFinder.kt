package io.github.vipemee.hopmap.trace

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime

/**
 * U8: "Find a moment" in My trace. Pure and unit-tested: the closest recorded point to a requested instant (binary
 * search on the time-sorted array, no scan), the gap rule, and the bounds of the pickers.
 */
object MomentFinder {

    /**
     * [index] closest point (indices are into the array given to [find]); [before] and [after] the neighbours around the
     * requested moment (null at the ends); [offsetMs] closest time minus requested time (negative: the point is before what
     * was asked); [inStay] the moment lies inside the still period the closest point stands for (it keeps its first time and a later `replaced_timestamp`); [exact] a point has exactly the requested time; [inGap] the moment falls in a gap or a still period:
     * the caller shows BOTH neighbours and says that nothing was recorded in between.
     */
    class Result(val index: Int, val before: Int?, val after: Int?, val offsetMs: Long, val exact: Boolean, val inGap: Boolean, val inStay: Boolean = false)

    /**
     * [times] epoch ms of the DISPLAYED points, sorted (equal times allowed); [requested] the moment; [gapMs] two neighbours
     * farther apart than this make the moment "in a gap" (a setting: `find_moment_gap_s`); [flaggedGapBefore] true when the
     * point at an index carries a flagged gap or a still-period mark before it (F5), which also makes it a gap.
     * Null for an empty array.
     *
     * Rules: a point at exactly the requested time wins (with equal times the LAST one, the one drawn on top); otherwise the
     * closer neighbour wins and on equal distance the EARLIER one.
     */
    fun find(times: LongArray, requested: Long, gapMs: Long, flaggedGapBefore: (Int) -> Boolean = { false }, stayUntil: (Int) -> Long = { times[it] }): Result? {
        val n = times.size
        if (n == 0) return null
        // First index whose time is >= requested.
        var lo = 0
        var hi = n
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (times[mid] < requested) lo = mid + 1 else hi = mid
        }
        val ge = lo
        if (ge < n && times[ge] == requested) {
            var last = ge
            while (last + 1 < n && times[last + 1] == requested) last++
            return Result(last, if (ge > 0) ge - 1 else null, if (last + 1 < n) last + 1 else null, 0L, true, false)
        }
        val before = if (ge > 0) ge - 1 else null
        val after = if (ge < n) ge else null
        if (before == null) return Result(after!!, null, after, times[after] - requested, false, false)
        if (after == null) return Result(before, before, null, times[before] - requested, false, false)
        // The earlier point stands for a still period that covers the moment: that point is the answer, nothing is missing.
        if (stayUntil(before) >= requested) return Result(before, before, after, times[before] - requested, false, false, true)
        // Several points may share the time of the neighbour: the last of the earlier ones, the first of the later ones.
        val dB = requested - times[before]
        val dA = times[after] - requested
        val closest = if (dB <= dA) before else after
        val gap = times[after] - times[before] > gapMs || flaggedGapBefore(after)
        return Result(closest, before, after, times[closest] - requested, false, gap)
    }

    /** What the pickers allow: the first and last instants of the displayed period, in the device's zone. */
    class Bounds(val firstMs: Long, val lastMs: Long, val zone: ZoneId) {
        val firstDate: LocalDate get() = Instant.ofEpochMilli(firstMs).atZone(zone).toLocalDate()
        val lastDate: LocalDate get() = Instant.ofEpochMilli(lastMs).atZone(zone).toLocalDate()

        /** The date picker works in UTC midnights: the first and the last selectable day. */
        val firstUtcDayMs: Long get() = firstDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val lastUtcDayMs: Long get() = lastDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

        /** The date the date picker returned (a UTC midnight) as a local date. */
        fun dateOfPicker(utcMidnightMs: Long): LocalDate = Instant.ofEpochMilli(utcMidnightMs).atZone(ZoneOffset.UTC).toLocalDate()

        /**
         * The instant of a local [date] and [time]; daylight saving: a time that does not exist (spring forward) moves ahead by
         * the gap, a time that exists twice (fall back) is the first one.
         */
        fun instant(date: LocalDate, time: LocalTime): Long = ZonedDateTime.of(date, time, zone).toInstant().toEpochMilli()

        fun contains(ms: Long): Boolean = ms in firstMs..lastMs

        /** The pickers give whole minutes: a minute that holds the first point (seconds included) counts as inside. */
        fun containsMinute(ms: Long): Boolean = ms in (Math.floorDiv(firstMs, 60_000L) * 60_000L)..lastMs

        /** The earliest local time of day proposed on [date] (the first point on the first day, else midnight). */
        fun earliestTime(date: LocalDate): LocalTime =
            if (date == firstDate) Instant.ofEpochMilli(firstMs).atZone(zone).toLocalTime() else LocalTime.MIDNIGHT

        /** The latest local time of day on [date] (the last point on the last day, else the end of the day). */
        fun latestTime(date: LocalDate): LocalTime =
            if (date == lastDate) Instant.ofEpochMilli(lastMs).atZone(zone).toLocalTime() else LocalTime.of(23, 59)
    }
}
