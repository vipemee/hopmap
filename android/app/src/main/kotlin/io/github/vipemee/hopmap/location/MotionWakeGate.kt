package io.github.vipemee.hopmap.location

/**
 * AT2: the cooldown ([TriggerGate]) of the two wake-up sensors. Picking a phone up fires motion detect, so it must not cause
 * a burst of cycles: at most one motion-detect cycle per cooldown, and none within the cooldown after a significant-motion
 * cycle. The other direction is deliberately open: a motion-detect cycle (perhaps only a hand) never delays significant
 * motion, which behaves as before. Pure, unit-tested.
 */
class MotionWakeGate(cooldownMs: () -> Long) {

    enum class Source(val id: String) { SIGNIFICANT_MOTION("significant_motion"), MOTION_DETECT("motion_detect") }

    private val significant = TriggerGate(cooldownMs)
    private val detect = TriggerGate(cooldownMs)

    private fun gate(s: Source) = if (s == Source.SIGNIFICANT_MOTION) significant else detect

    fun onTrigger(source: Source, nowMs: Long): TriggerGate.Verdict {
        val v = gate(source).onTrigger(nowMs)
        if (v == TriggerGate.Verdict.ACCEPT && source == Source.SIGNIFICANT_MOTION) detect.mark(nowMs)
        return v
    }

    fun pendingDueAt(source: Source): Long? = gate(source).pendingDueAt()

    fun takePending(source: Source, nowMs: Long): Boolean {
        val taken = gate(source).takePending(nowMs)
        if (taken && source == Source.SIGNIFICANT_MOTION) detect.mark(nowMs)
        return taken
    }
}
