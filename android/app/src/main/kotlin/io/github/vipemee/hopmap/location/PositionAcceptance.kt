package io.github.vipemee.hopmap.location
import io.github.vipemee.hopmap.util.Geo

import kotlin.math.abs
import kotlin.math.max

/**
 * F2 + F8: the ONE acceptance rule for a fix, used by the filtered (displayed) trace, the live
 * display of the current position and the uploads. A fix that fails it stays in the RAW trace
 * only (local debugging); the display shows a gap or keeps the last definitive position, never
 * an invented point.
 *
 * Pure (no Android classes): unit-testable with synthetic coordinates. Every threshold is a user
 * setting passed in [Params] (AGENTS.md rule).
 */
object PositionAcceptance {

    data class Fix(
        val lat: Double,
        val lon: Double,
        val timeMs: Long,
        val accM: Float?,
        /** True only for a real GNSS fix (provider "gps", not a reused last-known fallback). */
        val gps: Boolean,
    )

    data class Params(
        /** Declared accuracy above this (m) is never shown or stored (coarse). */
        val maxAccuracyM: Float,
        /** Implied speed (m/s) above this is a teleport, whatever the provider. */
        val maxSpeedMps: Float,
        /** A non-GPS fix implying more than this (m/s) is rejected when the state is not vehicle. */
        val nonGpsMaxSpeedMps: Float,
        /** A non-GPS fix is refused when a GPS fix was seen less than this long before (ms). */
        val gpsGuardMs: Long,
        /** A non-GPS fix identical to an earlier non-GPS fix after more than this (ms) is a stale cache. */
        val staleRepeatMs: Long,
        /** Two fixes closer in time than this (ms) and at the same place are duplicates. */
        val duplicateWindowMs: Long,
        /** Same place = within this distance (m). */
        val duplicateDistM: Double,
        /** A fix older than the last accepted one by more than this (ms) is out of order. */
        val outOfOrderToleranceMs: Long,
        /** MV1: implied speed (m/s) above this is a teleport for a GPS fix of at most [maxGpsSpeedAccM] metres (a train does 38 m/s). */
        val maxGpsSpeedMps: Float = 100f,
        val maxGpsSpeedAccM: Float = 30f,
        /** OF-A6: two fixes closer in time than this (ms) are one position, whatever the distance; 0 = off. */
        val nearDuplicateMs: Long = 0L,
    )

    /** What the rule remembers between two fixes. */
    data class State(
        /** Last accepted fix. */
        val last: Fix? = null,
        /** Time of the last GPS fix SEEN (accepted or not). */
        val lastGpsMs: Long = 0L,
        /** First fix seen at the current non-GPS coordinates (its time is kept while the place repeats). */
        val nonGps: Fix? = null,
    )

    enum class Verdict(val accepted: Boolean) {
        ACCEPT(true),

        /** GPS fix slightly older than the last accepted one, plausible: goes to the trace (sorted on load), not the live position. */
        ACCEPT_OLDER(true),
        REJECT_COARSE(false),
        REJECT_NON_GPS_MOVING(false),
        REJECT_NON_GPS_AFTER_GPS(false),
        REJECT_STALE_REPEAT(false),
        REJECT_DUPLICATE(false),
        REJECT_TELEPORT(false),
        REJECT_OUT_OF_ORDER(false),
    }

    /** Why a non-GPS fix is refused before its place is even looked at (moving, or just after a GPS fix), or null. GW1: the fix wait asks the same question. */
    fun nonGpsRefusal(movement: MovementState, lastGpsMs: Long, fixTimeMs: Long, gpsGuardMs: Long): Verdict? = when {
        movement != MovementState.STOPPED -> Verdict.REJECT_NON_GPS_MOVING
        lastGpsMs > 0 && fixTimeMs - lastGpsMs < gpsGuardMs -> Verdict.REJECT_NON_GPS_AFTER_GPS
        else -> null
    }

    fun evaluate(state: State, fix: Fix, movement: MovementState, p: Params): Verdict {
        val acc = fix.accM
        // 1. Coarse or unknown accuracy: never shown, never stored, never uploaded.
        if (acc == null || acc <= 0f || acc > p.maxAccuracyM) return Verdict.REJECT_COARSE

        val last = state.last

        // 2. Non-GPS (network / fused / reused last known).
        if (!fix.gps) {
            nonGpsRefusal(movement, state.lastGpsMs, fix.timeMs, p.gpsGuardMs)?.let { return it }
            val seen = state.nonGps
            if (seen != null && distanceM(seen, fix) <= p.duplicateDistM && fix.timeMs - seen.timeMs > p.staleRepeatMs) {
                return Verdict.REJECT_STALE_REPEAT
            }
        }

        if (last == null) return Verdict.ACCEPT

        // 3. Duplicates: same place within the duplicate window (same timestamp included).
        val dtMs = fix.timeMs - last.timeMs
        val d = distanceM(last, fix)
        if (abs(dtMs) <= p.duplicateWindowMs && d <= max(p.duplicateDistM, 0.0)) return Verdict.REJECT_DUPLICATE
        // OF-A6: the cycle's own fix and the continuous GNSS a second later: one point is enough (a GPS fix still replaces a non-GPS one).
        if (abs(dtMs) < p.nearDuplicateMs && (last.gps || !fix.gps)) return Verdict.REJECT_DUPLICATE

        // 4. Order in time.
        val older = dtMs < 0
        if (older && -dtMs > p.outOfOrderToleranceMs) {
            if (!fix.gps) return Verdict.REJECT_OUT_OF_ORDER
        }

        // 5. Plausibility against the last accepted point. A GPS fix is trusted over a
        // non-GPS last point (the last one may be the wrong one).
        val lastAcc = last.accM ?: 0f
        if (!(fix.gps && !last.gps) && abs(dtMs) > 0 && d > lastAcc + acc) {
            val speed = d / (abs(dtMs) / 1000.0)
            val limit = if (fix.gps && acc <= p.maxGpsSpeedAccM) maxOf(p.maxSpeedMps, p.maxGpsSpeedMps) else p.maxSpeedMps
            if (speed > limit) return Verdict.REJECT_TELEPORT
            if (!fix.gps && movement != MovementState.VEHICLE && speed > p.nonGpsMaxSpeedMps) return Verdict.REJECT_TELEPORT
        }
        return if (older && -dtMs > p.outOfOrderToleranceMs) Verdict.ACCEPT_OLDER else Verdict.ACCEPT
    }

    /** The state after [fix] was judged with [verdict]. */
    fun advance(state: State, fix: Fix, verdict: Verdict): State {
        var s = state
        if (fix.gps) {
            s = s.copy(lastGpsMs = max(s.lastGpsMs, fix.timeMs))
        } else {
            // Keep the first-seen time of a repeated place; a new place restarts the clock.
            val seen = s.nonGps
            if (seen == null || distanceM(seen, fix) > 1.0) s = s.copy(nonGps = fix)
        }
        if (verdict == Verdict.ACCEPT) s = s.copy(last = fix)
        return s
    }

    fun distanceM(a: Fix, b: Fix): Double = Geo.distanceM(a.lat, a.lon, b.lat, b.lon)
}
