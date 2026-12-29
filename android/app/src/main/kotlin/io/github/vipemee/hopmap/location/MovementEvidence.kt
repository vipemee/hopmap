package io.github.vipemee.hopmap.location

import android.content.Context
import io.github.vipemee.hopmap.auth.SecureStore

/**
 * F11: runtime wrapper of [ImpliedSpeed]. Loads the thresholds from the settings and the window
 * of good fixes from the persisted prefs (the foreground service and the daemon share it).
 *
 * A fix enters the window only if it is a real GPS fix, accurate enough AND accepted by the F2
 * rule ([PositionGate.check] with commit = false), so a rejected or non-GPS fix never feeds the
 * movement state.
 */
object MovementEvidence {

    fun paramsOf(context: Context) = ImpliedSpeed.Params(
        maxAccM = SecureStore.loadImpliedGoodAccM(context),
        windowSize = SecureStore.loadImpliedWindow(context),
        gapMs = SecureStore.loadImpliedGapMs(context),
        gapMaxSpanMs = SecureStore.loadImpliedGapMaxMs(context),
        maxSpeedMps = maxOf(SecureStore.loadMaxSpeedMps(context), SecureStore.loadMaxGpsSpeedMps(context)),
        minPairs = SecureStore.loadImpliedMinPairs(context),
    )

    /** MV1: distance, accuracy sum and time between a fix and the last ACCEPTED fix (no coordinates leave this class). */
    class Displacement(val distM: Float, val accSumM: Float, val dtMs: Long)

    fun displacement(context: Context, geojson: String): Displacement? = try {
        val fix = PositionGate.parse(geojson)
        val last = PositionGate.lastAccepted(context)
        if (fix == null || last == null || fix.accM == null || last.accM == null || fix.timeMs <= last.timeMs) null
        else Displacement(PositionAcceptance.distanceM(last, fix).toFloat(), fix.accM + last.accM, fix.timeMs - last.timeMs)
    } catch (e: Exception) { null }

    /** R2: the same between two fixes of one cycle, the first of which is not judged yet. */
    fun between(from: String, to: String): Displacement? {
        val a = PositionGate.parse(from) ?: return null
        val b = PositionGate.parse(to) ?: return null
        if (a.accM == null || b.accM == null || b.timeMs <= a.timeMs) return null
        return Displacement(PositionAcceptance.distanceM(a, b).toFloat(), a.accM + b.accM, b.timeMs - a.timeMs)
    }

    /** Evidence from [geojson] (the fresh fix, not yet stamped with the new state). Never throws. */
    @Synchronized
    fun observe(context: Context, geojson: String): ImpliedSpeed.Evidence {
        return try {
            val p = paramsOf(context)
            if (p.windowSize <= 0) return ImpliedSpeed.Evidence()
            val fix = PositionGate.parse(geojson) ?: return ImpliedSpeed.Evidence()
            if (!fix.gps || !ImpliedSpeed.isGood(fix.accM, p)) return ImpliedSpeed.Evidence()
            if (PositionGate.check(context, geojson, commit = false) != PositionAcceptance.Verdict.ACCEPT) return ImpliedSpeed.Evidence()
            val window = ImpliedSpeed.fromJson(SecureStore.loadGoodFixWindow(context))
            val (next, evidence) = ImpliedSpeed.observe(window, ImpliedSpeed.Good(fix.lat, fix.lon, fix.timeMs, fix.accM ?: p.maxAccM), p)
            SecureStore.saveGoodFixWindow(context, ImpliedSpeed.toJson(next))
            evidence
        } catch (e: Exception) {
            ImpliedSpeed.Evidence()
        }
    }

    /** The gap class to stamp on the point after a gap ("vehicle", "walking") or null. */
    fun gapClass(context: Context, e: ImpliedSpeed.Evidence): String? =
        ImpliedSpeed.classifyGap(e.gapSpeedMps, SecureStore.loadVehicleSpeedMps(context), SecureStore.loadWalkingSpeedMps(context))
}
