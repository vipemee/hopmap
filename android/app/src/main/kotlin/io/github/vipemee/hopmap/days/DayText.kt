package io.github.vipemee.hopmap.days

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The words and number formats of the Days screens (docs/DAYS-UX.md). Pure and in ONE place so the owner can
 * change any word; the strings of the proposal are kept as they are written there.
 */
object DayText {
    private val HM: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.US)

    fun distance(m: Long): String =
        if (m < 1000) "$m m" else String.format(Locale.US, "%.1f km", m / 1000.0)

    /** Below these a value is "tiny" (GPS jitter, a few steps): it reads "about 2 m", "under 1 min", never "at least". */
    private const val TINY_M = 10L
    private const val TINY_S = 60L

    /** A distance that reads naturally when small: "under 1 m", "about 2 m", then the exact text. */
    fun distanceApprox(m: Long): String = when {
        m < 1 -> "under 1 m"
        m < TINY_M -> "about $m m"
        else -> distance(m)
    }

    /** "at least " only before a value that is a real figure AND only when a real gap makes it a lower bound. */
    private fun lowerBound(partial: Boolean, s: Long, m: Long): String =
        if (partial && s >= TINY_S && m >= TINY_M) "at least " else ""

    /** "40 min", "2 h 10", "2 h"; under a minute "under 1 min". */
    fun duration(s: Long): String {
        if (s < 60) return "under 1 min"
        val min = s / 60
        if (min < 60) return "$min min"
        val h = min / 60
        val r = min % 60
        return if (r == 0L) "$h h" else "$h h $r"
    }

    fun steps(n: Long): String = String.format(Locale.US, "%,d steps", n)

    fun time(ms: Long, zone: ZoneId): String = HM.format(Instant.ofEpochMilli(ms).atZone(zone))

    /** "Today", "Yesterday", or "Mon 9 Dec". */
    fun dayTitle(date: String, today: LocalDate, locale: Locale = Locale.getDefault()): String {
        val d = LocalDate.parse(date)
        return when (d) {
            today -> "Today"
            today.minusDays(1) -> "Yesterday"
            else -> DateTimeFormatter.ofPattern("EEE d MMM", locale).format(d)
        }
    }

    fun modeLabel(mode: String): String = when (mode) {
        "walk" -> "Walk"
        "run" -> "Run"
        "bike" -> "Bike"
        "vehicle" -> "Vehicle"
        "car" -> "Car"
        "train" -> "Train"
        "bus" -> "Bus"
        "tram" -> "Tram"
        "other_vehicle" -> "Other vehicle"
        "other" -> "Other"
        else -> "Other" // an unknown mode string is shown as "Other" (contract section 2), never an error
    }

    /** The activity of a trip, with "?" while it is only guessed. */
    fun tripLabel(t: Trip): String = modeLabel(t.mode) + if (t.modeUser == null) "?" else ""

    fun gapReason(code: String?): String = when (code) {
        "location_off" -> "location was switched off"
        "permission_missing" -> "location permission was missing"
        "recording_off" -> "recording was off"
        "process_restarted" -> "the app was restarted"
        "alarm_late", "service_overdue", "timer_late" -> "the phone was asleep"
        "no_fix" -> "no position found"
        else -> "reason unknown"
    }

    /** Second line of a day card: "at least 4.1 km - 40 min in transit". */
    fun dayDetail(d: DaySummary): String {
        // A day with only noise (a few metres, under a minute) is not a trip.
        if (d.totals.distanceM < TINY_M && d.totals.movingS < TINY_S) return "no trip"
        return lowerBound(d.atLeast, d.totals.movingS, d.totals.distanceM) + distanceApprox(d.totals.distanceM) + " - " + duration(d.totals.movingS) + " in transit"
    }

    /** What the top bar says: the recording period. */
    fun period(retentionDays: Int): String = if (retentionDays <= 0) "all recorded days" else "last $retentionDays days"

    /** Right side of a timeline row: "40 min - 4.1 km", with "at least" only for a real figure over a real gap. */
    fun tripRight(t: Trip): String =
        lowerBound(t.partial, t.movingS, t.distanceM) + duration(t.movingS) + " - " + distanceApprox(t.distanceM)

    fun tripNumbers(t: Trip): String {
        val mean = if (t.movingS >= TINY_S) " - " + String.format(Locale.US, "%.0f km/h avg", t.meanKmh) else ""
        return lowerBound(t.partial, t.movingS, t.distanceM) + distanceApprox(t.distanceM) + " - " + duration(t.movingS) + mean
    }

    // ---- D7: Stats screen words

    /** "last 30 days" (the number of days is the real one), "today" for a single day. */
    fun statsPeriod(spanDays: Int): String = if (spanDays <= 1) "today" else "last $spanDays days"

    /** Whole km/h in lists (docs/DAYS.md section 6.1: a merged percentile is exact to one bin only). */
    fun kmh(v: Double): String = String.format(Locale.US, "%.0f km/h", v)

    /** The activity of a Stats row: "Vehicle?" while every trip of it is only guessed. */
    fun statsLabel(m: ModeStats): String = modeLabel(m.mode) + if (m.trips > 0 && m.guessedTrips >= m.trips) "?" else ""

    /** Second part of a Stats row: "at least 4 h 10 - 18 km". */
    fun statsTotals(m: ModeStats, atLeast: Boolean): String =
        lowerBound(atLeast, m.seconds, m.metres) + duration(m.seconds) + " - " + distanceApprox(m.metres)

    /** One tap deeper: trips, mean speed while moving, typical, fast, slow. Never a maximum. */
    fun statsDetail(m: ModeStats): String = String.format(
        Locale.US, "Trips %d - Mean speed %.1f km/h\nTypical %s - Fast %s - Slow %s",
        m.trips, m.meanKmh, kmh(m.typicalKmh), kmh(m.fastKmh), kmh(m.slowKmh),
    )

    fun statsSteps(mean: Long, best: Long): String = String.format(Locale.US, "mean %,d a day - best %,d", mean, best)

    /** The honest-limits line: shown only when something applies. */
    fun statsLimits(s: PeriodStats): String? {
        val parts = ArrayList<String>()
        if (s.gapDays > 0) parts.add((if (s.gapDays == 1) "1 day had gaps" else "${s.gapDays} days had gaps") + ", so totals are \"at least\".")
        if (s.guessedTrips > 0) parts.add((if (s.guessedTrips == 1) "1 trip is" else "${s.guessedTrips} trips are") + " guessed: tap a trip in Days to correct it.")
        return if (parts.isEmpty()) null else parts.joinToString(" ")
    }

    fun tripSpeeds(t: Trip): String =
        String.format(Locale.US, "Typical %.0f km/h - Fast %.0f km/h - Slow %.0f km/h", t.p50Kmh, t.p95Kmh, t.p5Kmh)
}

