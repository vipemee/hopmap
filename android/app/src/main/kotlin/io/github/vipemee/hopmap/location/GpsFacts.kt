package io.github.vipemee.hopmap.location

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat

/**
 * GW4: one log line for a check that waited and got no GPS position, so that an export can tell WHY: the facts, no guess. Seen once on the
 * owner's phone: a precise fused position about 20 ms after the question, and no recent GPS position to borrow; the cause is not known.
 * Times, counts and the state of the phone only: never a position, a distance or a speed. [line] is pure and unit-tested.
 */
object GpsFacts {

    /** What each provider answered: how many positions, when the first came, and how old it was then. */
    class Answers {
        private class One(val firstMs: Long, val firstAgeMs: Long, var n: Int)
        private val by = LinkedHashMap<String, One>()

        @Synchronized fun add(provider: String?, afterMs: Long, ageMs: Long) {
            val o = by[provider ?: "other"]
            if (o != null) o.n++ else by[provider ?: "other"] = One(afterMs, ageMs, 1)
        }

        /** `fused:n=3,first_ms=20,age_ms=12000`; `none` without any. */
        @Synchronized fun text(): String = by.entries.joinToString(" ") { "${it.key}:n=${it.value.n},first_ms=${it.value.firstMs},age_ms=${it.value.firstAgeMs}" }.ifEmpty { "none" }
    }

    class App(
        val service: Boolean, val backgroundAllowed: Boolean, val batteryExempt: Boolean, val powerSave: Boolean,
        /** What the power saver does to the GPS (PowerManager.LOCATION_MODE_*), -1 = not known. */
        val locationMode: Int,
        val gpsStreamOpen: Boolean, val importance: Int,
    )

    /** [gpsAgeMs]: the age of the last GPS position Android had before the question (null = none): too old means there was none to borrow. */
    fun line(waitedMs: Long, longWait: Boolean, got: String?, answers: String, gpsAgeMs: Long?, gnss: String, a: App): String {
        fun b(x: Boolean) = if (x) 1 else 0
        return "no GPS fix in $waitedMs ms: $gnss | long_wait=${b(longWait)} got=${got ?: "-"} answers=[$answers] gps_last_age_s=${gpsAgeMs?.let { it / 1000 } ?: "-"}" +
            " | service=${b(a.service)} importance=${a.importance} gps_stream=${b(a.gpsStreamOpen)} background_location=${b(a.backgroundAllowed)}" +
            " battery_exempt=${b(a.batteryExempt)} power_save=${b(a.powerSave)} power_save_location=${a.locationMode}"
    }

    /** Never throws: this line must not cost a position. */
    fun of(context: Context, waitedMs: Long, longWait: Boolean, got: String?, answers: Answers, gpsAgeMs: Long?, gnss: String): String = try {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val me = android.app.ActivityManager.RunningAppProcessInfo().also { android.app.ActivityManager.getMyMemoryState(it) }
        line(
            waitedMs, longWait, got, answers.text(), gpsAgeMs, gnss,
            App(
                LocationForegroundService.running,
                Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
                    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED,
                pm.isIgnoringBatteryOptimizations(context.packageName), pm.isPowerSaveMode,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pm.locationPowerSaveMode else -1,
                ContinuousGnss.isRunning(), me.importance,
            ),
        )
    } catch (e: Exception) { "no GPS fix in $waitedMs ms: $gnss" }
}
