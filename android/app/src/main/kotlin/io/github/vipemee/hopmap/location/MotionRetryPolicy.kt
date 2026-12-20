package io.github.vipemee.hopmap.location

/**
 * BF2: after a cycle woken by significant motion (or by a previous retry) that produced no acceptable fix
 * (coarse network/fused fix rejected, REJECT_COARSE), retry soon with a longer GPS wait instead of
 * sleeping for the stopped interval. The number of retries per motion trigger is capped so a phone
 * moved on a desk does not drain the battery. Pure, unit-tested. All values come from settings.
 */
object MotionRetryPolicy {
    data class Decision(
        /** The next cycle is a retry (it uses the long GPS wait). */
        val retry: Boolean,
        /** Delay before the next cycle. */
        val intervalMs: Long,
        /** Retries done for the current motion trigger, to pass back in on the next cycle. */
        val retriesDone: Int,
    )

    fun decide(
        woken: Boolean, // this cycle was started by a significant-motion trigger
        wasRetry: Boolean, // this cycle was itself a retry
        accepted: Boolean, // the fix of this cycle was accepted (displayed / recorded)
        retriesDone: Int,
        maxRetries: Int,
        retryDelayMs: Long,
        normalIntervalMs: Long,
    ): Decision {
        if (accepted || (!woken && !wasRetry)) return Decision(false, normalIntervalMs, 0)
        val done = if (wasRetry) retriesDone else 0 // a new motion trigger starts a new series
        if (done >= maxRetries) return Decision(false, normalIntervalMs, 0)
        return Decision(true, minOf(retryDelayMs, normalIntervalMs), done + 1)
    }
}
