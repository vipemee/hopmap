package io.github.vipemee.hopmap.location

import android.content.Context
import io.github.vipemee.hopmap.auth.MvSettings
import io.github.vipemee.hopmap.util.LogFile

/**
 * F8: ONE log line per movement evaluation, with the evidence behind it (state, candidate, speed@provider, implied speed with its pairs,
 * displacement, probation, hold age): the 2026-12-17 log could not say why a ride was labelled stopped for 19 minutes.
 * Notable evaluations are always logged (a candidate, a probation, a displacement, a reading that was not used, a state change); the steady
 * ones at most once per [MvSettings.LOG_THROTTLE] (Advanced settings, default 300 s). No coordinates.
 */
object EvalLog {
    @Volatile private var lastSteadyMs = 0L

    /** Pure rule, unit-tested: log this evaluation? */
    fun shouldLog(notable: Boolean, nowMs: Long, lastSteadyMs: Long, throttleMs: Long): Boolean =
        notable || throttleMs <= 0L || nowMs - lastSteadyMs >= throttleMs || nowMs < lastSteadyMs

    fun note(context: Context, tag: String, who: String, before: MovementState, m: MovementStateMachine, nowMs: Long) {
        val d = m.lastDecision ?: return
        val notable = m.state != before || m.candidate != null || m.probationWanted || m.displacementSeen ||
            d.probation.isNotEmpty() || d.disp.isNotEmpty() || d.speedUsed.startsWith("ignored") || d.speedUsed == "unconfirmed"
        if (!shouldLog(notable, nowMs, lastSteadyMs, MvSettings.ms(context, MvSettings.LOG_THROTTLE))) return
        if (!notable) lastSteadyMs = nowMs
        LogFile.log(tag, "movement eval ($who): ${before.label}->${m.state.label} cand=${m.candidate?.label ?: "-"} | ${d.describe()}")
    }
}
