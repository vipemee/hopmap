package io.github.vipemee.hopmap.location

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener2
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import io.github.vipemee.hopmap.util.LogFile
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * F1: ONE long-lived, batched listener on the hardware step counter (TYPE_STEP_COUNTER, non-wakeup), registered by the
 * recording service for as long as it runs. The old one-shot read (register, wait 2 s for ONE event, unregister) gave a
 * delta of 0 on all 127 points of the 2026-12-17 log: on that phone the counter reports only to a listener that stays
 * registered, or a new registration returns the cached last value. A registered listener with a long report latency lets
 * the sensor hub keep the events in its FIFO (no CPU wake-up for them: the hub batches); [read] flushes it at each cycle
 * and takes the newest value.
 *
 * Battery: the counter is a hardware step detector of the hub; with maxReportLatency 10 min the AP is not woken for it
 * (non-wakeup sensor), so the cost is far below the GNSS (not measurable in the hourly lines; to confirm on the phone).
 */
object StepSensor {
    private const val TAG = "StepSensor"

    /** What one read found. [counter] is the cumulative count since boot. */
    class Reading(val counter: Long, val eventAgeMs: Long, val flushed: Boolean, val firstEventAfterMs: Long, val listenerAgeMs: Long)

    private val lock = Any()
    private var thread: HandlerThread? = null
    private var manager: SensorManager? = null
    private var listener: SensorEventListener2? = null
    @Volatile private var counter = -1L
    @Volatile private var eventElapsedMs = 0L
    @Volatile private var registeredAtMs = 0L
    @Volatile private var firstEventMs = 0L
    @Volatile private var flushLatch: CountDownLatch? = null

    val active: Boolean get() = synchronized(lock) { listener != null }

    /** Registers the batched listener when the sensor exists and the permission is granted. Idempotent. Returns true when it is active. */
    fun start(context: Context, maxReportLatencyMs: Long): Boolean = synchronized(lock) {
        if (listener != null) return true
        if (!StepCounter.allowed(context)) return false
        val sm = context.applicationContext.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val sensor = sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER, false) ?: return false
        val l = object : SensorEventListener2 {
            override fun onSensorChanged(event: SensorEvent) {
                if (event.sensor.type != Sensor.TYPE_STEP_COUNTER) return
                counter = event.values[0].toLong()
                eventElapsedMs = event.timestamp / 1_000_000L
                if (firstEventMs == 0L) firstEventMs = SystemClock.elapsedRealtime()
            }
            override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {}
            override fun onFlushCompleted(sensor: Sensor) { flushLatch?.countDown() }
        }
        val t = HandlerThread("step-batch").apply { start() }
        val ok = try {
            sm.registerListener(l, sensor, SensorManager.SENSOR_DELAY_NORMAL, (maxReportLatencyMs * 1000L).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(), Handler(t.looper))
        } catch (e: Exception) { LogFile.log(TAG, "register failed: ${e.javaClass.simpleName}"); false }
        if (!ok) { t.quitSafely(); return false }
        thread = t; manager = sm; listener = l
        counter = -1L; firstEventMs = 0L; registeredAtMs = SystemClock.elapsedRealtime()
        LogFile.log(TAG, "batched step listener registered (max report latency ${maxReportLatencyMs / 1000} s)")
        true
    }

    fun stop() = synchronized(lock) {
        val l = listener ?: return
        runCatching { manager?.unregisterListener(l) }
        thread?.quitSafely()
        listener = null; thread = null; manager = null; counter = -1L
        LogFile.log(TAG, "batched step listener unregistered")
    }

    /**
     * Flushes the batch (blocking up to [waitMs]; call from a worker thread) and returns the newest counter, or null when no listener is
     * active or the sensor delivered nothing yet.
     */
    fun read(waitMs: Long): Reading? {
        val sm: SensorManager
        val l: SensorEventListener2
        synchronized(lock) { sm = manager ?: return null; l = listener ?: return null }
        val latch = CountDownLatch(1)
        flushLatch = latch
        val flushed = try {
            sm.flush(l) && latch.await(waitMs, TimeUnit.MILLISECONDS)
        } catch (e: Exception) { false } finally { flushLatch = null }
        val c = counter
        if (c < 0) return null
        val now = SystemClock.elapsedRealtime()
        val first = if (firstEventMs > 0L) firstEventMs - registeredAtMs else -1L
        return Reading(c, (now - eventElapsedMs).coerceAtLeast(0L), flushed, first, now - registeredAtMs)
    }
}
