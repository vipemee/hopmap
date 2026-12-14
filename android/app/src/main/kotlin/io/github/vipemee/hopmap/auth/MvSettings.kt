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

    val ALL: List<S> = listOf(
        MAX_GPS_SPEED, MAX_GPS_SPEED_ACC, PROBATION, PROBATION_ACC, PROBATION_DELAY, BIKE_SPEED, BIKE_MAX_STEPS,
        FAR_ACC, FAR_SPEED, FAR_FACTOR, GNSS_FAST_SPEED, GNSS_STATION_GRACE,
    )

    fun get(context: Context, s: S): Float = SecureStore.loadAdvFloat(context, s.key, s.def)
    fun put(context: Context, s: S, v: Float) = SecureStore.saveAdvFloat(context, s.key, v)
    fun flag(context: Context, s: S): Boolean = get(context, s) != 0f
    fun ms(context: Context, s: S): Long = (get(context, s) * 1000f).toLong()
}
