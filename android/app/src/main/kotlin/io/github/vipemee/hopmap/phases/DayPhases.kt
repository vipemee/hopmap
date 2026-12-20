package io.github.vipemee.hopmap.phases

import io.github.vipemee.hopmap.days.DaySummary

/**
 * PH-4: the phase records of one day, taken from the SAME stays and trips the day view shows (the day is a view of its
 * phases: docs/PHASES.md section 3). No coordinates. A phase belongs to the day it STARTS in, so a stay that only continues
 * past midnight (`cont`) and a gap-only trip (no point) produce no record. The phase id is the start (section 2).
 * [parkingTripStarts] are the `tripStart` values of the parking records, as for [PhaseLabeler].
 */
object DayPhases {
    fun of(d: DaySummary, parkingTripStarts: Set<Long> = emptySet()): List<PhaseRec> {
        class Item(val start: Long, val end: Long, val trip: io.github.vipemee.hopmap.days.Trip?)
        val items = ArrayList<Item>()
        for (s in d.stays) if (!s.cont) items += Item(s.start, s.end, null)
        for (t in d.trips) if (!t.gapOnly) items += Item(t.start, t.end, t)
        items.sortBy { it.start }
        val out = ArrayList<PhaseRec>()
        var prevTrip: io.github.vipemee.hopmap.days.Trip? = null
        for ((i, it) in items.withIndex()) {
            val live = !d.final && i == items.lastIndex
            val t = it.trip
            if (t != null) {
                val user = t.modeUser?.let { m -> Phases.fromMode(m) }
                val conf = t.confidence?.let { c -> (if (c <= 1.0) c * 100 else c).toInt().coerceIn(0, 100) }
                out += PhaseRec(it.start, it.start, it.end, Phases.fromMode(t.modeGuess), conf, !live || user != null, user, t.distanceM, t.movingS * 1000, 0)
                prevTrip = t
            } else {
                val parked = prevTrip != null && Phases.fromMode(prevTrip.modeUser ?: prevTrip.modeGuess) == "vehicle" && prevTrip.start in parkingTripStarts
                out += PhaseRec(it.start, it.start, it.end, if (parked) "parking" else "rest", null, !live, null, null, null, 0)
            }
        }
        return out
    }
}
