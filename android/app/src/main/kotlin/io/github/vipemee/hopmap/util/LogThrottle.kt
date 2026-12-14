package io.github.vipemee.hopmap.util

/**
 * MV6: some lines say the same thing hundreds of times a day (785 of the last 3000 lines were "sync alarm scheduled"): the first one
 * is logged, the repeats within [windowMs] are only counted, and the next line that gets through says how many were left out. The counters
 * hourly line and the cycle ring keep the numbers. Pure and unit-tested ([nowMs] is injected).
 */
class LogThrottle(private val nowMs: () -> Long = { System.currentTimeMillis() }) {

    private class Slot(var lastMs: Long, var suppressed: Int)

    private val slots = HashMap<String, Slot>()

    /**
     * null = do not log this one. Otherwise the suffix to add to the line (empty, or " (+N similar not shown)").
     * [windowMs] <= 0 turns the throttle off.
     */
    @Synchronized
    fun pass(key: String, windowMs: Long): String? {
        if (windowMs <= 0L) return ""
        val now = nowMs()
        val s = slots[key]
        if (s == null) { slots[key] = Slot(now, 0); return "" }
        if (now - s.lastMs < windowMs) { s.suppressed++; return null }
        val n = s.suppressed
        s.lastMs = now
        s.suppressed = 0
        return if (n > 0) " (+$n similar not shown)" else ""
    }
}

/** MV6: the one throttle shared by the alarm log lines. */
object LogThrottles {
    val alarm = LogThrottle()
}
