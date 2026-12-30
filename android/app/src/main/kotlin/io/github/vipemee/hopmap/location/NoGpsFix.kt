package io.github.vipemee.hopmap.location

/**
 * MV4: "no GPS signal" detection (pure, unit-tested). The beta32 log has a 23 minute hole where cycles ran every 64 to 119 s but only coarse
 * or fused fixes arrived (10000 m, or 50 to 98 m without speed): all rejected, the phone fell back on the accelerometer, stayed "walking" and
 * explained nothing. A cycle is UNUSABLE when it produced no fix at all, a coarse fix, or a non-GPS fix while moving or soon after a
 * GPS one (the rejections the acceptance rule makes for a missing GPS signal). After [minCycles] unusable cycles in a row the phone is in the no-fix state: the movement
 * state is "unknown" (the state machine is not fed accelerometer guesses), the cycles back off, the status says "no GPS since HH:MM", and the
 * first usable fix afterwards carries the gap reason `no_gps_fix`.
 */
object NoGpsFix {

    class State(val streak: Int = 0, val sinceMs: Long = 0L) {
        fun active(minCycles: Int) = minCycles > 0 && streak >= minCycles
    }

    class Step(val state: State, val becameActive: Boolean, val recovered: Boolean, val inNoFix: Boolean)

    /** [verdict] null = the cycle produced no fix at all (exception). A duplicate or a stale repeat is a usable (just redundant) fix. */
    fun usable(verdict: PositionAcceptance.Verdict?): Boolean = when (verdict) {
        null, PositionAcceptance.Verdict.REJECT_COARSE, PositionAcceptance.Verdict.REJECT_NON_GPS_MOVING,
        PositionAcceptance.Verdict.REJECT_NON_GPS_AFTER_GPS -> false // A4: refused for the missing GPS as well
        else -> true
    }

    /** The next check: at least [noFixMs] without a GPS signal; but during a drive that other positions show (GW2), at most [rideMs]. */
    fun interval(plannedMs: Long, inNoFix: Boolean, noFixMs: Long, rideWithoutGps: Boolean, rideMs: Long): Long = when {
        rideWithoutGps -> if (rideMs > 0L) minOf(plannedMs, rideMs) else plannedMs
        inNoFix -> maxOf(plannedMs, noFixMs)
        else -> plannedMs
    }

    fun advance(st: State, usable: Boolean, nowMs: Long, minCycles: Int): Step {
        if (usable) {
            val was = st.active(minCycles)
            return Step(State(), becameActive = false, recovered = was, inNoFix = false)
        }
        val next = State(st.streak + 1, if (st.streak == 0) nowMs else st.sinceMs)
        val now = next.active(minCycles)
        return Step(next, becameActive = now && !st.active(minCycles), recovered = false, inNoFix = now)
    }
}
