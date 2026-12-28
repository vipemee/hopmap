package io.github.vipemee.hopmap.location

import android.content.Context
import android.location.LocationManager
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.util.LogFile

/**
 * FB2: this phone's last position, the one the map shows and the groups receive. In a vehicle the continuous GPS measures much more
 * often than the recording cycle, and an upload can come just before a cycle: every accepted point moves the last position forward,
 * and an upload first looks at the points still waiting for the next cycle. Nothing here asks for a new fix.
 */
object OwnPosition {

    private const val TAG = "OwnPosition"

    /** Whether [candidate] is to replace [stored] as the last position: only a later one. */
    fun isNewer(stored: String?, candidate: String): Boolean {
        val at = PositionPolicy.timestampMs(candidate)
        return at > 0L && (stored == null || at > PositionPolicy.timestampMs(stored))
    }

    /** The newest of [fixes] good enough to be shown: real GPS, more accurate than [goodAccM], later than [afterMs]. */
    fun <T> newestGood(fixes: List<T>, afterMs: Long, goodAccM: Float, timeMs: (T) -> Long, accM: (T) -> Float, gps: (T) -> Boolean): T? =
        fixes.filter { gps(it) && accM(it) < goodAccM && timeMs(it) > afterMs }.maxByOrNull(timeMs)

    /** The result of a recording cycle. */
    @Synchronized
    fun set(context: Context, geojson: String) = SecureStore.saveOwnLastPosition(context, geojson)

    /** A point the acceptance rule took between two cycles. */
    @Synchronized
    fun advance(context: Context, geojson: String) {
        if (isNewer(SecureStore.loadOwnLastPosition(context), geojson)) SecureStore.saveOwnLastPosition(context, geojson)
    }

    /**
     * What to send now. A point taken from the continuous GPS is recorded by the next cycle as usual: here it is judged by the same
     * rule, without moving the state of that rule.
     */
    @Synchronized
    fun forUpload(context: Context): String? {
        val stored = SecureStore.loadOwnLastPosition(context)
        return try {
            val fix = newestGood(
                ContinuousGnss.waiting(), stored?.let { PositionPolicy.timestampMs(it) } ?: 0L, SecureStore.loadGoodAccuracyM(context),
                { it.time }, { it.accuracy }, { it.provider == LocationManager.GPS_PROVIDER },
            ) ?: return stored
            val geojson = LocationProvider.stampGeoJson(
                LocationProvider.buildGeoJson(fix), SecureStore.loadLastIntervalMs(context), movement = SecureStore.loadMovementClass(context),
            )
            if (PositionGate.check(context, geojson, commit = false) != PositionAcceptance.Verdict.ACCEPT) return stored
            SecureStore.saveOwnLastPosition(context, geojson)
            geojson
        } catch (e: Exception) {
            LogFile.log(TAG, "newest point not used: ${LogFile.brief(e)}")
            stored
        }
    }
}
