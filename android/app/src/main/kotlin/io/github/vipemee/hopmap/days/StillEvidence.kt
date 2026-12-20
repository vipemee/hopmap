package io.github.vipemee.hopmap.days
import io.github.vipemee.hopmap.util.Geo

/**
 * FX-C: a phone that sits still indoors gets the SAME network position again and again; the F2 acceptance rule
 * (stale repeat, duplicate) rightly keeps those fixes out of the filtered trace, so a still day can have NO filtered
 * point at all while the recording ran normally (the raw trace holds them, flagged `rejected`). For the Days these
 * rejected-but-still fixes are evidence of "the phone was here, stopped, at this time": they extend the stay,
 * nothing else. Pure and unit-tested.
 */
object StillEvidence {
    /** The F2 verdicts that mean "same place again" (never the teleports or the coarse fixes). */
    val STILL_REASONS = setOf("stale_repeat", "duplicate")

    /**
     * [filtered] and [raw] in time order. A raw fix counts when it was rejected for one of [STILL_REASONS], the state
     * was stopped, and it lies within [radiusM] of the filtered fix before it (or, with none in the window, of the
     * previous accepted evidence). Returns [filtered] plus those fixes, in time order, as plain stopped points.
     */
    fun merge(filtered: List<Fix>, raw: List<Fix>, radiusM: Double): List<Fix> {
        if (raw.isEmpty()) return filtered
        val extra = ArrayList<Fix>()
        var fi = -1 // index of the last filtered fix not after the raw fix
        var lastExtra: Fix? = null
        for (r in raw) {
            if (r.rejected !in STILL_REASONS || r.movement != "stopped") continue
            while (fi + 1 < filtered.size && filtered[fi + 1].t <= r.t) fi++
            val ref = if (fi >= 0) filtered[fi] else lastExtra
            if (ref != null && Geo.distanceM(ref.lat, ref.lon, r.lat, r.lon) > radiusM) continue
            if (fi >= 0 && filtered[fi].t == r.t) continue
            // The raw copy carries no gap flag of its own into the stay unless the phone stamped one on it (F5): keep it.
            val f = Fix(r.t, r.lat, r.lon, r.acc, r.ele, "stopped", r.gapReason, r.gapMovement, null)
            extra.add(f)
            lastExtra = f
        }
        if (extra.isEmpty()) return filtered
        return (filtered + extra).sortedBy { it.t } // stable: a filtered fix stays before an extra of the same time
    }
}
