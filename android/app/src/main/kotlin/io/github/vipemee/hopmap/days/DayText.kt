package io.github.vipemee.hopmap.days

import io.github.vipemee.hopmap.util.Tr
import io.github.vipemee.hopmap.R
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
    private val HM: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.US) // 24 h in every language

    fun distance(m: Long): String =
        if (m < 1000) Tr.s(R.string.unit_m, m) else Tr.s(R.string.unit_km, m / 1000.0)

    /** Below these a value is "tiny" (GPS jitter, a few steps): it reads "about 2 m", "under 1 min". */
    private const val TINY_M = 10L
    private const val TINY_S = 60L

    /** A distance that reads naturally when small: "under 1 m", "about 2 m", then the exact text. */
    fun distanceApprox(m: Long): String = when {
        m < 1 -> Tr.s(R.string.dist_under_1m)
        m < TINY_M -> Tr.s(R.string.dist_about_m, m)
        else -> distance(m)
    }

    /** "40 min", "2 h 10", "2 h"; under a minute "under 1 min". */
    fun duration(s: Long): String {
        if (s < 60) return Tr.s(R.string.dur_under_min)
        val min = s / 60
        if (min < 60) return Tr.s(R.string.dur_min, min)
        val h = min / 60
        val r = min % 60
        return if (r == 0L) Tr.s(R.string.dur_hour, h) else Tr.s(R.string.dur_hour_min, h, r)
    }

    fun steps(n: Long): String = Tr.q(R.plurals.steps_count, n.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), n)

    fun time(ms: Long, zone: ZoneId): String = HM.format(Instant.ofEpochMilli(ms).atZone(zone))

    /** "Today", "Yesterday", or "Mon 9 Dec". */
    fun dayTitle(date: String, today: LocalDate, locale: Locale = Tr.locale): String {
        val d = LocalDate.parse(date)
        return when (d) {
            today -> Tr.s(R.string.date_today)
            today.minusDays(1) -> Tr.s(R.string.date_yesterday)
            else -> DateTimeFormatter.ofPattern("EEE d MMM", locale).format(d)
        }
    }

    fun modeLabel(mode: String): String = when (ActivityStyle.canonical(mode)) {
        "walk" -> Tr.s(R.string.activity_walk)
        "run" -> Tr.s(R.string.activity_run)
        "bike" -> Tr.s(R.string.activity_bike)
        "vehicle" -> Tr.s(R.string.activity_vehicle)
        "train" -> Tr.s(R.string.activity_train)
        "bus" -> Tr.s(R.string.activity_bus)
        "tram" -> Tr.s(R.string.activity_tram)
        "other" -> Tr.s(R.string.activity_other)
        else -> Tr.s(R.string.activity_other) // an unknown mode string is shown as "Other" (contract section 2), never an error
    }

    /** The activity of a trip: just the word (UI-A2: no "?"; [tripBold] tells whether the user changed or validated it). */
    fun tripLabel(t: Trip): String = modeLabel(t.mode)

    /** UI-A2: bold when the user changed or validated the activity (a mode_user is stored), normal while it is only the app's guess. */
    fun tripBold(t: Trip): Boolean = t.modeUser != null

    /** FB5: what TalkBack says of a trip row, whose activity is an icon with a tick when the user chose it. */
    fun tripSpoken(t: Trip, zone: ZoneId): String =
        listOf(tripLabel(t), Tr.s(if (tripBold(t)) R.string.act_chosen else R.string.act_guessed), time(t.start, zone), tripRight(t)).joinToString(", ")

    fun gapReason(code: String?): String = when (code) {
        "location_off" -> Tr.s(R.string.gap_location_off)
        "permission_missing" -> Tr.s(R.string.gap_permission_missing)
        "recording_off" -> Tr.s(R.string.gap_recording_off)
        "process_restarted" -> Tr.s(R.string.gap_process_restarted)
        "alarm_late", "service_overdue", "timer_late" -> Tr.s(R.string.gap_asleep)
        "no_fix" -> Tr.s(R.string.gap_no_fix)
        "no_gps_fix" -> Tr.s(R.string.gap_no_gps)
        else -> Tr.s(R.string.gap_unknown)
    }

    /** Second line of a day card: "4.1 km - 40 min in transit" (OF-C2: no "at least", also when a gap was recorded). */
    fun dayDetail(d: DaySummary): String {
        // A day with only noise (a few metres, under a minute) is not a trip.
        if (d.totals.distanceM < TINY_M && d.totals.movingS < TINY_S) return Tr.s(R.string.day_no_trip)
        return Tr.s(R.string.day_in_transit, distanceApprox(d.totals.distanceM), duration(d.totals.movingS))
    }

    /** What the top bar says: the recording period. */
    fun period(retentionDays: Int): String = if (retentionDays <= 0) Tr.s(R.string.period_all) else Tr.q(R.plurals.period_last_days, retentionDays, retentionDays)

    /** Right side of a timeline row: "40 min - 4.1 km". */
    fun tripRight(t: Trip): String =
        duration(t.movingS) + " - " + distanceApprox(t.distanceM)

    fun tripNumbers(t: Trip): String {
        val mean = if (t.movingS >= TINY_S) " - " + Tr.s(R.string.speed_avg, t.meanKmh) else ""
        return distanceApprox(t.distanceM) + " - " + duration(t.movingS) + mean
    }

    // ---- D7: Stats screen words

    /** "last 30 days" (the number of days is the real one), "today" for a single day. */
    fun statsPeriod(spanDays: Int): String = if (spanDays <= 1) Tr.s(R.string.stats_period_today) else Tr.q(R.plurals.period_last_days, spanDays, spanDays)

    /** Whole km/h in lists (docs/DAYS.md section 6.1: a merged percentile is exact to one bin only). */
    fun kmh(v: Double): String = Tr.s(R.string.speed_kmh, v)

    /** The activity of a Stats row: just the word (UI-A2); [statsBold] says whether every trip of it was set by the user. */
    fun statsLabel(m: ModeStats): String = modeLabel(m.mode)

    fun statsBold(m: ModeStats): Boolean = m.trips > 0 && m.guessedTrips == 0

    /** Second part of a Stats row: "4 h 10 - 18 km". */
    fun statsTotals(m: ModeStats): String =
        duration(m.seconds) + " - " + distanceApprox(m.metres)

    /** One tap deeper: trips, mean speed while moving, typical, fast, slow. Never a maximum. */
    fun statsDetail(m: ModeStats): String = Tr.s(
        R.string.stats_detail,
        m.trips, m.meanKmh, kmh(m.typicalKmh), kmh(m.fastKmh), kmh(m.slowKmh),
    )

    fun statsSteps(mean: Long, best: Long): String = Tr.s(R.string.stats_steps_line, mean, best)

    /** The line under the statistics: only when some trips are the app's own guess. */
    fun statsLimits(s: PeriodStats): String? {
        if (s.guessedTrips <= 0) return null
        return Tr.q(R.plurals.stats_guessed, s.guessedTrips, s.guessedTrips)
    }

    fun tripSpeeds(t: Trip): String =
        Tr.s(R.string.trip_speeds, t.p50Kmh, t.p95Kmh, t.p5Kmh)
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
    /** OF-C10: the stay of a STAY row that the owner may remove (it lies between two trips of the same activity), else null. */
    val removable: Stay? = null,
) {
    enum class Kind { STAY, TRIP }
}

