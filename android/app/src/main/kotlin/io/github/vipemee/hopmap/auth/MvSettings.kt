package io.github.vipemee.hopmap.auth

import android.content.Context
import io.github.vipemee.hopmap.R

/**
 * PRIORITY 0c (MV1..MV6): the Advanced settings added for the movement, parking, gap and upload fixes. One table so that the
 * Settings screen, the Reset and the loaders stay in step. Values are stored as floats; a flag is 0 or 1; times are in the
 * unit of the label (seconds unless the label says minutes).
 */
object MvSettings {

    class S(val key: String, val def: Float, val label: Int)

    // MV1
    val MAX_GPS_SPEED = S("mv_max_gps_speed_mps", 100f, R.string.set_mv_max_gps_speed)
    val MAX_GPS_SPEED_ACC = S("mv_max_gps_speed_acc_m", 30f, R.string.set_mv_max_gps_speed_acc)
    val PROBATION = S("mv_probation", 1f, R.string.set_mv_probation)
    val PROBATION_ACC = S("mv_probation_acc_m", 15f, R.string.set_mv_probation_acc)
    val PROBATION_DELAY = S("mv_probation_delay_s", 12f, R.string.set_mv_probation_delay)
    val BIKE_SPEED = S("mv_bike_speed_mps", 2.5f, R.string.set_mv_bike_speed)
    val BIKE_MAX_STEPS = S("mv_bike_max_steps_per_s", 0.3f, R.string.set_mv_bike_steps)
    val FAR_ACC = S("mv_far_acc_m", 100f, R.string.set_mv_far_acc)
    val FAR_SPEED = S("mv_far_speed_mps", 4f, R.string.set_mv_far_speed)
    val FAR_FACTOR = S("mv_far_disp_factor", 5f, R.string.set_mv_far_factor)
    val GNSS_FAST_SPEED = S("mv_gnss_fast_speed_mps", 10f, R.string.set_mv_gnss_fast_speed)
    val GNSS_STATION_GRACE = S("mv_gnss_station_grace_s", 300f, R.string.set_mv_gnss_grace)

    // MV2
    val SLOW_SPEED = S("mv_slow_speed_mps", 0.5f, R.string.set_mv_slow_speed)
    val SLOW_FIXES = S("mv_slow_fixes", 2f, R.string.set_mv_slow_fixes)
    val SLOW_WINDOW = S("mv_slow_window_s", 300f, R.string.set_mv_slow_window)
    val FAST_DOWNGRADE = S("mv_fast_downgrade_s", 120f, R.string.set_mv_fast_downgrade)

    // MV3
    val PARK_NEAR_S = S("mv_parking_walk_near_s", 3600f, R.string.set_mv_park_near_s)
    val PARK_NEAR_M = S("mv_parking_near_m", 150f, R.string.set_mv_park_near_m)
    val DENSE_GAP = S("mv_dense_gap_s", 120f, R.string.set_mv_dense_gap)
    val PARK_SOFT_GAP = S("mv_parking_soft_gap_s", 600f, R.string.set_mv_park_soft_gap)
    val PARK_STOPPED = S("mv_parking_stopped_s", 180f, R.string.set_mv_park_stopped)

    // MV4
    val NOFIX_CYCLES = S("mv_nofix_cycles", 3f, R.string.set_mv_nofix_cycles)
    val NOFIX_INTERVAL = S("mv_nofix_interval_s", 180f, R.string.set_mv_nofix_interval)

    // MV6
    val RING_LINES = S("mv_ring_lines", 1500f, R.string.set_mv_ring_lines)
    val LOG_THROTTLE = S("mv_log_throttle_s", 300f, R.string.set_mv_log_throttle)

    // MV8
    val STILL_STOP = S("mv_still_stop", 1f, R.string.set_mv_still_stop)
    val STILL_FIRST_CYCLE = S("mv_still_first_cycle", 1f, R.string.set_mv_still_first_cycle)

    // MV9
    val WALK_EVIDENCE = S("mv_walk_needs_evidence", 1f, R.string.set_mv_walk_evidence)

    // ST2
    val LOCK_RETRY = S("mv_lock_retry_s", 1.5f, R.string.set_mv_lock_retry)

    // MV11
    val OVERDUE_FACTOR = S("mv_overdue_factor", 2f, R.string.set_mv_overdue_factor)
    val OVERDUE_MIN = S("mv_overdue_min_s", 30f, R.string.set_mv_overdue_min)

    // MV12
    val EXT_WAIT = S("mv_fixwait_ext", 1f, R.string.set_mv_fixwait_ext)
    val EXT_WAIT_S = S("mv_fixwait_ext_s", 10f, R.string.set_mv_fixwait_ext_s)
    val EXT_MIN_SAT = S("mv_fixwait_ext_sats", 8f, R.string.set_mv_fixwait_ext_sats)

    // MV13
    val GNSS_GPS_ONLY = S("mv_gnss_gps_only", 1f, R.string.set_mv_gnss_gps_only)

    val ALL: List<S> = listOf(
        MAX_GPS_SPEED, MAX_GPS_SPEED_ACC, PROBATION, PROBATION_ACC, PROBATION_DELAY, BIKE_SPEED, BIKE_MAX_STEPS,
        FAR_ACC, FAR_SPEED, FAR_FACTOR, GNSS_FAST_SPEED, GNSS_STATION_GRACE,
        SLOW_SPEED, SLOW_FIXES, SLOW_WINDOW, FAST_DOWNGRADE,
        PARK_NEAR_S, PARK_NEAR_M, DENSE_GAP, PARK_SOFT_GAP, PARK_STOPPED, NOFIX_CYCLES, NOFIX_INTERVAL,
        RING_LINES, LOG_THROTTLE, STILL_STOP, STILL_FIRST_CYCLE, WALK_EVIDENCE, LOCK_RETRY, OVERDUE_FACTOR, OVERDUE_MIN, EXT_WAIT, EXT_WAIT_S, EXT_MIN_SAT, GNSS_GPS_ONLY,
    )

    fun get(context: Context, s: S): Float = SecureStore.loadAdvFloat(context, s.key, s.def)
    fun put(context: Context, s: S, v: Float) = SecureStore.saveAdvFloat(context, s.key, v)
    fun flag(context: Context, s: S): Boolean = get(context, s) != 0f
    fun ms(context: Context, s: S): Long = (get(context, s) * 1000f).toLong()
}
