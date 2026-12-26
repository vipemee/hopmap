package io.github.vipemee.hopmap.sync

import io.github.vipemee.hopmap.location.MovementState

/**
 * F3-3: which alarm types arm the next wake-up (pure, unit-tested).
 *
 * - `setAlarmClock` is EXACT, fires in Doze and shows the alarm icon: it is kept only where timing
 *   matters, i.e. while walking or in a vehicle (fix intervals of 15 s to 2 min cannot wait for the
 *   inexact window, and the other type is limited by Android to about one alarm per 9 minutes while
 *   the device is idle). It is the user setting `use_alarm_clock`, default on.
 * - `setAndAllowWhileIdle` is INEXACT (the system batches it), needs no exact-alarm permission and
 *   still fires in Doze: it is always armed, unless the next type is allowed.
 * - `setExactAndAllowWhileIdle` (OF-A2): exact, no alarm icon. While stopped it replaces the inexact one when Android allows
 *   exact alarms to the app (a battery-optimisation exemption is enough). The inexact window made the check of a still phone
 *   come up to several minutes late. Deep Doze may still limit how often it fires: that part is the system's.
 */
object AlarmPolicy {

    /** [exactIdle]: the while-idle alarm is asked with the exact type. */
    class Plan(val alarmClock: Boolean, val whileIdle: Boolean, val exactIdle: Boolean = false)

    /**
     * [stoppedExact] (F5-5, Advanced setting, default off): also use the exact alarm while stopped, the
     * cheapest fix if Doze or the standby bucket delay the inexact one too much. [watched] (F6): while
     * someone is watching, fixes come every 15 to 30 s, so the exact alarm is needed like in a vehicle. [afterTrip] (AT1):
     * same during the after-trip watch, because Doze spaces the while-idle alarms by minutes and only setAlarmClock is not held back.
     */
    fun decide(state: MovementState, useAlarmClockSetting: Boolean, stoppedExact: Boolean = false, watched: Boolean = false, exactIdleAllowed: Boolean = false, afterTrip: Boolean = false): Plan {
        val exactNeeded = state != MovementState.STOPPED || stoppedExact || watched || afterTrip
        val clock = useAlarmClockSetting && exactNeeded
        return Plan(alarmClock = clock, whileIdle = true, exactIdle = !clock && exactIdleAllowed)
    }
}
