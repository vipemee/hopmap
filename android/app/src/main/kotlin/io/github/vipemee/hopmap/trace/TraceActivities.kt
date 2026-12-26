package io.github.vipemee.hopmap.trace

import io.github.vipemee.hopmap.days.DaySummary

/**
 * OF-A7: the activity shown for a point of the trace is the one of the trip it belongs to (the refined guess, or the owner's
 * correction), not the first reading stored with the point. Pure, unit-tested.
 */
class TraceActivities private constructor(private val trips: List<Span>, private val stays: List<Span>) {

    private class Span(val from: Long, val to: Long, val activity: String)

    /** The mode of the trip that covers [t] (its two ends included), else "stopped" at a place, else null (unknown). */
    fun at(t: Long): String? = (find(trips, t) ?: find(stays, t))?.activity

    private fun find(l: List<Span>, t: Long): Span? {
        var lo = 0; var hi = l.size - 1; var k = -1
        while (lo <= hi) { val m = (lo + hi) ushr 1; if (l[m].from <= t) { k = m; lo = m + 1 } else hi = m - 1 }
        return l.getOrNull(k)?.takeIf { t <= it.to }
    }

    companion object {
        const val STOPPED = "stopped"
        val NONE = TraceActivities(emptyList(), emptyList())

        /** [days] as shown (merged view): a removed place is part of the trip around it. */
        fun of(days: List<DaySummary>): TraceActivities = TraceActivities(
            days.flatMap { d -> d.trips.filter { !it.gapOnly }.map { Span(it.start, it.end, it.mode) } }.sortedBy { it.from },
            days.flatMap { d -> d.stays.map { Span(it.start, it.end, STOPPED) } }.sortedBy { it.from },
        )
    }
}
