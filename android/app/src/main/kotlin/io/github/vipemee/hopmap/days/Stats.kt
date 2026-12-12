package io.github.vipemee.hopmap.days

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** One activity over a period (docs/DAYS.md section 6). Speeds are in km/h; there is NO maximum, by design. */
class ModeStats(
    val mode: String,
    val seconds: Long,
    val metres: Long,
    val trips: Int,
    /** Of those trips, how many the owner did not confirm (the activity is only guessed). */
    val guessedTrips: Int,
    /** Metres over moving seconds (never a mean of percentiles). */
    val meanKmh: Double,
    val slowKmh: Double,
    val typicalKmh: Double,
    val fastKmh: Double,
)

/** Everything the Stats screen shows for one period. */
class PeriodStats(
    /** The number of days the period covers (at most the days asked for, at most the days since the first recorded day). */
    val spanDays: Int,
    /** Days of the period that have a summary. */
    val daysWithData: Int,
    /** Days with a recording gap: their totals are "at least". */
    val gapDays: Int,
    val modes: List<ModeStats>,
    val guessedTrips: Int,
    val stepsMeanPerDay: Long?,
    val stepsBestDay: Long?,
) {
    val atLeast: Boolean get() = gapDays > 0
    val isEmpty: Boolean get() = modes.isEmpty() && stepsMeanPerDay == null
}

/**
 * D7-1, D7-2: statistics of a period from the DAY SUMMARIES only (no trace read). Per effective mode the seconds and
 * metres are summed and the speed histograms are merged bin by bin, so a percentile of the period is exact to one bin
 * (1 km/h, the tolerance of docs/DAYS.md section 6.1).
 */
object StatsCalc {

    /**
     * [requestedDays] = 7, 30, or null for the whole recording period (every summary there is). The period ends on
     * [today]; its length is cut to the days since the first summary, so the label never claims more than is known.
     */
    fun period(days: List<DaySummary>, today: LocalDate, requestedDays: Int?, fastPercent: Int, slowPercent: Int): PeriodStats {
        val real = days.filter { !it.empty }
        val first = real.minOfOrNull { LocalDate.parse(it.date) }
        val sinceFirst = if (first == null) 0 else (ChronoUnit.DAYS.between(first, today).toInt() + 1).coerceAtLeast(1)
        val span = if (requestedDays == null) sinceFirst else Math.min(requestedDays, sinceFirst)
        val from = today.minusDays((span - 1).toLong())
        val inPeriod = real.filter { val d = LocalDate.parse(it.date); !d.isBefore(from) && !d.isAfter(today) }

        val sec = HashMap<String, Long>()
        val met = HashMap<String, Long>()
        val cnt = HashMap<String, Int>()
        val guessed = HashMap<String, Int>()
        val hist = HashMap<String, MutableMap<Int, Long>>()
        for (d in inPeriod) {
            for ((m, t) in d.byMode) {
                sec[m] = (sec[m] ?: 0) + t.s
                met[m] = (met[m] ?: 0) + t.m
                cnt[m] = (cnt[m] ?: 0) + t.trips
                Hist.merge(hist.getOrPut(m) { HashMap() }, t.hist)
            }
            for (t in d.trips) if (!t.gapOnly && t.modeUser == null) guessed[t.mode] = (guessed[t.mode] ?: 0) + 1
        }
        val modes = sec.keys.filter { (sec[it] ?: 0) > 0 || (cnt[it] ?: 0) > 0 }.map { m ->
            val h = Hist.sorted(hist[m] ?: emptyMap())
            val s = sec[m] ?: 0
            ModeStats(
                mode = m, seconds = s, metres = met[m] ?: 0, trips = cnt[m] ?: 0, guessedTrips = guessed[m] ?: 0,
                meanKmh = if (s > 0) (met[m] ?: 0).toDouble() / s * 3.6 else 0.0,
                slowKmh = Hist.percentile(h, slowPercent / 100.0),
                typicalKmh = Hist.percentile(h, 0.5),
                fastKmh = Hist.percentile(h, fastPercent / 100.0),
            )
        }.sortedByDescending { it.seconds }
        // Steps: only the days that have a value count (a day without steps is not a day of 0 steps).
        val stepDays = inPeriod.mapNotNull { it.steps?.takeIf { n -> n > 0 } }
        return PeriodStats(
            spanDays = span, daysWithData = inPeriod.size, gapDays = inPeriod.count { it.atLeast },
            modes = modes, guessedTrips = guessed.values.sum(),
            stepsMeanPerDay = if (stepDays.isEmpty()) null else Math.round(stepDays.sum().toDouble() / stepDays.size),
            stepsBestDay = stepDays.maxOrNull(),
        )
    }
}
