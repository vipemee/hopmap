package io.github.vipemee.hopmap.location

import io.github.vipemee.hopmap.util.Geo
import org.json.JSONObject

/**
 * R2: since when the phone lies still, and whether its last fix says it moves although the movement state is still "stopped" (one
 * fast reading does not change that state). The time used to be set on entering "stopped" and never again, so a phone that travelled
 * unnoticed was "still for 45 min". Pure, unit-tested.
 *
 * The new time is that of the FIRST fix at the new place (its own time, not the time it was read): the earliest moment the data puts
 * the phone there. It may have arrived sooner; that is not claimed.
 */
object StillSince {

    class Params(
        /** A GPS fix further from the place than the two accuracies plus this (m) is another place. */
        val moveM: Float = 75f,
        /** The same for a network or fused fix, which jumps indoors; a second fix must agree with it. */
        val moveNetM: Float = 300f,
        /** A GPS speed from here on is a move (m/s): the walking threshold of the state machine. */
        val walkingMps: Float = 0.5f,
        /** A speed counts only from a fix at least this accurate (m). */
        val speedMaxAccM: Float = 30f,
        /** Two fixes closer in time than this do not show that a move has ended (ms). */
        val stopSeenMs: Long = 30_000L,
    )

    class Fix(
        val lat: Double, val lon: Double, val accM: Float, val timeMs: Long, val gps: Boolean,
        /** Null when unknown, or when the fix is old: its speed says nothing about now. */
        val speedMps: Float?,
        /** False for a network or fused fix the acceptance rule refuses (just after GPS, impossible jump): it may confirm the place, never move it. */
        val trusted: Boolean = true,
    )

    data class Place(val lat: Double, val lon: Double, val accM: Float, val timeMs: Long)

    data class State(
        /** 0 = not still. */
        val sinceMs: Long = 0L,
        /** Where the phone lies; null until a usable fix came. */
        val place: Place? = null,
        /** A network fix away from the place, waiting for a second one. */
        val pending: Place? = null,
        /** The last fix, when it shows a move, and its speed. */
        val moving: Place? = null,
        val movingMps: Float = 0f,
        /** Time of the newest fix looked at. */
        val seenMs: Long = 0L,
    )

    private fun dist(p: Place, f: Fix) = Geo.distanceM(p.lat, p.lon, f.lat, f.lon)
    private fun Fix.place() = Place(lat, lon, accM, timeMs)

    /** [fix]: this cycle's usable fix, or null. A state without a place (first cycle, or an older version) keeps its time. */
    fun next(s: State, stopped: Boolean, fix: Fix?, nowMs: Long, p: Params): State {
        if (!stopped) return State()
        var n = if (s.sinceMs > 0L) s else State(sinceMs = nowMs)
        if (fix == null || fix.accM <= 0f || fix.timeMs <= n.seenMs) return n
        val speed = fix.speedMps?.takeIf { fix.gps && fix.accM <= p.speedMaxAccM }
        val moving = moving(n.moving, fix, speed, p)
        n = n.copy(seenMs = fix.timeMs, moving = moving, movingMps = if (moving == null) 0f else speed ?: n.movingMps)
        val here = n.place ?: return if (fix.trusted) n.copy(place = fix.place()) else n
        val d = dist(here, fix)
        if (!fix.trusted && d > here.accM + fix.accM) return n
        val accs = here.accM + fix.accM
        if (d <= accs + (if (fix.gps) p.moveM else p.moveNetM)) {
            // The same place: a more accurate fix describes it better.
            return n.copy(pending = null, place = if (fix.accM < here.accM && d <= accs) fix.place() else here)
        }
        if (fix.gps) return n.copy(sinceMs = minOf(fix.timeMs, nowMs), place = fix.place(), pending = null)
        val first = n.pending
        return if (first != null && dist(first, fix) <= first.accM + fix.accM + p.moveM) n.copy(sinceMs = minOf(first.timeMs, nowMs), place = fix.place(), pending = null)
        else n.copy(pending = fix.place())
    }

    /** Set by a GPS fix at a walking speed or more; ended by a GPS fix that reads less, or by a later fix that has not gone on. */
    private fun moving(before: Place?, f: Fix, speed: Float?, p: Params): Place? {
        if (speed != null) return if (speed >= p.walkingMps) f.place() else null
        if (before == null) return null
        val dtMs = f.timeMs - before.timeMs
        val beyond = dist(before, f) - before.accM - f.accM
        return when {
            beyond > 0 && beyond / (dtMs / 1000.0) >= p.walkingMps -> if (f.trusted) f.place() else before
            dtMs >= p.stopSeenMs -> null
            else -> before // too soon to tell
        }
    }

    /** The fix of a cycle, or null when it is too coarse to say where the phone is. Call when it is received: the age counts. */
    fun fixOf(context: android.content.Context, loc: android.location.Location): Fix? =
        if (!loc.hasAccuracy() || loc.accuracy > io.github.vipemee.hopmap.auth.SecureStore.loadMaxAccuracyM(context)) null
        else Fix(
            loc.latitude, loc.longitude, loc.accuracy, loc.time, loc.provider == android.location.LocationManager.GPS_PROVIDER,
            if (loc.hasSpeed() && !FixAge.isOld(context, loc)) loc.speed else null,
            trusted = loc.provider == android.location.LocationManager.GPS_PROVIDER ||
                PositionGate.check(context, LocationProvider.buildGeoJson(loc), MovementState.STOPPED.label, commit = false).accepted,
        )

    // ---- storage (encrypted preferences; the places are own coordinates, wiped with the trace) ------------------------

    private fun json(p: Place?): Any =
        if (p == null) JSONObject.NULL else JSONObject().put("lat", p.lat).put("lon", p.lon).put("acc", p.accM.toDouble()).put("t", p.timeMs)

    private fun place(o: JSONObject?): Place? = o?.let { Place(it.getDouble("lat"), it.getDouble("lon"), it.getDouble("acc").toFloat(), it.getLong("t")) }

    /** Everything but [State.sinceMs], which has its own key (older than this class). */
    fun encode(s: State): String = JSONObject().put("place", json(s.place)).put("pending", json(s.pending)).put("moving", json(s.moving))
        .put("mps", s.movingMps.toDouble()).put("seen", s.seenMs).toString()

    fun decode(sinceMs: Long, v: String?): State = try {
        val o = JSONObject(v!!)
        State(sinceMs, place(o.optJSONObject("place")), place(o.optJSONObject("pending")), place(o.optJSONObject("moving")), o.optDouble("mps", 0.0).toFloat(), o.optLong("seen", 0L))
    } catch (e: Exception) { State(sinceMs) }
}
