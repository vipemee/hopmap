package io.github.vipemee.hopmap.location

/** A1: what the recording loop does when a motion sensor fires during its wait. Pure, unit-tested. */
object MotionTrigger {
    /** The sensor says that a still phone begins to move. While it already walks or drives this is no news: the planned checks go on. */
    fun counts(state: MovementState): Boolean = state == MovementState.STOPPED

    /**
     * The wait before the check that a movement asks for: not sooner than [minGapMs] after the start of the last one (the sensor can fire in a
     * storm), but never later than the check that was planned anyway ([dueMs]).
     */
    fun waitMs(nowMs: Long, lastCycleMs: Long, minGapMs: Long, dueMs: Long): Long = (minOf(lastCycleMs + minGapMs, dueMs) - nowMs).coerceAtLeast(0L)
}
