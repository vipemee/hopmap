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
    val OVERDUE_FACTOR = S("mv_overdue_factor", 1.5f, R.string.set_mv_overdue_factor)
    val OVERDUE_MIN = S("mv_overdue_min_s", 25f, R.string.set_mv_overdue_min)

    // MV12
    val EXT_WAIT = S("mv_fixwait_ext", 1f, R.string.set_mv_fixwait_ext)
    val EXT_WAIT_S = S("mv_fixwait_ext_s", 12f, R.string.set_mv_fixwait_ext_s)
    val EXT_MIN_SAT = S("mv_fixwait_ext_sats", 8f, R.string.set_mv_fixwait_ext_sats)

    // MV13
    val GNSS_GPS_ONLY = S("mv_gnss_gps_only", 1f, R.string.set_mv_gnss_gps_only)

    // F1
    val STEP_BATCH_S = S("mv_step_batch_s", 600f, R.string.set_mv_step_batch)
    val STEP_FLUSH_WAIT_S = S("mv_step_flush_wait_s", 1.5f, R.string.set_mv_step_flush_wait)
    val STEP_ALIVE_H = S("mv_step_alive_h", 48f, R.string.set_mv_step_alive)

    // F5
    val HOLD_SHORT_S = S("mv_hold_short_s", 300f, R.string.set_mv_hold_short)
    val HOLD_FAST_MPS = S("mv_hold_fast_mps", 8f, R.string.set_mv_hold_fast_mps)
    val HOLD_FAST_HITS = S("mv_hold_fast_hits", 3f, R.string.set_mv_hold_fast_hits)
    val LOWSAT_MAX = S("mv_lowsat_max", 4f, R.string.set_mv_lowsat_max)
    val LOWSAT_S = S("mv_lowsat_s", 120f, R.string.set_mv_lowsat_s)
    val SLOW_IMPLIED_MPS = S("mv_slow_implied_mps", 2f, R.string.set_mv_slow_implied)
    val SLOW_IMPLIED_SPAN_S = S("mv_slow_implied_span_s", 60f, R.string.set_mv_slow_implied_span)
    val ONE_SLOW_DOWNGRADE_S = S("mv_one_slow_downgrade_s", 60f, R.string.set_mv_one_slow_downgrade)

    // F6
    val DISP_MIN_DT_S = S("mv_disp_min_dt_s", 120f, R.string.set_mv_disp_dt)
    val DISP_FACTOR = S("mv_disp_factor", 5f, R.string.set_mv_disp_factor)
    val DISP_MIN_MPS = S("mv_disp_min_mps", 2.5f, R.string.set_mv_disp_mps)
    val DISP_MAX_ACC = S("mv_disp_max_acc_m", 30f, R.string.set_mv_disp_acc)
    val WALK_PROBATION = S("mv_walk_probation", 1f, R.string.set_mv_walk_probation)
    val ZERO_DISP_MIN = S("mv_zero_disp_min_mps", 0.8f, R.string.set_mv_zero_disp_min)
    val ZERO_DISP_MAX = S("mv_zero_disp_max_mps", 2.5f, R.string.set_mv_zero_disp_max)
    val NEXT_AFTER_DISP_S = S("mv_next_after_disp_s", 60f, R.string.set_mv_next_after_disp)
    val BORROW_GPS_ONLY = S("mv_borrow_gps_only", 1f, R.string.set_mv_borrow_gps_only)
    val BORROW_MAX_AGE_S = S("mv_borrow_max_age_s", 10f, R.string.set_mv_borrow_max_age)

    // F7
    val RETRY_MIN_S = S("mv_retry_min_s", 60f, R.string.set_mv_retry_min)
    val RETRY_MAX_S = S("mv_retry_max_s", 90f, R.string.set_mv_retry_max)
    val EXT_WAIT_STOPPED = S("mv_fixwait_ext_stopped", 1f, R.string.set_mv_fixwait_ext_stopped)
    val STATIONARY_JUMP_VEHICLE = S("mv_stationary_jump_in_vehicle", 0f, R.string.set_mv_stationary_jump_vehicle)
    val GNSS_AT_PROBATION = S("mv_gnss_at_probation", 1f, R.string.set_mv_gnss_at_probation)
    // UI-A3: the trace screen, same words as the viewer (gap, stay)
    val TRACE_GAP_S = S("trace_gap_s", 600f, R.string.set_trace_gap)
    val TRACE_GAP_SAME_M = S("trace_gap_same_place_m", 100f, R.string.set_trace_gap_same)
    val TRACE_GAP_LONG_H = S("trace_gap_long_h", 12f, R.string.set_trace_gap_long)
    val TRACE_GAP_MPS = S("trace_gap_max_mps", 55f, R.string.set_trace_gap_mps)
    val TRACE_GAP_MIN_M = S("trace_gap_min_dist_m", 200f, R.string.set_trace_gap_dist)
    val TRACE_STAY_R_MIN = S("trace_stay_r_min_m", 30f, R.string.set_trace_stay_rmin)
    val TRACE_STAY_R_MAX = S("trace_stay_r_max_m", 100f, R.string.set_trace_stay_rmax)
    // CR-S1: shared exports (diagnostic backup, GPX) hold the trace in clear
    val EXPORT_KEEP_S = S("export_keep_s", 600f, R.string.set_export_keep)
    // CR-B4: the battery_low warning ends at this level (or when charging)
    val GASP_BATTERY_OK_PCT = S("gasp_battery_ok_pct", 20f, R.string.set_gasp_battery_ok)
    // CR-B10: hard limit of the wake lock held by an alarm cycle
    val CYCLE_WAKELOCK_S = S("cycle_wakelock_s", 120f, R.string.set_cycle_wakelock)
    // UI-A3b: the pond look and the hop
    val TRACE_ARC_VERTICES = S("trace_arc_vertices", 40000f, R.string.set_trace_arc_vertices)
    val TRACE_HOP_MS = S("trace_hop_ms", 450f, R.string.set_trace_hop_ms)
    val TRACE_SIDE_PCT = S("trace_side_tap_pct", 50f, R.string.set_trace_side_pct)
    // UI-A3b-10A: read this phone's own hist/ back when My trace opens (its own MLS messages cannot be decrypted by it: off)
    val HIST_READ_ON_OPEN = S("hist_read_on_open", 0f, R.string.set_hist_read_on_open)
    // UI-A3b-8B: My trace opens on the last movement: this many hours before the last moving pad

    // OF-A1: the alarm wakes the recording loop at the due time and waits this long for it to answer (0 = the older rule: grace, then the alarm)
    val SERVICE_WAKE_S = S("service_wake_wait_s", 10f, R.string.set_service_wake_wait)
    // OF-A2: exact while-idle alarm while stopped, when Android allows it
    val STOPPED_EXACT_IDLE = S("stopped_exact_idle", 1f, R.string.set_stopped_exact_idle)
    // OF-A5: quick checks after a motion trigger that found the phone still in place
    val FOLLOW_MAX = S("motion_follow_max", 3f, R.string.set_motion_follow_max)
    val FOLLOW_S = S("motion_follow_s", 90f, R.string.set_motion_follow_s)
    // OF-A3: steps plus a real displacement mean walking even when the GPS speed reads 0
    val WALK_STEPS = S("mv_walk_steps_per_s", 0.5f, R.string.set_mv_walk_steps)
    // OF-A6: two positions closer in time than this are one
    val NEAR_DUP_S = S("near_duplicate_s", 2f, R.string.set_near_duplicate)

    // VE1: walking steps end the vehicle state
    val STEPS_EXIT_PER_S = S("mv_steps_exit_per_s", 1f, R.string.set_mv_steps_exit)
    val STEPS_EXIT_FIXES = S("mv_steps_exit_fixes", 2f, R.string.set_mv_steps_exit_fixes)
    val STEPS_EXIT_MIN = S("mv_steps_exit_min_steps", 30f, R.string.set_mv_steps_exit_min)
    val STEPS_EXIT_MAX_MPS = S("mv_steps_exit_max_mps", 2.5f, R.string.set_mv_steps_exit_mps)
    val STEPS_EXIT_MAX_PER_S = S("mv_steps_exit_max_per_s", 4f, R.string.set_mv_steps_exit_max)
    val STEPS_EXIT_GAP_S = S("mv_steps_exit_gap_s", 300f, R.string.set_mv_steps_exit_gap)
    // VE4: steps on a point still labelled vehicle: the car was already parked
    val PARK_WALK_STEPS = S("mv_parking_walk_steps", 15f, R.string.set_mv_park_walk_steps)

    // DS1 to DS4: the start of a drive is seen sooner
    val PROBATION_MAX = S("mv_probation_max", 2f, R.string.set_mv_probation_max)
    val TWO_CHECKS = S("mv_two_checks_now", 1f, R.string.set_mv_two_checks)
    val STEP_STALE_S = S("mv_step_stale_s", 20f, R.string.set_mv_step_stale)
    val NO_STEPS_MPS = S("mv_no_steps_mps", 1.5f, R.string.set_mv_no_steps_mps)
    val NO_STEPS_FACTOR = S("mv_no_steps_factor", 2f, R.string.set_mv_no_steps_factor)
    val NO_STEPS_MIN_S = S("mv_no_steps_min_s", 45f, R.string.set_mv_no_steps_min)
    // DS5, DS6: a drive that leaves the parked place, and a drive the state missed
    val PARK_LEAVE_M = S("mv_parking_leave_m", 100f, R.string.set_mv_park_leave)
    val PARK_LEAVE_CHECKS = S("mv_parking_leave_checks", 3f, R.string.set_mv_park_leave_checks)
    val PARK_DRIVE_LEG_M = S("mv_parking_drive_leg_m", 100f, R.string.set_mv_park_leg)
    val PARK_DRIVE_STEPS = S("mv_parking_drive_steps_100m", 30f, R.string.set_mv_park_drive_steps)

    // AT1: after a trip, keep checking for a while
    val AFTER_TRIP_MIN = S("after_trip_min", 20f, R.string.set_after_trip_min)
    val AFTER_TRIP_S = S("after_trip_interval_s", 90f, R.string.set_after_trip_interval)
    val AFTER_TRIP_COARSE_CHECKS = S("after_trip_coarse_checks", 3f, R.string.set_after_trip_coarse_checks)
    val AFTER_TRIP_COARSE_S = S("after_trip_coarse_interval_s", 180f, R.string.set_after_trip_coarse_interval)
    // AT2: the wake-up motion-detect sensor, armed while stopped
    val MOTION_DETECT = S("motion_detect_wake", 1f, R.string.set_motion_detect_wake)

    // FW: the bubble of a tapped group member: how long it waits for news, and the age under which there is nothing to wait for
    val MAP_WAIT_S = S("map_watch_wait_s", 330f, R.string.set_map_watch_wait)
    val MAP_FRESH_S = S("map_watch_fresh_s", 60f, R.string.set_map_watch_fresh)

    // SB: up to this long a stillness is told as a duration, beyond it by its start time
    val STILL_SINCE_MIN = S("map_still_since_min", 60f, R.string.set_map_still_since)

    // R1: the alarm starts the recording service again
    val RESTART_MAX = S("service_restart_max", 6f, R.string.set_service_restart_max)
    val RESTART_WAIT_S = S("service_restart_wait_s", 300f, R.string.set_service_restart_wait)
    val RESTART_WARN = S("service_restart_warn", 1f, R.string.set_service_restart_warn)
    // R2: a still phone that is somewhere else
    val STILL_MOVE_M = S("still_move_m", 75f, R.string.set_still_move)
    val STILL_MOVE_NET_M = S("still_move_net_m", 300f, R.string.set_still_move_net)
    val STILL_STOP_SEEN_S = S("still_stop_seen_s", 30f, R.string.set_still_stop_seen)
    val CONFIRM_BY_DISTANCE = S("mv_confirm_by_distance", 2f, R.string.set_mv_confirm_distance)
    val DAEMON_PROBATION = S("mv_daemon_probation", 1f, R.string.set_mv_daemon_probation)
    // R3: a fix received now may have been measured minutes ago
    val FIX_MAX_AGE_S = S("mv_fix_max_age_s", 30f, R.string.set_mv_fix_max_age)

    // GW1: a non-GPS fix that would be refused does not end the wait for the GPS
    val GPS_FIRST = S("mv_gps_first", 1f, R.string.set_mv_gps_first)
    // GW2: no GPS, but precise non-GPS fixes that follow each other like a drive
    val NONGPS_RIDE_LEGS = S("mv_nongps_ride_legs", 2f, R.string.set_mv_nongps_ride_legs)
    val NONGPS_RIDE_GAP_S = S("mv_nongps_ride_gap_s", 240f, R.string.set_mv_nongps_ride_gap)
    val NONGPS_RIDE_INTERVAL_S = S("mv_nongps_ride_interval_s", 30f, R.string.set_mv_nongps_ride_interval)
    // OC3: a cycle is running while the owner refreshes the map: wait this long for its position
    val MAP_CYCLE_WAIT_S = S("map_cycle_wait_s", 10f, R.string.set_map_cycle_wait)

    // GT: the straight direction: when it comes back after an arrival, and how often it is said aloud
    val DIR_LEAVE_M = S("direction_leave_m", 30f, R.string.set_direction_leave)
    val DIR_SPEAK_S = S("direction_speak_s", 10f, R.string.set_direction_speak)
    val MEET_HOURS = S("meeting_lasts_h", 3f, R.string.set_meet_hours)

    // M2: the GPS that another app already runs
    val FREE_GPS = S("free_gps", 1f, R.string.set_free_gps)
    val FREE_GPS_WALK_S = S("free_gps_walk_s", 30f, R.string.set_free_gps_walk_s)
    val FREE_GPS_WALK_M = S("free_gps_walk_m", 20f, R.string.set_free_gps_walk_m)

    // OC7: no position of any kind for this long in a vehicle: the state shown is "unknown" (0 = never)
    val VEHICLE_LOST_MIN = S("vehicle_lost_min", 30f, R.string.set_vehicle_lost)
    // OC7: routine events of one kind within this time are one line of the event list (0 = one line each)
    val EVENT_GROUP_MIN = S("event_group_min", 60f, R.string.set_event_group)

    val ALL: List<S> = listOf(
        VEHICLE_LOST_MIN, EVENT_GROUP_MIN,
        FREE_GPS, FREE_GPS_WALK_S, FREE_GPS_WALK_M,
        DIR_LEAVE_M, DIR_SPEAK_S, MEET_HOURS,
        MAP_CYCLE_WAIT_S,
        GPS_FIRST, NONGPS_RIDE_LEGS, NONGPS_RIDE_GAP_S, NONGPS_RIDE_INTERVAL_S,
        RESTART_MAX, RESTART_WAIT_S, RESTART_WARN, STILL_MOVE_M, STILL_MOVE_NET_M, STILL_STOP_SEEN_S, CONFIRM_BY_DISTANCE, DAEMON_PROBATION, FIX_MAX_AGE_S,
        MAP_WAIT_S, MAP_FRESH_S, STILL_SINCE_MIN,
        AFTER_TRIP_MIN, AFTER_TRIP_S, AFTER_TRIP_COARSE_CHECKS, AFTER_TRIP_COARSE_S, MOTION_DETECT,
        SERVICE_WAKE_S, STOPPED_EXACT_IDLE, FOLLOW_MAX, FOLLOW_S, WALK_STEPS, NEAR_DUP_S,
        MAX_GPS_SPEED, MAX_GPS_SPEED_ACC, PROBATION, PROBATION_ACC, PROBATION_DELAY, BIKE_SPEED, BIKE_MAX_STEPS,
        FAR_ACC, FAR_SPEED, FAR_FACTOR, GNSS_FAST_SPEED, GNSS_STATION_GRACE,
        SLOW_SPEED, SLOW_FIXES, SLOW_WINDOW, FAST_DOWNGRADE,
        PARK_NEAR_S, PARK_NEAR_M, DENSE_GAP, PARK_SOFT_GAP, PARK_STOPPED, NOFIX_CYCLES, NOFIX_INTERVAL,
        RING_LINES, LOG_THROTTLE, STILL_STOP, STILL_FIRST_CYCLE, WALK_EVIDENCE, LOCK_RETRY, OVERDUE_FACTOR, OVERDUE_MIN, EXT_WAIT, EXT_WAIT_S, EXT_MIN_SAT, GNSS_GPS_ONLY,
        STEP_BATCH_S, STEP_FLUSH_WAIT_S, STEP_ALIVE_H,
        RETRY_MIN_S, RETRY_MAX_S, EXT_WAIT_STOPPED, STATIONARY_JUMP_VEHICLE, GNSS_AT_PROBATION,
        DISP_MIN_DT_S, DISP_FACTOR, DISP_MIN_MPS, DISP_MAX_ACC, WALK_PROBATION, ZERO_DISP_MIN, ZERO_DISP_MAX, NEXT_AFTER_DISP_S, BORROW_GPS_ONLY, BORROW_MAX_AGE_S,
        TRACE_GAP_S, TRACE_GAP_SAME_M, TRACE_GAP_LONG_H, TRACE_GAP_MPS, TRACE_GAP_MIN_M, TRACE_STAY_R_MIN, TRACE_STAY_R_MAX, TRACE_ARC_VERTICES, TRACE_HOP_MS, TRACE_SIDE_PCT, HIST_READ_ON_OPEN,
        EXPORT_KEEP_S, GASP_BATTERY_OK_PCT, CYCLE_WAKELOCK_S,
        HOLD_SHORT_S, HOLD_FAST_MPS, HOLD_FAST_HITS, LOWSAT_MAX, LOWSAT_S, SLOW_IMPLIED_MPS, SLOW_IMPLIED_SPAN_S, ONE_SLOW_DOWNGRADE_S,
        STEPS_EXIT_PER_S, STEPS_EXIT_FIXES, STEPS_EXIT_MIN, STEPS_EXIT_MAX_MPS, STEPS_EXIT_MAX_PER_S, STEPS_EXIT_GAP_S, PARK_WALK_STEPS,
        PROBATION_MAX, TWO_CHECKS, STEP_STALE_S, NO_STEPS_MPS, NO_STEPS_FACTOR, NO_STEPS_MIN_S, PARK_LEAVE_M, PARK_LEAVE_CHECKS, PARK_DRIVE_LEG_M, PARK_DRIVE_STEPS,
    )

    /** OC7: the closed blocks of the reference values in the settings (only how they are shown). */
    enum class Group(val title: Int) {
        POSITION(R.string.set_grp_position), MOVEMENT(R.string.set_grp_movement), PACE(R.string.set_grp_pace), TRACE(R.string.set_grp_trace),
        DAYS(R.string.set_grp_days), SHARING(R.string.set_grp_sharing), OTHER(R.string.set_grp_other),
    }

    private val POSITION_KEYS = setOf(
        GPS_FIRST, FIX_MAX_AGE_S, MAP_WAIT_S, MAP_FRESH_S, MAP_CYCLE_WAIT_S, NEAR_DUP_S, MAX_GPS_SPEED, MAX_GPS_SPEED_ACC, GNSS_FAST_SPEED, GNSS_STATION_GRACE,
        EXT_WAIT, EXT_WAIT_S, EXT_MIN_SAT, EXT_WAIT_STOPPED, GNSS_GPS_ONLY, BORROW_GPS_ONLY, BORROW_MAX_AGE_S, FREE_GPS, FREE_GPS_WALK_S, FREE_GPS_WALK_M,
        NONGPS_RIDE_LEGS, NONGPS_RIDE_GAP_S, NOFIX_CYCLES,
    )
    private val PACE_KEYS = setOf(
        RESTART_MAX, RESTART_WAIT_S, RESTART_WARN, AFTER_TRIP_MIN, AFTER_TRIP_S, AFTER_TRIP_COARSE_CHECKS, AFTER_TRIP_COARSE_S, MOTION_DETECT, SERVICE_WAKE_S,
        STOPPED_EXACT_IDLE, FOLLOW_MAX, FOLLOW_S, NOFIX_INTERVAL, NONGPS_RIDE_INTERVAL_S, OVERDUE_FACTOR, OVERDUE_MIN, RETRY_MIN_S, RETRY_MAX_S, NEXT_AFTER_DISP_S,
        CYCLE_WAKELOCK_S,
    )
    private val TRACE_KEYS = setOf(
        DENSE_GAP, TRACE_GAP_S, TRACE_GAP_SAME_M, TRACE_GAP_LONG_H, TRACE_GAP_MPS, TRACE_GAP_MIN_M, TRACE_STAY_R_MIN, TRACE_STAY_R_MAX, TRACE_ARC_VERTICES,
        TRACE_HOP_MS, TRACE_SIDE_PCT, HIST_READ_ON_OPEN,
    )
    private val DAYS_KEYS = setOf(
        PARK_NEAR_S, PARK_NEAR_M, PARK_SOFT_GAP, PARK_STOPPED, PARK_WALK_STEPS, PARK_LEAVE_M, PARK_LEAVE_CHECKS, PARK_DRIVE_LEG_M, PARK_DRIVE_STEPS,
    )
    private val OTHER_KEYS = setOf(DIR_LEAVE_M, DIR_SPEAK_S, MEET_HOURS, RING_LINES, LOG_THROTTLE, LOCK_RETRY, EXPORT_KEEP_S, GASP_BATTERY_OK_PCT, EVENT_GROUP_MIN)

    fun group(s: S): Group = when (s) {
        in POSITION_KEYS -> Group.POSITION
        in PACE_KEYS -> Group.PACE
        in TRACE_KEYS -> Group.TRACE
        in DAYS_KEYS -> Group.DAYS
        in OTHER_KEYS -> Group.OTHER
        else -> Group.MOVEMENT
    }

    fun get(context: Context, s: S): Float = SecureStore.loadAdvFloat(context, s.key, s.def)
    fun put(context: Context, s: S, v: Float) = SecureStore.saveAdvFloat(context, s.key, v)
    fun flag(context: Context, s: S): Boolean = get(context, s) != 0f
    fun ms(context: Context, s: S): Long = (get(context, s) * 1000f).toLong()
}
