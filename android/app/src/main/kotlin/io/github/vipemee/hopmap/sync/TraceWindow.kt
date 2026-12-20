package io.github.vipemee.hopmap.sync

import io.github.vipemee.hopmap.days.FixParser

/**
 * CR-I3: the part of the local trace a viewer-copy step really needs, so it reads a few UTC days from the database
 * instead of decrypting and parsing the whole 30-day trace every 15 minutes. Pure, unit-tested.
 */
object TraceWindow {
    private const val DAY_MS = 86_400_000L

    /** Rows that can hold a point strictly after [afterTs] (ISO): from its UTC day to tomorrow. Null = unparseable, read everything. */
    fun afterIso(afterTs: String, nowMs: Long): LongArray? {
        val t = FixParser.parseTime(afterTs) ?: return null
        return longArrayOf(t, maxOf(nowMs, t) + DAY_MS)
    }

    /** The rows of one UTC day named "yyyy-MM-dd". Null = unparseable. */
    fun ofDay(day: String): LongArray? {
        val t = try {
            java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
                .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.parse(day)?.time
        } catch (_: Exception) { null } ?: return null
        return longArrayOf(t, t)
    }
}
