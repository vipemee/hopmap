package io.github.vipemee.hopmap.location

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import io.github.vipemee.hopmap.auth.MvSettings
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.util.LogFile

/**
 * R1: starting the recording service again without the owner: after an update of the app, after a boot, and from the sync alarm
 * when the service is not running (field bug of 2026-12-28: an update killed it and nothing started it for 22 hours).
 *
 * Android 12+ refuses a foreground service started from the background, with exceptions: BOOT_COMPLETED, MY_PACKAGE_REPLACED, an
 * app the owner excluded from the battery optimization, and a few others. The Android 15 list of types refused after a boot does not
 * hold "location". A location service started from the background also needs "location all the time". A refusal is no error here:
 * the alarm goes on recording as before. The decision is pure and unit-tested.
 */
object ServiceRestart {
    private const val TAG = "ServiceRestart"

    class Params(
        /** Refusals in a row after which the alarm stops trying; 0 = the alarm never tries. */
        val maxTries: Int = 6,
        /** Shortest time between two starts by the alarm; doubled after each refusal but the first. */
        val waitMs: Long = 300_000L,
    )

    /** What is remembered between two tries. [key] = the permissions and battery setting at that time: a change gives new tries. */
    data class State(val refusals: Int = 0, val lastTryMs: Long = 0L, val key: String = "")

    enum class Decision { START, RUNNING, RECORDING_OFF, NO_PERMISSION, TOO_SOON, GAVE_UP }

    fun waitAfter(refusals: Int, waitMs: Long): Long = waitMs shl (refusals - 1).coerceIn(0, 10)

    /**
     * [byAlarm]: a boot or an update happens once and Android lets the service start, so only the alarm is limited.
     * [fineLocation], [backgroundLocation]: granted. Without them the start would fail, or record nothing.
     */
    fun decide(
        s: State, key: String, byAlarm: Boolean, running: Boolean, recordingOn: Boolean,
        fineLocation: Boolean, backgroundLocation: Boolean, nowMs: Long, p: Params,
    ): Decision {
        if (!recordingOn) return Decision.RECORDING_OFF
        if (running) return Decision.RUNNING
        if (!fineLocation || !backgroundLocation) return Decision.NO_PERMISSION
        if (!byAlarm) return Decision.START
        val refusals = if (s.key == key) s.refusals else 0
        if (refusals >= p.maxTries) return Decision.GAVE_UP
        // A clock set back must not stop the tries.
        if (s.key == key && s.lastTryMs in 1..nowMs && nowMs - s.lastTryMs < waitAfter(refusals, p.waitMs)) return Decision.TOO_SOON
        return Decision.START
    }

    /** The state once a try was made. Only the running loop clears the refusals ([noteRunning]): Android may take the request and refuse later. */
    fun afterTry(s: State, key: String, started: Boolean, nowMs: Long): State {
        val before = if (s.key == key) s.refusals else 0
        return State(if (started) before else before + 1, nowMs, key)
    }

    /** True for the refusal that ends the tries: the moment to tell the owner, once. */
    fun justGaveUp(before: State, after: State, p: Params): Boolean =
        p.maxTries > 0 && after.refusals >= p.maxTries && !(before.key == after.key && before.refusals >= p.maxTries)

    fun encode(s: State): String = "${s.refusals};${s.lastTryMs};${s.key}"

    fun decode(v: String?): State = try {
        val p = v!!.split(";", limit = 3)
        State(p[0].toInt(), p[1].toLong(), p[2])
    } catch (e: Exception) { State() }

    // ---- Android side -------------------------------------------------------------------------------

    fun params(context: Context) = Params(MvSettings.get(context, MvSettings.RESTART_MAX).toInt(), MvSettings.ms(context, MvSettings.RESTART_WAIT_S))

    private fun granted(context: Context, permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    /**
     * Starts the service if it should run and is allowed to. True when Android took the request. Call from a background thread.
     * Never throws.
     */
    @Synchronized
    fun tryStart(context: Context, cause: ServiceStartCause): Boolean = try {
        val now = System.currentTimeMillis()
        val fine = granted(context, Manifest.permission.ACCESS_FINE_LOCATION)
        val background = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || granted(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        val battery = (context.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).isIgnoringBatteryOptimizations(context.packageName)
        val key = "$fine/$background/$battery"
        val p = params(context)
        val before = SecureStore.loadServiceRestart(context)
        val byAlarm = cause == ServiceStartCause.ALARM
        val d = decide(before, key, byAlarm, LocationForegroundService.running, SecureStore.loadSharingActive(context), fine, background, now, p)
        if (d != Decision.START) {
            if (!byAlarm) LogFile.log(TAG, "service not started: $d cause=${cause.id}")
            false
        } else {
            val started = LocationForegroundService.start(context, cause)
            val after = afterTry(before, key, started, now)
            SecureStore.saveServiceRestart(context, after)
            LogFile.log(TAG, "service start asked: accepted=$started cause=${cause.id} refusals=${after.refusals} battery_unrestricted=$battery")
            if (justGaveUp(before, after, p)) giveUp(context)
            started
        }
    } catch (e: Exception) {
        LogFile.log(TAG, "service not started: ${LogFile.brief(e)}")
        false
    }

    /** Android took the request but refused the foreground afterwards: a refusal like the others. */
    @Synchronized
    fun noteRefused(context: Context) {
        val before = SecureStore.loadServiceRestart(context)
        val after = before.copy(refusals = before.refusals + 1, lastTryMs = System.currentTimeMillis())
        SecureStore.saveServiceRestart(context, after)
        if (justGaveUp(before, after, params(context))) giveUp(context)
    }

    /** The recording loop runs: new tries next time, and nothing more to tell the owner. */
    @Synchronized
    fun noteRunning(context: Context) {
        val s = SecureStore.loadServiceRestart(context)
        if (s.refusals > 0) SecureStore.saveServiceRestart(context, s.copy(refusals = 0))
        RecordingControl.cancelLimited(context)
    }

    private fun giveUp(context: Context) {
        LogFile.log(TAG, "Android refused every start: the alarm records alone until a boot, an update, or the app is opened")
        SecureStore.logEvent(context, "service_refused", "")
        if (MvSettings.flag(context, MvSettings.RESTART_WARN)) RecordingControl.postLimited(context)
    }
}
