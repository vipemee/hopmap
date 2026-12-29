package io.github.vipemee.hopmap.phases

import io.github.vipemee.hopmap.days.DayParams
import io.github.vipemee.hopmap.days.DaySegmenter
import io.github.vipemee.hopmap.days.Fix
import io.github.vipemee.hopmap.days.Seg

/** The label group of one point (docs/PHASES.md section 1). */
data class Label(val activity: String, val phaseId: Long, val conf: Int?, val refined: Boolean) {
    companion object {
        /** A point without any label: `unknown`, no phase, no confidence, not refined. */
        val NONE = Label(Phases.UNKNOWN, 0L, null, false)
    }
}

/** One phase record without coordinates (docs/PHASES.md section 3). [phaseId] equals [start] unless it was inherited from a previous upload. */
class PhaseRec(
    val phaseId: Long,
    val start: Long,
    val end: Long,
    val activity: String,
    val conf: Int?,
    val refined: Boolean,
    val userActivity: String?,
    val distanceM: Long?,
    val movingMs: Long?,
    val pointCount: Int,
)

object Phases {
    /** Version of the contract docs/PHASES.md. */
    const val PHASES_VERSION = 1

    /** Version of the labelling and refinement algorithm; raise it when labels for the same trace can change. */
    const val REFINE_VERSION = 3 // 3: R4, a car taken for a bike right after a vehicle trip; 2: OF-A3/A4, a stop while walking no longer splits a walk, a slow ride is not a run

    const val UNKNOWN = "unknown"
    val ACTIVITIES = setOf("walk", "run", "bike", "vehicle", "rest", "parking", UNKNOWN)

    /** A day-trip mode (guess or owner correction, DAYS.md section 2) as an activity word (PHASES.md section 6). */
    fun fromMode(mode: String?): String = when (mode) {
        "walk", "run", "bike", "vehicle" -> mode
        "car", "train", "bus", "tram", "other_vehicle" -> "vehicle"
        else -> UNKNOWN
    }

    /** An unknown or new activity word reads as `unknown` (a reader never fails on it). */
    fun clean(a: String?): String = if (a != null && a in ACTIVITIES) a else UNKNOWN
}

/**
 * PH-1: the phone decides the activity of every point of the FILTERED trace, on the device, from the existing
 * segmentation (D1 stays and trips, D6 activity guess, D5 parking), then a refinement step. Pure, unit-tested.
 *
 * - A STAY is `rest`, or `parking` when it directly follows a vehicle trip that a parking record says ended there
 *   ([parkingTripStarts] = the `tripStart` of the parking records).
 * - A TRIP is its effective activity (the owner's correction wins: it is stated as `user_activity` of the phase and the
 *   algorithm never overwrites it); a gap-only trip has no point and no phase.
 * - REFINEMENT: the labels come from the whole segment (its neighbours, the speed between points, the steps), not from the
 *   single point's own movement word, so an isolated wrong point takes its neighbours' activity. Every phase except the
 *   last one of the window is final (`refined` true); the last one may still change when more points arrive (`refined`
 *   false) and [Result.completeUntilTs] is its start.
 * - The phase id is the epoch ms of the phase's first point. [cursor] (the last phase of the previous upload) lets a phase
 *   that goes on across a window keep its id.
 */
object PhaseLabeler {

    /** The last phase labelled by the previous upload, so a phase that goes on keeps its id. */
    class Cursor(val phaseId: Long, val activity: String, val endTs: Long)

    class Result(
        /** One label per input fix, in order. */
        val labels: List<Label>,
        /** In time order; only phases that own at least one point. */
        val phases: List<PhaseRec>,
        /** Every point before it is final for [Phases.REFINE_VERSION]; 0 when the window has a single phase. */
        val completeUntilTs: Long,
    )

    private class Info(val seg: Seg, val activity: String, val conf: Int?, val user: String?, var distanceM: Long?, var movingMs: Long?) {
        var end = seg.end
        var first = -1
        var last = -1
        var count = 0
    }

