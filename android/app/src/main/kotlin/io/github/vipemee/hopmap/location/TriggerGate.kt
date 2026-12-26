package io.github.vipemee.hopmap.location

/**
 * B3-1: the cooldown of the significant-motion trigger. The sensor is one-shot and was re-armed at once, and on some phones it
 * fires again within seconds while the phone keeps moving in a pocket (479 times in 4.6 hours): every firing pulled the next
 * recording cycle forward. This gate lets ONE trigger advance a cycle, then ignores the others (counted) for [cooldownMs].
 * A trigger that came during the cooldown is not lost: it is delivered once when the cooldown ends ([pendingDue]), so a real
 * start of movement still gets its cycle, at most [cooldownMs] after the previous one.
 * Pure logic, no Android classes (tested on the JVM).
 */
class TriggerGate(private val cooldownMs: () -> Long) {
    private var lastAcceptedAt = 0L
    private var pending = false

    enum class Verdict { ACCEPT, SUPPRESS }

    @Synchronized fun onTrigger(nowMs: Long): Verdict {
        val cd = cooldownMs()
        return if (lastAcceptedAt == 0L || cd <= 0L || nowMs - lastAcceptedAt >= cd) {
            lastAcceptedAt = nowMs; pending = false; Verdict.ACCEPT
        } else { pending = true; Verdict.SUPPRESS }
    }

    /** A cycle was started by something else at [nowMs]: the cooldown runs from now and nothing waits. */
    @Synchronized fun mark(nowMs: Long) { lastAcceptedAt = nowMs; pending = false }

    /** Time at which a suppressed trigger must be delivered, or null when none waits. */
    @Synchronized fun pendingDueAt(): Long? = if (pending) lastAcceptedAt + cooldownMs() else null

    /** Called when [pendingDueAt] has come: returns true once when a trigger was waiting. */
    @Synchronized fun takePending(nowMs: Long): Boolean {
        if (!pending || nowMs < lastAcceptedAt + cooldownMs()) return false
        pending = false; lastAcceptedAt = nowMs
        return true
    }
}