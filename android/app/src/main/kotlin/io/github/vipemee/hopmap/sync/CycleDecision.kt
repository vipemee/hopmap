package io.github.vipemee.hopmap.sync

/**
 * F5: what a sync alarm should do about the recording cycle (pure, unit-tested). The inputs are read
 * BEFORE the alarm's own safety net touches the stored schedule.
 */
object CycleDecision {

    enum class Action {
        /** The foreground service is alive and on time: it runs the cycle. */
        LEAVE_TO_SERVICE,
        /** The service is overdue (its wait runs on the uptime clock, which deep sleep stops): run the cycle here. */
        RUN_SERVICE_OVERDUE,
        /** Paced mode and the next fix is not due yet: this wake-up was for the upload slot only. */
        SLOT_ONLY,
        /** Run the cycle here. */
        RUN,
    }

    /**
     * MV11: the grace before the alarm takes over a late service = [factor] times the planned interval, at least [minMs], never more than the
     * fixed [fixedMs] (the older rule, 120 s). A vehicle cycle planned at 15-30 s is taken over after about 45-60 s instead of 120+ s.
     * [plannedMs] <= 0 (unknown) or a factor of 0 keeps the fixed grace.
     */
    fun graceFor(plannedMs: Long, factor: Float, minMs: Long, fixedMs: Long): Long =
        if (plannedMs <= 0L || factor <= 0f) fixedMs else (plannedMs * factor).toLong().coerceAtLeast(minMs).coerceAtMost(fixedMs.coerceAtLeast(minMs))

    /** OF-A1: the service is alive and its cycle is due (or a second away): the alarm wakes it instead of leaving it asleep. */
    fun wakeService(serviceRunning: Boolean, fixDueBeforeMs: Long, nowMs: Long): Boolean =
        serviceRunning && fixDueBeforeMs > 0L && nowMs >= fixDueBeforeMs - 1_000L

    /**
     * C2: two alarms are armed for the same moment and both may be delivered: the second one, within [dedupeMs] of a cycle, does nothing. A cycle
     * that was due and that nobody has run since ([lastCycleMs] is before [fixDueBeforeMs]) is no duplicate, however short the interval: a late
     * service used to be taken over after 25 s, then refused here until 60 s.
     */
    fun duplicate(lastCycleMs: Long, fixDueBeforeMs: Long, nowMs: Long, dedupeMs: Long): Boolean =
        nowMs - lastCycleMs in 1 until dedupeMs && !(fixDueBeforeMs > lastCycleMs && nowMs >= fixDueBeforeMs - 1_000L)

    fun decide(serviceRunning: Boolean, paced: Boolean, fixDueBeforeMs: Long, nowMs: Long, graceMs: Long): Action {
        if (serviceRunning) {
            return if (fixDueBeforeMs <= 0L || nowMs - fixDueBeforeMs < graceMs) Action.LEAVE_TO_SERVICE else Action.RUN_SERVICE_OVERDUE
        }
        return if (paced && nowMs < fixDueBeforeMs) Action.SLOT_ONLY else Action.RUN
    }
}