/** D3: the rows of a day, cut at local midnight for display (the summary keeps items whole). */
object DayTimeline {

    /** OD-3 (owner decision 2026-12-13): there is never a "Not recorded" row. A silent period is simply not drawn; its gap flag stays in the stored summary (docs/DAYS.md) and its reason is shown in the trace view, in the find-a-moment answer and in the status sentence. */
    fun rows(day: DaySummary, previous: DaySummary?, zone: ZoneId, names: Map<Int, String>, tolMs: Long = DayParams().stayMinS * 1000): List<TimelineRow> {
        val ld = LocalDate.parse(day.date)
        val dayStart = DayBuilder.dayStartMs(ld, zone)
        val dayEnd = DayBuilder.dayStartMs(ld.plusDays(1), zone)
        fun range(s: Long, e: Long) = DayText.time(s, zone) + " - " + (if (e >= dayEnd) "24:00" else DayText.time(e, zone))
        val rows = ArrayList<Pair<Long, TimelineRow>>()
        fun stayRow(s: Stay, start: Long) = TimelineRow(
            TimelineRow.Kind.STAY, names[s.place] ?: Tr.s(R.string.place_unnamed, s.place), range(start, s.end), start, minOf(s.end, dayEnd), null, s.place,
            if (start == s.start && !s.cont && TripMerge.removable(day, s, tolMs)) s else null,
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
        }
        for (t in day.trips) {
            if (t.gapOnly) continue // OD-3: a silent period is not drawn (the gap stays in the stored data)
            rows.add(t.start to TimelineRow(
                TimelineRow.Kind.TRIP, DayText.tripLabel(t), DayText.tripRight(t),
                t.start, minOf(t.end, dayEnd), t, null,
            ))
        }
        return rows.sortedBy { it.first }.map { it.second }
    }
}
