package io.github.vipemee.hopmap.location

/**
 * F6 + F7: two reasons to look again soon instead of waiting a whole stopped interval. Pure.
 *  - a displacement was seen while the state is still STOPPED (the phone moved but no speed said so): the next check comes within [dispCapMs];
 *  - the last cycle ended with a coarse fix only (the 5 s wait ran out indoors): ONE retry after 60 to 90 s; if that one is coarse too, the
 *    normal interval resumes (no retry loop, the battery cost is bounded to one extra wait per hole).
 */
object NextCycle {
    const val RETRY_NONE = 0
    const val RETRY_ARMED = 1
    const val RETRY_SPENT = 2

    /** The retry state after a cycle: a usable fix clears it, a coarse cycle arms it once, a coarse retry spends it. */
    fun retryAfter(prev: Int, coarse: Boolean): Int = when {
        !coarse -> RETRY_NONE
        prev == RETRY_NONE -> RETRY_ARMED
        else -> RETRY_SPENT
    }

    /** [rnd] in 0..1 picks the retry delay inside [retryMinMs]..[retryMaxMs]. */
    fun cap(plannedMs: Long, state: MovementState, dispSeen: Boolean, dispCapMs: Long, retry: Int, retryMinMs: Long, retryMaxMs: Long, rnd: Double): Long {
        var n = plannedMs
        if (state == MovementState.STOPPED && dispSeen && dispCapMs > 0L) n = minOf(n, dispCapMs)
        if (retry == RETRY_ARMED && retryMaxMs > 0L) n = minOf(n, retryMinMs + ((retryMaxMs - retryMinMs).coerceAtLeast(0L) * rnd.coerceIn(0.0, 1.0)).toLong())
        return n
    }

    /** What a cycle leaves for the next planning (persisted): the retry state and whether a displacement was seen. */
    fun note(context: android.content.Context, coarse: Boolean, dispSeen: Boolean) {
        val s = io.github.vipemee.hopmap.auth.SecureStore
        s.saveCoarseRetry(context, retryAfter(s.loadCoarseRetry(context), coarse))
        s.saveDisplacementSeen(context, dispSeen)
        AfterTripWatch.noteCheck(context, coarse) // AT1: indoors, the watch slows down
    }

    fun capFor(context: android.content.Context, state: MovementState, plannedMs: Long): Long {
        val s = io.github.vipemee.hopmap.auth.SecureStore
        val m = io.github.vipemee.hopmap.auth.MvSettings
        return cap(
            plannedMs, state, s.loadDisplacementSeen(context), m.ms(context, m.NEXT_AFTER_DISP_S), s.loadCoarseRetry(context),
            m.ms(context, m.RETRY_MIN_S), m.ms(context, m.RETRY_MAX_S), java.util.concurrent.ThreadLocalRandom.current().nextDouble(),
        )
    }
}
