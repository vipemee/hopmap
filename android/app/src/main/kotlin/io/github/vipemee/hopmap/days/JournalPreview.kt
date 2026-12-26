package io.github.vipemee.hopmap.days

import java.time.LocalDate

/**
 * U1: the one live line of each Journal card, computed from the day summaries only (no trace read, no network).
 * Pure so that the wording and the sums are unit tested. Figures are real.
 */
object JournalPreview {

    private fun real(d: DaySummary) = !(d.totals.distanceM < 10L && d.totals.movingS < 60L)

    /** Days card: today's distance and steps. */
    fun days(days: List<DaySummary>, today: LocalDate): String {
        val d = days.firstOrNull { it.date == today.toString() }
        val parts = ArrayList<String>()
        if (d != null && real(d)) parts += DayText.distanceApprox(d.totals.distanceM)
        d?.steps?.takeIf { it > 0 }?.let { parts += DayText.steps(it) }
        return if (parts.isEmpty()) "Today: nothing recorded yet" else "Today: " + parts.joinToString(", ")
    }

    /** Stats card: time in transit over the last 7 days (today included). */
    fun stats(days: List<DaySummary>, today: LocalDate): String {
        val from = today.minusDays(6).toString()
        val s = days.filter { it.date >= from && it.date <= today.toString() && real(it) }.sumOf { it.totals.movingS }
        return if (s < 60L) "Last 7 days: no trip" else "Last 7 days: " + DayText.duration(s) + " in transit"
    }
}
