package io.github.vipemee.hopmap.location

/**
 * MV8 (pure, unit-tested): a phone that lies still leaves `vehicle` even when no good GPS fix arrives.
 *
 * The beta34 log (2026-12-15) held `vehicle` for 38 and 25 minutes after the car stopped: only coarse or non-GPS fixes came,
 * the "no GPS signal" mode stopped feeding the state machine, and the accelerometer ("no movement for 60-90 s", moving=false)
 * was never asked. Rule: the state is `vehicle`, the still detector reports stillness (its own delay, `still_after_ms`, 90 s by
 * default) and THIS cycle brought no good GPS fix (nor does the continuous GNSS have a recent GPS speed): the phone is stopped.
 * A good GPS fix is never overruled: it goes through the normal rules (red light, slow downgrade).
 *
 * Both values are settings (Advanced, Reset).
 */
object StillStop {

    class Params(
        /** The rule is on. */
        val enabled: Boolean = true,
        /** While the state is vehicle and the phone is still, the "no GPS signal" mode starts at the first unusable cycle (0 = use [noFixCycles]). */
        val firstCoarseCycle: Boolean = true,
    )

    /** A fix that can speak for the ground motion: a GPS fix at least this accurate (m). */
    fun goodGps(provider: String?, accuracyM: Float?, maxAccM: Float): Boolean =
        provider == "gps" && accuracyM != null && accuracyM > 0f && accuracyM <= maxAccM

    /** True when the state must go to stopped now. [goodGpsNow]: this cycle (or the continuous GNSS) has a good GPS fix. */
    fun shouldStop(state: MovementState, stillDetected: Boolean, goodGpsNow: Boolean, p: Params): Boolean =
        p.enabled && state == MovementState.VEHICLE && stillDetected && !goodGpsNow

    /** Number of unusable cycles that start the "no GPS signal" mode: 1 for a still phone in vehicle state, else the configured number. */
    fun noFixCycles(configured: Int, state: MovementState, stillDetected: Boolean, p: Params): Int =
        if (p.enabled && p.firstCoarseCycle && state == MovementState.VEHICLE && stillDetected) 1 else configured
}
