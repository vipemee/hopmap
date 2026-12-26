package io.github.vipemee.hopmap.location

import android.content.Context
import io.github.vipemee.hopmap.auth.MvSettings
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.util.LogFile

/**
 * AT1: a "trip end" is often only a short stop (field bug of 2026-12-26: the way back of a bike ride was not recorded, the
 * next check being 15 minutes away and significant motion silent). After walking or vehicle -> stopped, the phone keeps
 * checking at a short pace for a while before it goes back to the stopped interval. The decisions are pure and unit-tested;
 * every duration is a setting. The alarm side is [io.github.vipemee.hopmap.sync.AlarmPolicy].
 */
object AfterTripWatch {

    class Params(
        /** How long the watch lasts after a trip; 0 = off. */
        val durationMs: Long = 20 * 60_000L,
        /** Time between two checks. */
        val intervalMs: Long = 90_000L,
        /** After this many checks in a row without a usable fix (indoors) the slower pace applies; 0 = never. */
        val coarseChecks: Int = 3,
        val coarseIntervalMs: Long = 180_000L,
    )

    /** What is persisted: when the watch ends (0 = none) and the checks in a row without a usable fix. */
    data class State(val untilMs: Long = 0L, val coarse: Int = 0)

    /** [previous] null = no state was ever stored (fresh install): that is no trip. */
    fun onStateChange(s: State, previous: MovementState?, now: MovementState, nowMs: Long, p: Params): State = when {
        now != MovementState.STOPPED -> State()
        previous != null && previous != MovementState.STOPPED && p.durationMs > 0L -> State(nowMs + p.durationMs, 0)
        else -> s
    }

    /** An end further away than the duration means the clock was set back (or the setting shortened): not active. */
    fun active(s: State, nowMs: Long, p: Params): Boolean =
        p.durationMs > 0L && p.intervalMs > 0L && s.untilMs > nowMs && s.untilMs - nowMs <= p.durationMs

    fun onCheck(s: State, coarse: Boolean): State = if (s.untilMs == 0L) s else s.copy(coarse = if (coarse) s.coarse + 1 else 0)

    /**
     * The planned delay, shortened while the watch runs. Only while [state] (candidate-aware) is stopped. Never faster than
     * [vehicleTargetMs], the pace the chosen mode asks for during a ride (so Eco checks every 2 minutes, not every 90 s).
     * Never longer than [plannedMs].
     */
    fun cap(plannedMs: Long, state: MovementState, s: State, nowMs: Long, p: Params, vehicleTargetMs: Long): Long {
        if (state != MovementState.STOPPED || !active(s, nowMs, p)) return plannedMs
        val indoors = p.coarseChecks > 0 && s.coarse >= p.coarseChecks
        val pace = if (indoors) maxOf(p.intervalMs, p.coarseIntervalMs) else p.intervalMs
        return minOf(plannedMs, maxOf(pace, vehicleTargetMs))
    }

    // ---- Android side -------------------------------------------------------------------------------

    fun params(context: Context) = Params(
        durationMs = (MvSettings.get(context, MvSettings.AFTER_TRIP_MIN) * 60_000f).toLong(),
        intervalMs = MvSettings.ms(context, MvSettings.AFTER_TRIP_S),
        coarseChecks = MvSettings.get(context, MvSettings.AFTER_TRIP_COARSE_CHECKS).toInt(),
        coarseIntervalMs = MvSettings.ms(context, MvSettings.AFTER_TRIP_COARSE_S),
    )

    fun active(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean =
        active(SecureStore.loadAfterTrip(context), nowMs, params(context))

    fun noteStateChange(context: Context, previous: String?, now: String) {
        val old = SecureStore.loadAfterTrip(context)
        val next = onStateChange(old, previous?.let { MovementState.fromLabel(it) }, MovementState.fromLabel(now), System.currentTimeMillis(), params(context))
        if (next == old) return
        SecureStore.saveAfterTrip(context, next)
        if (next.untilMs > old.untilMs) LogFile.log("AfterTrip", "trip ended: after-trip watch for ${(next.untilMs - System.currentTimeMillis()) / 60_000} min")
    }

    fun noteCheck(context: Context, coarse: Boolean) {
        val old = SecureStore.loadAfterTrip(context)
        val next = onCheck(old, coarse)
        if (next != old) SecureStore.saveAfterTrip(context, next)
    }

    fun capFor(context: Context, state: MovementState, plannedMs: Long, vehicleTargetMs: Long): Long =
        cap(plannedMs, state, SecureStore.loadAfterTrip(context), System.currentTimeMillis(), params(context), vehicleTargetMs)
}
