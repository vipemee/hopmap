package io.github.vipemee.hopmap.location

/**
 * OF-A5/A6: a motion trigger often fires before the ride really starts (walking to the car): the check then finds the phone
 * still in place, the state stays "stopped" and the next look came only a whole stopped interval later, when the car was
 * already far away. After such a cycle a few quick checks follow. Capped, so a phone moved on a desk costs little.
 * Pure, unit-tested; the values are settings.
 */
object MotionFollowUp {
    class Decision(val followUp: Boolean, val intervalMs: Long, val done: Int)

    /**
     * [woken] this cycle was started by a motion trigger; [wasFollowUp] it was itself a quick check; [done] quick checks already
     * made for this trigger. Nothing is asked once the phone is known to move (the moving interval is short enough).
     */
    fun decide(woken: Boolean, wasFollowUp: Boolean, state: MovementState, done: Int, max: Int, delayMs: Long, normalMs: Long): Decision {
        if (state != MovementState.STOPPED || (!woken && !wasFollowUp) || max <= 0 || delayMs <= 0L) return Decision(false, normalMs, 0)
        val n = if (woken) 0 else done
        if (n >= max || delayMs >= normalMs) return Decision(false, normalMs, 0)
        return Decision(true, delayMs, n + 1)
    }
}
