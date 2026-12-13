package io.github.vipemee.hopmap.days

import java.time.Instant
import java.time.ZoneId

/**
 * U4-2: the number on the map's steps chip. Today's STORED total (written at each location cycle, see StepLedger) plus the
 * steps counted since that last stored read, taken from the live counter while the Map is visible. Pure.
 *  - no baseline (never read, or the permission was withdrawn): no live part;
 *  - the counter went DOWN (reboot): it restarted at 0, so the live part is the counter itself, like StepLedger;
 *  - the last stored read is from before today's midnight: no live part (the next cycle splits the steps between the two
 *    days; adding them all to today here would overstate it);
 *  - the chip is hidden (null) when the total is 0 or unknown: never "0 steps".
 */
object StepsToday {

    fun total(storedToday: Long, baselineCount: Long, baselineMs: Long, currentCount: Long, nowMs: Long, zone: ZoneId): Long? {
        var live = 0L
        if (baselineCount >= 0 && currentCount >= 0) {
            val todayStart = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
            if (baselineMs >= todayStart) live = if (currentCount < baselineCount) currentCount else currentCount - baselineCount
        }
        val sum = storedToday.coerceAtLeast(0L) + live
        return if (sum > 0L) sum else null
    }

    /** The chip is shown only with the permission, the setting on and a count above 0. */
    fun shown(permitted: Boolean, setting: Boolean, total: Long?): Boolean = permitted && setting && total != null && total > 0L
}