    fun label(
        fixes: List<Fix>,
        p: DayParams,
        parkingTripStarts: Set<Long> = emptySet(),
        userModes: Map<Long, String> = emptyMap(),
        cursor: Cursor? = null,
        /** OF-C10: the places the owner removed (start to end): the trips of the same activity around them are one phase. */
        removedStays: List<LongRange> = emptyList(),
    ): Result {
        if (fixes.isEmpty()) return Result(emptyList(), emptyList(), 0L)
        val segs = DaySegmenter.segment(fixes, p)
        val infos = ArrayList<Info>()
        var prev: Info? = null
        for (s in segs) {
            val info = when (s) {
                is Seg.TripSeg -> {
                    val t = s.trip
                    val user = (t.modeUser ?: userModes[t.start])?.let { Phases.fromMode(it) }
                    val conf = t.confidence?.let { c -> (if (c <= 1.0) c * 100 else c).toInt().coerceIn(0, 100) }
                    Info(s, Phases.fromMode(t.modeGuess), conf, user, t.distanceM, t.movingS * 1000)
                }
                is Seg.StaySeg -> {
                    val before = prev
                    val parked = before != null && before.seg is Seg.TripSeg && before.activity == "vehicle" &&
                        before.seg.trip.start in parkingTripStarts
                    Info(s, if (parked) "parking" else "rest", null, null, null, null)
                }
            }
            infos += info
            prev = info
        }
        joinRemoved(infos, removedStays)
        // Each fix belongs to the last segment that starts at or before it; the boundary point goes to the later one.
        val owner = IntArray(fixes.size) { -1 }
        var si = 0
        for (i in fixes.indices) {
            val t = fixes[i].t
            while (si + 1 < infos.size && infos[si + 1].seg.start <= t) si++
            if (infos.isNotEmpty() && infos[si].seg.start <= t && t <= infos[si].end) {
                owner[i] = si
                val inf = infos[si]
                if (inf.first < 0) inf.first = i
                inf.last = i
                inf.count++
            }
        }
        val owned = infos.filter { it.count > 0 }
        val lastOwned = owned.lastOrNull()
        // A phase that goes on from the previous upload keeps that phase's id.
        val firstOwned = owned.firstOrNull()
        val inherit = cursor != null && firstOwned != null && firstOwned.first == 0 &&
            (firstOwned.user ?: firstOwned.activity) == cursor.activity &&
            cursor.phaseId <= fixes[0].t && cursor.endTs + p.hardGapS * 1000 >= fixes[0].t // the cursor's phase began before the window and reaches it
        fun idOf(inf: Info): Long = if (inherit && inf === firstOwned) cursor!!.phaseId else fixes[inf.first].t
        fun finalPhase(inf: Info) = inf !== lastOwned || inf.user != null

        val labels = ArrayList<Label>(fixes.size)
        for (i in fixes.indices) {
            val o = owner[i]
            if (o < 0) { labels += Label.NONE; continue }
            val inf = infos[o]
            labels += Label(inf.user ?: inf.activity, idOf(inf), if (inf.user != null) null else inf.conf, finalPhase(inf))
        }
        val phases = owned.map { inf ->
            PhaseRec(
                phaseId = idOf(inf), start = fixes[inf.first].t, end = fixes[inf.last].t, activity = inf.activity, conf = inf.conf,
                refined = finalPhase(inf), userActivity = inf.user, distanceM = inf.distanceM, movingMs = inf.movingMs, pointCount = inf.count,
            )
        }
        val complete = if (owned.size > 1 && lastOwned != null) fixes[lastOwned.first].t else 0L
        return Result(labels, phases, complete)
    }

    /** Folds "trip, removed stay, trip of the same activity" into the first trip, as the day view does. */
    private fun joinRemoved(infos: ArrayList<Info>, removed: List<LongRange>) {
        if (removed.isEmpty()) return
        var i = 1
        while (i < infos.size - 1) {
            val a = infos[i - 1]; val s = infos[i]; val b = infos[i + 1]
            val gone = s.seg is Seg.StaySeg && removed.any { r ->
                val ov = minOf(r.last, s.end) - maxOf(r.first, s.seg.start)
                r.first == s.seg.start || (ov > 0 && ov * 2 >= minOf(r.last - r.first, s.end - s.seg.start))
            }
            if (gone && a.seg is Seg.TripSeg && b.seg is Seg.TripSeg && (a.user ?: a.activity) == (b.user ?: b.activity)) {
                a.end = b.end
                a.distanceM = (a.distanceM ?: 0L) + (b.distanceM ?: 0L)
                a.movingMs = (a.movingMs ?: 0L) + (b.movingMs ?: 0L)
                infos.removeAt(i + 1); infos.removeAt(i)
            } else i++
        }
    }
}
