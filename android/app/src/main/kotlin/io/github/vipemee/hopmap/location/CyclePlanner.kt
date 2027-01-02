package io.github.vipemee.hopmap.location

/**
 * OC7: the ONE place that says when the next check comes, and why. Pure, unit-tested (CyclePlannerTest, PlannerSceneTest).
 * In this order: the pace of the movement; sooner when something asks for it (a displacement, a check without a precise position, a trip that
 * has just ended); the no-GPS pace, or the close checks of a drive without GPS; someone watching; then the quick checks after a motion trigger.
 * [RecordingCycle.planFacts] reads the facts. The due time it gives is only shortened by a movement ([MotionTrigger]) or a new watch request.
 */
object CyclePlanner {

    /** What one check leaves, and the settings. */
    class Facts(
        val state: MovementState,
        /** The state about to be confirmed; null = none. */
        val candidate: MovementState? = null,
        val targets: AdaptiveInterval.Targets = AdaptiveInterval.ACCURATE,
        /** F6: the phone is somewhere else although it is still "stopped". */
        val displacementSeen: Boolean = false,
        val displacementCapMs: Long = 0L,
        /** F7: [NextCycle] retry after a check without a precise position. */
        val coarseRetry: Int = NextCycle.RETRY_NONE,
        val retryMinMs: Long = 0L,
        val retryMaxMs: Long = 0L,
        /** 0..1: where in the retry range. */
        val random: Double = 0.0,
        val afterTrip: AfterTripWatch.State = AfterTripWatch.State(),
        val afterTripParams: AfterTripWatch.Params = AfterTripWatch.Params(),
        val nowMs: Long = 0L,
        /** MV4: no GPS signal. */
        val noFix: Boolean = false,
        val noFixMs: Long = 0L,
        /** GW2: a drive seen only by other positions. */
        val rideWithoutGps: Boolean = false,
        val rideMs: Long = 0L,
        /** F6: the pace asked by someone watching; null = nobody. */
        val watchMs: Long? = null,
    )

    /** The series of quick checks after a motion trigger, and its settings. */
    class Motion(
        /** This check was started by a sensor; [moved]: by the one that means a real movement (significant motion). */
        val woken: Boolean = false,
        val moved: Boolean = false,
        val wasRetry: Boolean = false,
        val wasFollowUp: Boolean = false,
        /** The position of this check was accepted. */
        val accepted: Boolean = true,
        val retriesDone: Int = 0,
        val followUpsDone: Int = 0,
        val retryMax: Int = 0,
        val retryMs: Long = 0L,
        val followMax: Int = 0,
        val followMs: Long = 0L,
    )

    class Plan(
        val delayMs: Long,
        /** BF2: the next check is a retry with the long wait for the GPS. */
        val retry: Boolean = false,
        val retriesDone: Int = 0,
        /** OF-A5: the next check is a quick look at a phone found still in place. */
        val followUp: Boolean = false,
        val followUpsDone: Int = 0,
    )

    /** The delay that follows from the movement alone. */
    fun movementMs(f: Facts): Long {
        val effective = AdaptiveInterval.effectiveState(f.state, f.candidate)
        val asked = NextCycle.cap(
            AdaptiveInterval.next(effective, f.targets), f.state, f.displacementSeen, f.displacementCapMs, f.coarseRetry, f.retryMinMs, f.retryMaxMs, f.random,
        )
        return AfterTripWatch.cap(asked, effective, f.afterTrip, f.nowMs, f.afterTripParams, f.targets.vehicleMs)
    }

    fun plan(f: Facts, m: Motion? = null): Plan {
        val gps = NoGpsFix.interval(movementMs(f), f.noFix, f.noFixMs, f.rideWithoutGps, f.rideMs)
        val normal = if (f.watchMs != null) minOf(gps, f.watchMs) else gps
        if (m == null) return Plan(normal)
        // A missing position is retried first; the quick looks are for a check that worked and found the phone in place.
        val r = MotionRetryPolicy.decide(m.moved, m.wasRetry, m.accepted, m.retriesDone, m.retryMax, m.retryMs, normal)
        if (r.retry) return Plan(r.intervalMs, retry = true, retriesDone = r.retriesDone)
        val l = MotionFollowUp.decide(m.woken || m.wasRetry, m.wasFollowUp, f.state, m.followUpsDone, m.followMax, m.followMs, normal)
        return if (l.followUp) Plan(l.intervalMs, followUp = true, followUpsDone = l.done) else Plan(normal)
    }
}
