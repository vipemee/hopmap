package io.github.vipemee.hopmap.location

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import androidx.core.content.ContextCompat
import io.github.vipemee.hopmap.auth.MvSettings
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.util.LogFile
import io.github.vipemee.hopmap.util.UsageStats

/**
 * M2: the GPS positions that ANOTHER app (navigation, sport) pays for make the trace denser between two checks. HopMap only listens (Android's
 * passive provider): nothing is asked of the GPS, no check comes sooner, and with no other app using the GPS nothing arrives. Which app it is,
 * Android does not say and HopMap does not store.
 *
 * Registered only when it can bring something: the recording service runs, the phone walks or rides, and HopMap's own continuous GPS is off.
 */
object FreeGps {
    private const val TAG = "FreeGps"

    private var listener: LocationListener? = null
    private var params: Pair<Long, Float>? = null
    private val received = ArrayList<Location>()
    private var lastKeptMs = 0L

    /** At most one position per this many ms; null = nothing to listen for. Pure. */
    fun intervalFor(on: Boolean, state: MovementState, ownStream: Boolean, vehicleMs: Long, walkMs: Long): Long? = when {
        !on || ownStream || state == MovementState.STOPPED -> null
        state == MovementState.VEHICLE -> vehicleMs
        else -> walkMs
    }?.takeIf { it > 0L }

    /** Called at the end of the judgement of every cycle. [allowed]: the recording service runs. */
    @Synchronized
    fun follow(context: Context, state: MovementState, allowed: Boolean) {
        val every = intervalFor(
            allowed && MvSettings.flag(context, MvSettings.FREE_GPS), state, ContinuousGnss.isRunning(),
            SecureStore.loadVehicleGpsIntervalMs(context), MvSettings.ms(context, MvSettings.FREE_GPS_WALK_S),
        )
        if (every == null) return stop(context)
        val wanted = every to if (state == MovementState.VEHICLE) SecureStore.loadVehicleGpsMinDistanceM(context) else MvSettings.get(context, MvSettings.FREE_GPS_WALK_M)
        if (listener != null && params == wanted) return
        stop(context)
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
        val l = LocationListener { onFix(it, wanted.first) }
        try {
            (context.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
                .requestLocationUpdates(LocationManager.PASSIVE_PROVIDER, wanted.first, wanted.second, l, LocationProvider.callbackLooper)
        } catch (e: Exception) {
            LogFile.log(TAG, "not possible: ${LogFile.brief(e)}")
            return
        }
        listener = l
        params = wanted
        UsageStats.global.freeGpsListening(true)
    }

    /** What was received stays until the next cycle takes it. */
    @Synchronized
    fun stop(context: Context) {
        val l = listener ?: return
        runCatching { (context.getSystemService(Context.LOCATION_SERVICE) as LocationManager).removeUpdates(l) }
        listener = null
        params = null
        UsageStats.global.freeGpsListening(false)
    }

    /** The recording ends, or the trace is deleted. */
    @Synchronized
    fun forget(context: Context) {
        stop(context)
        received.clear()
        lastKeptMs = 0L
    }

    @Synchronized
    private fun onFix(loc: Location, everyMs: Long) {
        // The positions HopMap asked for itself come here too: they are stored by the check that asked.
        if (loc.provider != LocationManager.GPS_PROVIDER || !loc.hasAccuracy() || LocationProvider.isOwn(loc.time)) return
        val keep = loc.time - lastKeptMs >= everyMs - 1_000L
        UsageStats.global.freeGpsFix(keep)
        if (!keep) return
        lastKeptMs = loc.time
        loc.extras = (loc.extras ?: android.os.Bundle()).also { it.putString(PointSource.EXTRA, PointSource.BORROWED) }
        received += loc
        while (received.size > 1000) received.removeAt(0)
    }

    /** The positions measured before [timeMs], handed out once, oldest first. */
    @Synchronized
    fun drainBefore(timeMs: Long): List<Location> {
        val out = received.filter { it.time < timeMs }.sortedBy { it.time }
        received.removeAll { it.time <= timeMs }
        return out
    }
}
