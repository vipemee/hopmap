package io.github.vipemee.hopmap.sync

/**
 * F2: a "shutdown" last gasp is true only until the phone is off. The 2026-12-17 log showed 138 status writes saying `last_gasp`
 * for 27 h after a restart, because only ACTION_BATTERY_OKAY cleared it. The gasp now carries the BOOT it was written in: at the
 * first status after a new boot (and at the service start) a shutdown gasp is dropped. A stored gasp from before this change
 * (no boot recorded) is dropped as well: the app is running, so the shutdown it announced is over. Pure.
 */
object GaspPolicy {

    /** Which boot of the phone: the system boot counter (-1 = unavailable) and the boot time (epoch ms, from the uptime clock). */
    data class Boot(val count: Int, val epochMs: Long) {
        fun same(o: Boot): Boolean =
            if (count >= 0 && o.count >= 0) count == o.count else kotlin.math.abs(epochMs - o.epochMs) <= EPOCH_TOLERANCE_MS
    }

    const val EPOCH_TOLERANCE_MS = 120_000L

    /**
     * The gasp to keep: [stored] saved in boot [storedBoot] (null for a gasp saved before F2), now in boot [now].
     * Only a shutdown gasp expires with the boot; battery_low goes with the battery OK broadcast.
     */
    fun effective(stored: String?, storedBoot: Boot?, now: Boot): String? {
        if (stored == null) return null
        if (stored != "shutdown") return stored
        return if (storedBoot != null && storedBoot.same(now)) stored else null
    }

    /** The key of a warning the owner dismissed: the same reason with the same start stays hidden; any change shows it again. */
    fun dismissKey(reason: String, reasonSince: Long): String = "$reason@$reasonSince"

    fun dismissed(storedKey: String?, reason: String, reasonSince: Long): Boolean = storedKey != null && storedKey == dismissKey(reason, reasonSince)

    /** CR-B4: a battery_low gasp is over when the phone charges or the level is at least [okPct] (BATTERY_OKAY can be missed). */
    fun batteryRecovered(gasp: String?, levelPct: Int, charging: Boolean, okPct: Int): Boolean =
        gasp == "battery_low" && (charging || levelPct >= okPct)
}
