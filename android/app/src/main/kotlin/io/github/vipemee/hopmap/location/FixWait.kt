package io.github.vipemee.hopmap.location

/**
 * B3-3: how much longer a fix acquisition may wait. Pure, tested.
 * - no fix yet: until the timeout;
 * - a fix has come: [maxWaitMs] after the first one, never beyond the timeout;
 * - the best fix so far is coarser than [maxAccuracyM] (or has no accuracy): the wait ends [maxWaitMs] after the START (a coarse
 *   fix is not worth more GPS time), or at once when that moment has already passed.
 * Returns the milliseconds still to wait (0 or less: stop now).
 */
object FixWait {
    /**
     * MV12: the wait ceiling after the first fix: [extendedMs] instead of [baseMs] while [enabled], the state is not stopped and at least
     * [minSatellites] satellites are used in the fix; otherwise [baseMs] (never shorter than the base).
     */
    fun effectiveMaxWaitMs(baseMs: Long, extendedMs: Long, satellitesUsed: Int, minSatellites: Int, stopped: Boolean, enabled: Boolean): Long =
        if (enabled && !stopped && satellitesUsed >= minSatellites && minSatellites > 0) maxOf(baseMs, extendedMs) else baseMs

    fun remainingMs(nowMs: Long, startMs: Long, firstFixMs: Long, bestAccuracyM: Float?, maxWaitMs: Long, timeoutMs: Long, maxAccuracyM: Float): Long {
        val hardEnd = startMs + timeoutMs
        if (firstFixMs <= 0L) return hardEnd - nowMs
        var end = firstFixMs + maxWaitMs
        if (bestAccuracyM == null || bestAccuracyM > maxAccuracyM) end = minOf(end, maxOf(startMs + maxWaitMs, firstFixMs))
        return minOf(end, hardEnd) - nowMs
    }
}
