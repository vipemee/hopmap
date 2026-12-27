package io.github.vipemee.hopmap.days

import io.github.vipemee.hopmap.location.MovementState
import io.github.vipemee.hopmap.location.VehicleWalk

/**
 * VE3: dates the walk after a ride from its first steps. The state machine needs a few checks before it leaves "vehicle", and the points
 * stored meanwhile say "vehicle". They are never rewritten (the stored `movement` is raw evidence, docs/PHASES.md): the phone keeps the
 * times of each such walk, and every reader that turns the trace into days, parking or activity labels goes through [apply].
 * Pure and unit-tested; times only, no coordinates.
 */
object VehicleWalks {

    /** The state at [t] according to [w]; VEHICLE outside of it. */
    fun stateAt(w: VehicleWalk, t: Long): MovementState = when {
        t <= w.fromMs || t > w.endMs -> MovementState.VEHICLE
        t <= w.walkToMs -> MovementState.WALKING
        else -> MovementState.STOPPED
    }

    /** [fixes] with the points labelled "vehicle" inside a walk of [walks] (in time order) relabelled; every other point is untouched. */
    fun apply(fixes: List<Fix>, walks: List<VehicleWalk>): List<Fix> {
        if (walks.isEmpty() || fixes.isEmpty()) return fixes
        return fixes.map { f ->
            if (f.movement != MovementState.VEHICLE.label) return@map f
            val i = walks.binarySearch { it.fromMs.compareTo(f.t) }
            val w = walks.getOrNull(if (i >= 0) i else -i - 2) ?: return@map f // the last walk that began before this point
            val s = stateAt(w, f.t)
            if (s == MovementState.VEHICLE) f
            else Fix(f.t, f.lat, f.lon, f.acc, f.ele, s.label, f.gapReason, f.gapMovement, f.steps, f.rejected)
        }
    }

    /** Adds [w]; the walks older than the trace itself ([retentionDays], 0 = kept without limit) go. */
    fun add(walks: List<VehicleWalk>, w: VehicleWalk, retentionDays: Int): List<VehicleWalk> =
        (walks.filter { it.fromMs != w.fromMs && (retentionDays <= 0 || w.endMs - it.endMs <= retentionDays * 86_400_000L) } + w).sortedBy { it.fromMs }

    fun encode(walks: List<VehicleWalk>): String = walks.joinToString(";") { "${it.fromMs},${it.walkToMs},${it.endMs}" }

    /** An unreadable entry is left out. */
    fun decode(s: String?): List<VehicleWalk> = s.orEmpty().split(';').mapNotNull { e ->
        val v = e.split(',').mapNotNull { it.toLongOrNull() }
        if (v.size == 3) VehicleWalk(v[0], v[1], v[2]) else null
    }.sortedBy { it.fromMs }
}
