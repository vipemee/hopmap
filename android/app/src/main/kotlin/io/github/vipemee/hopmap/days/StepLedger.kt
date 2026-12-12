package io.github.vipemee.hopmap.days

import java.time.Instant
import java.time.ZoneId

/**
 * D2: daily steps from the cumulative hardware counter (TYPE_STEP_COUNTER, since the last boot). Pure.
 *
 * - Normal read: the difference since the previous read.
 * - Reboot (the counter went DOWN): the counter restarted at 0 at boot, so the steps since the boot are the new
 *   value itself; the difference with the old value would be negative and is never used. The new value becomes the
 *   baseline, so nothing is counted twice.
 * - First read ever (no baseline): nothing is counted, only the baseline is stored.
 * - A read that spans midnight splits its steps between the days in proportion to the time on each side.
 */
object StepLedger {

    class Result(val perDate: Map<String, Long>, val reboot: Boolean)

    fun add(prevCounter: Long, prevMs: Long, current: Long, nowMs: Long, zone: ZoneId): Result {
        if (prevCounter < 0 || current < 0) return Result(emptyMap(), false)
        val reboot = current < prevCounter
        val delta = if (reboot) current else current - prevCounter
        if (delta <= 0) return Result(emptyMap(), reboot)
        val from = if (prevMs in 1 until nowMs) prevMs else nowMs
        val out = LinkedHashMap<String, Long>()
        val startDate = Instant.ofEpochMilli(from).atZone(zone).toLocalDate()
        val endDate = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        if (startDate == endDate) {
            out[endDate.toString()] = delta
            return Result(out, reboot)
        }
        // Spans one or more midnights: proportional split, the remainder goes to the last day.
        val total = (nowMs - from).toDouble()
        var given = 0L
        var d = startDate
        while (d < endDate) {
            val next = d.plusDays(1)
            val sliceStart = maxOf(from, DayBuilder.dayStartMs(d, zone))
            val sliceEnd = DayBuilder.dayStartMs(next, zone)
            val part = Math.round(delta * ((sliceEnd - sliceStart) / total))
            out[d.toString()] = (out[d.toString()] ?: 0L) + part
            given += part
            d = next
        }
        out[endDate.toString()] = (out[endDate.toString()] ?: 0L) + (delta - given).coerceAtLeast(0)
        return Result(out, reboot)
    }
}
