package io.github.vipemee.hopmap.location

/**
 * GW1 (pure, unit-tested): which fix ends the wait and which one is kept. A precise fused fix often comes within milliseconds. When the
 * acceptance rule refuses it anyway (the phone moves, or a GPS fix was seen just before), ending the wait on it means that the GPS never
 * gets the time to answer: on 2026-12-30 a drive was lost for 15 minutes that way. Such a fix is HELD: kept as a fallback, while the wait
 * goes on for a GPS fix up to the usual limits ([FixWait]).
 */
object GpsFirst {
    class Candidate(val gps: Boolean, val accM: Float?, val held: Boolean)

    /** [enabled] = the setting; [gpsEnabled] = there is a GPS to wait for. */
    fun holds(enabled: Boolean, gpsEnabled: Boolean, gps: Boolean, movement: MovementState, lastGpsMs: Long, fixTimeMs: Long, gpsGuardMs: Long): Boolean =
        enabled && gpsEnabled && !gps && PositionAcceptance.nonGpsRefusal(movement, lastGpsMs, fixTimeMs, gpsGuardMs) != null

    /** Does [new] replace [cur] as the best fix so far? A GPS fix of at most [maxAccuracyM] beats a held one; else the better accuracy wins. */
    fun replaces(cur: Candidate?, new: Candidate, maxAccuracyM: Float): Boolean {
        if (cur == null) return true
        if (cur.held && usableGps(new, maxAccuracyM)) return true
        if (new.held && usableGps(cur, maxAccuracyM)) return false
        val a = new.accM
        val b = cur.accM
        return a == null || b == null || a <= b
    }

    private fun usableGps(c: Candidate, maxAccuracyM: Float) = c.gps && c.accM != null && c.accM <= maxAccuracyM
}
