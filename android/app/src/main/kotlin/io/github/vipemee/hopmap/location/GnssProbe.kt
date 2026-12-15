package io.github.vipemee.hopmap.location

import android.content.Context
import android.location.GnssStatus
import android.location.LocationManager
import android.os.Handler
import io.github.vipemee.hopmap.util.LogFile

/**
 * MV6: what the GNSS chip saw while a cycle waited for a fix (satellites used in the fix, satellites seen, time to first fix), logged when
 * the wait ends without a GPS fix. The platform only calls the callback while the GPS is running, so this costs no extra power. The
 * text ([format]) is pure and unit-tested; the registration never throws.
 */
class GnssProbe private constructor(private val lm: LocationManager?) {

    @Volatile private var used = -1
    @Volatile private var seen = -1
    @Volatile private var ttffMs = -1
    private var callback: GnssStatus.Callback? = null

    private fun start(handler: Handler) {
        val l = lm ?: return
        val cb = object : GnssStatus.Callback() {
            override fun onSatelliteStatusChanged(status: GnssStatus) {
                seen = status.satelliteCount
                var u = 0
                for (i in 0 until status.satelliteCount) if (status.usedInFix(i)) u++
                used = u
            }
            override fun onFirstFix(ttffMillis: Int) { ttffMs = ttffMillis }
        }
        try {
            @Suppress("MissingPermission")
            if (l.registerGnssStatusCallback(cb, handler)) callback = cb
        } catch (e: Exception) {
            LogFile.log("GnssProbe", "not available: ${LogFile.brief(e)}")
        }
    }

    /** MV12: satellites used in the fix right now (-1 = not reported yet). */
    fun usedNow(): Int = used

    /** Stops listening and returns the text for the log line. */
    fun stop(): String {
        callback?.let { cb -> runCatching { lm?.unregisterGnssStatusCallback(cb) } }
        callback = null
        return format(used, seen, ttffMs)
    }

    companion object {
        fun open(context: Context, handler: Handler): GnssProbe {
            val p = GnssProbe(try { context.getSystemService(Context.LOCATION_SERVICE) as LocationManager } catch (e: Exception) { null })
            p.start(handler)
            return p
        }

        /** `satellites used=3 seen=11 first_fix=-` (a negative number = never reported). */
        fun format(used: Int, seen: Int, ttffMs: Int): String =
            "satellites used=${if (used < 0) "-" else used} seen=${if (seen < 0) "-" else seen} first_fix=${if (ttffMs < 0) "-" else "${ttffMs / 1000}.${(ttffMs % 1000) / 100} s"}"
    }
}