/** One row of the day timeline. [fromMs]..[toMs] is the part shown on the map when the row is tapped. */
class TimelineRow(
    val kind: Kind,
    val left: String,
    val right: String,
    val fromMs: Long,
    val toMs: Long,
    val trip: Trip?,
    val place: Int?,
) {
    enum class Kind { STAY, TRIP, GAP }
}

/** D3: the rows of a day, cut at local midnight for display (the summary keeps items whole). */
object DayTimeline {

    /** [today]: the date of today when the timeline is today's, whose "Not recorded" rows are not listed (owner request 2026-12-12: the day is still being recorded). */
    fun rows(day: DaySummary, previous: DaySummary?, zone: ZoneId, names: Map<Int, String>, today: LocalDate? = null): List<TimelineRow> {
        val ld = LocalDate.parse(day.date)
        val dayStart = DayBuilder.dayStartMs(ld, zone)
        val dayEnd = DayBuilder.dayStartMs(ld.plusDays(1), zone)
        fun range(s: Long, e: Long) = DayText.time(s, zone) + " - " + (if (e >= dayEnd) "24:00" else DayText.time(e, zone))
        val rows = ArrayList<Pair<Long, TimelineRow>>()
        fun stayRow(s: Stay, start: Long) = TimelineRow(
            TimelineRow.Kind.STAY, names[s.place] ?: "Place ${s.place}", range(start, s.end), start, minOf(s.end, dayEnd), null, s.place,
        )
        fun gapRow(g: Gap, start: Long = g.start) = TimelineRow(
            TimelineRow.Kind.GAP, "Not recorded " + range(maxOf(g.start, start), g.end), DayText.gapReason(g.reason),
            maxOf(g.start, start), minOf(g.end, dayEnd), null, null,
        )
        // The item of the day before that is still going on after midnight: its tail, from 00:00.
        if (previous != null && day.stays.none { it.cont }) {
            val tail = (previous.stays.map { it.end to it } + previous.trips.map { it.end to it }).maxByOrNull { it.first }
            if (tail != null && tail.first > dayStart) {
                val it = tail.second
                if (it is Stay) rows.add(dayStart to stayRow(it, dayStart))
            }
        }
        for (s in day.stays) {
            rows.add(s.start to stayRow(s, s.start))
            for (g in s.gaps) if (g.start < dayEnd) rows.add(g.start to gapRow(g))
        }
        for (t in day.trips) {
            if (t.gapOnly) { rows.add(t.start to gapRow(t.gaps.first())); continue }
            rows.add(t.start to TimelineRow(
                TimelineRow.Kind.TRIP, DayText.tripLabel(t), DayText.tripRight(t),
                t.start, minOf(t.end, dayEnd), t, null,
            ))
            for (g in t.gaps) if (g.start < dayEnd) rows.add(g.start to gapRow(g))
        }
        return rows.sortedBy { it.first }.map { it.second }.filter { !(today != null && today == ld && it.kind == TimelineRow.Kind.GAP) }
    }
}
