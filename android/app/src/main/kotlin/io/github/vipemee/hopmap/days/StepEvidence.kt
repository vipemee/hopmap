package io.github.vipemee.hopmap.days

import java.util.Locale

/**
 * F1: what a step-counter read means. Pure.
 *
 * The 2026-12-17 log showed 127 of 127 reads with a delta of 0 on a phone that walked: a counter that gives 0 for days is
 * NOT proof of "no steps", it is "no data". A zero delta therefore counts as "no steps" only while the counter is ALIVE (it
 * gave a non-zero delta within [aliveWindowMs]); otherwise the step value is UNKNOWN (null): the trace point carries no
 * `steps`, the movement state machine does not lower its bike threshold from it, and the activity guess says so.
 */
object StepEvidence {

    /** The counter proved itself recently: a non-zero delta was read at [lastNonZeroMs] (0 = never). */
    fun alive(lastNonZeroMs: Long, nowMs: Long, aliveWindowMs: Long): Boolean =
        lastNonZeroMs > 0L && nowMs - lastNonZeroMs in 0..aliveWindowMs

    /**
     * The delta between two reads of the cumulative counter: null on the first read (no baseline) or after a reboot (the counter went down:
     * the day total counts the new value, see [StepLedger], but a per-point delta would be wrong).
     */
    fun rawDelta(prevCounter: Long, current: Long): Long? = if (prevCounter >= 0 && current >= prevCounter) current - prevCounter else null

    /** The delta to use: a 0 from a counter that is not alive is unknown (null), never "no steps". */
    fun known(rawDelta: Long?, alive: Boolean): Long? = when {
        rawDelta == null -> null
        rawDelta == 0L && !alive -> null
        else -> rawDelta
    }

    /** Log a read when it carries steps, when the state of the counter changed, or at most once per [everyMs]. */
    fun shouldLog(delta: Long?, aliveBefore: Boolean, aliveAfter: Boolean, sinceLastLogMs: Long, everyMs: Long): Boolean =
        (delta != null && delta > 0L) || aliveBefore != aliveAfter || sinceLastLogMs >= everyMs

    /** The diagnostic line of one read (no coordinates): value, age of the event, time to the first event, age of the baseline. */
    fun diagLine(
        source: String, counter: Long, eventAgeMs: Long?, firstEventAfterMs: Long?, baselineAgeMs: Long?, delta: Long?, rawDelta: Long?, alive: Boolean, flushed: Boolean?,
    ): String {
        fun s(v: Long?) = if (v == null || v < 0) "-" else String.format(Locale.US, "%.1f", v / 1000.0)
        return "steps read: src=$source counter=$counter event_age=${s(eventAgeMs)}s first_event=${s(firstEventAfterMs)}s baseline_age=${s(baselineAgeMs)}s " +
            "raw_delta=${rawDelta ?: "-"} delta=${delta ?: "unknown"} alive=$alive flushed=${flushed ?: "-"}"
    }
}
