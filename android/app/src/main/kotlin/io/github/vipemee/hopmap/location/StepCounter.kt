package io.github.vipemee.hopmap.location

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import io.github.vipemee.hopmap.auth.MvSettings
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.days.StepEvidence
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Hardware step counter (TYPE_STEP_COUNTER, NON-wakeup): the sensor hub counts steps even
 * while the CPU sleeps, and reading it costs nothing extra when the app is already awake
 * (each location cycle). The wakeup variant is deliberately NOT used — it would wake the
 * AP per batch for no benefit (significant motion already covers "wake on movement").
 *
 * Used two ways:
 * - the step delta since the last cycle is stored on each trace point ("steps" property);
 * - in [MovementStateMachine], steps > 0 is WALKING evidence when no fresh GPS speed exists
 *   (indoors / coarse network fixes), before falling back to the accelerometer. In a car
 *   the counter stays at 0, so it also corroborates VEHICLE when speed is missing.
 */
object StepCounter {

    /** The switch "Count my steps" (OF-B8), kept in memory: [allowed] is asked from the UI thread and at every cycle. */
    @Volatile private var enabledCache: Boolean? = null

    fun enabled(context: Context): Boolean = enabledCache ?: SecureStore.loadStepsEnabled(context).also { enabledCache = it }

    fun setEnabled(context: Context, on: Boolean) {
        enabledCache = on
        SecureStore.saveStepsEnabled(context, on)
        if (!on) StepSensor.stop() // the next read forgets the baseline (see [sampleDelta])
    }

    /** True when the counter may be read: the owner's switch is on and Android allows it. */
    fun allowed(context: Context): Boolean = enabled(context) && permitted(context)

    /**
     * True when this phone lets us read the counter: below Android 10 always, from Android 10 only once the
     * owner allowed "Physical activity" (ACTIVITY_RECOGNITION). Without it the sensor delivers nothing.
     */
    fun permitted(context: Context): Boolean =
        android.os.Build.VERSION.SDK_INT < 29 ||
            context.checkSelfPermission(android.Manifest.permission.ACTIVITY_RECOGNITION) == android.content.pm.PackageManager.PERMISSION_GRANTED

    /** True when the phone has a hardware step counter at all (no permission needed to ask). */
    fun present(context: Context): Boolean =
        (context.getSystemService(Context.SENSOR_SERVICE) as SensorManager).getDefaultSensor(Sensor.TYPE_STEP_COUNTER, false) != null

    @Volatile private var lastDiagLogMs = 0L

    /**
     * F1: the step delta since the last read (null = unknown), and the day total is fed from the same read. With the batched listener of
     * [StepSensor] running (the recording service) the newest counter value comes from a flush; without it (app closed: the alarm daemon,
     * the Map alone) the old one-shot read is the fallback.
     */
    fun sampleDelta(context: Context, waitMs: Long = 2_000L): Long? = sample(context, waitMs).delta

    /** VE1: a delta and the real time it covers (ms, 0 = unknown): another reader (the Map's refresh) may have read the counter since the last cycle. */
    class Sample(
        val delta: Long?, val dtMs: Long,
        /** DS3: time since the last step was made (ms); null = unknown (no batched listener). */
        val ageMs: Long? = null,
    )

    /** See [sampleDelta]. */
    fun sample(context: Context, waitMs: Long = 2_000L): Sample {
        val none = Sample(null, 0L)
        if (!allowed(context)) {
            // Switched off or no permission: no read at all. Forget the baseline so that steps walked before a later "allow"
            // (or while the permission was withdrawn) are never added to a day.
            if (SecureStore.loadLastStepCount(context) >= 0) SecureStore.saveLastStepCount(context, -1L)
            return none
        }
        if (LocationForegroundService.running && !StepSensor.active) StepSensor.start(context, MvSettings.ms(context, MvSettings.STEP_BATCH_S))
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val sensor = sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER, false) ?: return none
        val now = System.currentTimeMillis()
        var current = -1L
        var src = "oneshot"
        var eventAge: Long? = null
        var first: Long? = null
        var flushed: Boolean? = null
        val r = StepSensor.read(MvSettings.ms(context, MvSettings.STEP_FLUSH_WAIT_S))
        if (r != null) {
            current = r.counter; src = "listener"; eventAge = r.eventAgeMs; first = r.firstEventAfterMs; flushed = r.flushed
        } else {
            val latch = CountDownLatch(1)
            val box = longArrayOf(-1L)
            val t0 = android.os.SystemClock.elapsedRealtime()
            val listener = object : SensorEventListener {
                override fun onSensorChanged(event: SensorEvent) {
                    if (event.sensor.type == Sensor.TYPE_STEP_COUNTER) {
                        box[0] = event.values[0].toLong()
                        latch.countDown()
                    }
                }
                override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {}
            }
            // One-shot read needs a Looper thread (callers are on Dispatchers.IO, which has none).
            val thread = android.os.HandlerThread("step-sample").apply { start() }
            try {
                sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL, android.os.Handler(thread.looper))
                latch.await(waitMs, TimeUnit.MILLISECONDS)
            } finally {
                sm.unregisterListener(listener)
                thread.quitSafely()
            }
            current = box[0]
            if (current >= 0) first = android.os.SystemClock.elapsedRealtime() - t0
        }
        if (current < 0) {
            logDiag(now, "$src(no event)", -1L, null, first, null, null, null, false, flushed)
            return none
        }
        val last = SecureStore.loadLastStepCount(context)
        val lastMs = SecureStore.loadLastStepMs(context)
        // D2: the same read feeds the daily step total (reboot-safe, split at midnight, see StepLedger).
        val ledger = io.github.vipemee.hopmap.days.StepLedger.add(last, lastMs, current, now, java.time.ZoneId.systemDefault())
        if (ledger.perDate.isNotEmpty()) SecureStore.addDaySteps(context, ledger.perDate)
        SecureStore.saveLastStepMs(context, now)
        SecureStore.saveLastStepCount(context, current)
        val raw = StepEvidence.rawDelta(last, current)
        val window = MvSettings.get(context, MvSettings.STEP_ALIVE_H).toLong() * 3_600_000L
        val aliveBefore = StepEvidence.alive(SecureStore.loadLastStepNonZeroMs(context), now, window)
        val anySteps = (raw != null && raw > 0L) || ledger.perDate.values.any { it > 0L }
        if (anySteps) SecureStore.saveLastStepNonZeroMs(context, now)
        val aliveAfter = aliveBefore || anySteps
        val delta = StepEvidence.known(raw, aliveAfter)
        logDiag(now, src, current, eventAge, first, if (last >= 0 && lastMs > 0) now - lastMs else null, raw, delta, aliveAfter, flushed, aliveBefore)
        return Sample(delta, if (lastMs > 0L) (now - lastMs).coerceAtLeast(0L) else 0L, eventAge)
    }

    private fun logDiag(now: Long, src: String, counter: Long, eventAge: Long?, first: Long?, baselineAge: Long?, raw: Long?, delta: Long?, alive: Boolean, flushed: Boolean?, aliveBefore: Boolean = alive) {
        if (!StepEvidence.shouldLog(delta, aliveBefore, alive, now - lastDiagLogMs, 600_000L)) return
        lastDiagLogMs = now
        io.github.vipemee.hopmap.util.LogFile.log("StepCounter", StepEvidence.diagLine(src, counter, eventAge, first, baselineAge, delta, raw, alive, flushed))
    }
}
