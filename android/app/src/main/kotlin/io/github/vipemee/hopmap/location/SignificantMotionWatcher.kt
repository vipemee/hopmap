package io.github.vipemee.hopmap.location

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.TriggerEvent
import android.hardware.TriggerEventListener
import android.os.HandlerThread
import kotlinx.coroutines.channels.Channel
import io.github.vipemee.hopmap.auth.MvSettings
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.util.LogFile
import io.github.vipemee.hopmap.util.UsageStats

/**
 * The wake-up sensors that start a cycle early. No GPS and no continuous accelerometer sampling.
 *
 * TYPE_SIGNIFICANT_MOTION: a one-shot hardware trigger that fires when the sensor hub detects motion likely to change the
 * location (starting to walk, bike, drive...). Always armed while recording; re-armed after every fire. It may not fire
 * (field bug of 2026-12-26: silent during a whole bike ride).
 *
 * TYPE_MOTION_DETECT, wake-up version (AT2): "the phone has been moving for a few seconds", so it also fires when the phone is
 * only picked up. Armed only while the movement state is stopped ([setStopped]), behind the setting; absent on many phones,
 * where nothing changes.
 *
 * Every trigger goes through the [MotionWakeGate] cooldown (user setting) and a trigger suppressed meanwhile is delivered
 * once when it ends. While already moving these sensors are not relied on: re-classification comes from the regular fixes
 * fed to the [MovementStateMachine].
 *
 * The callbacks only gate the trigger and send to a channel, so they stay cheap. A short partial wake lock (hard timeout)
 * keeps the CPU on from an accepted trigger until the recording loop has run its cycle ([releaseWake]). The private
 * HandlerThread is used for the delayed delivery of a trigger held back by the cooldown.
 */
class SignificantMotionWatcher(context: Context) {

    companion object {
        private const val TAG = "SignificantMotion"
    }

    private val appContext = context.applicationContext
    private val sensorManager = appContext.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val sensor = sensorManager.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION)
    private val detectSensor = sensorManager.getDefaultSensor(Sensor.TYPE_MOTION_DETECT, true)
    private val triggerChannel = Channel<MotionWakeGate.Source>(Channel.CONFLATED)
    private val wakeLock = runCatching {
        (appContext.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager)
            .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "hopmap:motion-cycle")
            .apply { setReferenceCounted(false) }
    }.getOrNull()

    private val gate = MotionWakeGate { SecureStore.loadMotionCooldownMs(appContext) }
    private var handler: android.os.Handler? = null
    private val deliveryPosted = java.util.concurrent.ConcurrentHashMap.newKeySet<MotionWakeGate.Source>()

    private var thread: HandlerThread? = null
    private var listener: TriggerEventListener? = null
    private var detectTrigger: TriggerEventListener? = null
    private var detectEvents: SensorEventListener? = null
    @Volatile private var detectWanted = false

    @Synchronized
    fun start() {
        stop()
        thread = HandlerThread("significant-motion").apply { start() }
        handler = android.os.Handler(thread!!.looper)
        if (detectSensor == null) LogFile.log(TAG, "wake-up TYPE_MOTION_DETECT not available on this device")
        if (sensor == null) {
            LogFile.log(TAG, "TYPE_SIGNIFICANT_MOTION not available on this device")
            return
        }
        val l = object : TriggerEventListener() {
            override fun onTrigger(event: TriggerEvent) {
                fired(MotionWakeGate.Source.SIGNIFICANT_MOTION)
                // one-shot sensor: re-arm for the next movement start
                try {
                    sensorManager.requestTriggerSensor(this, sensor)
                } catch (e: Exception) {
                    LogFile.log(TAG, "re-arm failed: ${e.message}")
                }
            }
        }
        listener = l
        try {
            sensorManager.requestTriggerSensor(l, sensor)
        } catch (e: Exception) {
            LogFile.log(TAG, "requestTriggerSensor failed: ${e.message}")
        }
    }

    /** AT2: arms the motion-detect sensor while the phone is stopped, disarms it otherwise. Safe to call at every cycle. */
    @Synchronized
    fun setStopped(stopped: Boolean) {
        val s = detectSensor ?: return
        val want = stopped && handler != null && MvSettings.flag(appContext, MvSettings.MOTION_DETECT)
        if (want == detectWanted) return
        detectWanted = want
        try {
            if (!want) disarmDetect()
            else if (s.reportingMode == Sensor.REPORTING_MODE_ONE_SHOT) {
                val l = object : TriggerEventListener() {
                    override fun onTrigger(event: TriggerEvent) {
                        fired(MotionWakeGate.Source.MOTION_DETECT)
                        rearmDetect(this)
                    }
                }
                detectTrigger = l
                if (!sensorManager.requestTriggerSensor(l, s)) LogFile.log(TAG, "motion detect: arming refused")
            } else {
                val l = object : SensorEventListener {
                    override fun onSensorChanged(event: SensorEvent) = fired(MotionWakeGate.Source.MOTION_DETECT)
                    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {}
                }
                detectEvents = l
                if (!sensorManager.registerListener(l, s, SensorManager.SENSOR_DELAY_NORMAL, handler)) LogFile.log(TAG, "motion detect: arming refused")
            }
            LogFile.log(TAG, "motion detect ${if (want) "armed" else "disarmed"}")
        } catch (e: Exception) {
            LogFile.log(TAG, "motion detect: ${e.message}")
        }
    }

    @Synchronized
    private fun rearmDetect(l: TriggerEventListener) {
        if (!detectWanted || l !== detectTrigger) return
        try {
            sensorManager.requestTriggerSensor(l, detectSensor)
        } catch (e: Exception) {
            LogFile.log(TAG, "motion detect re-arm failed: ${e.message}")
        }
    }

    private fun disarmDetect() {
        detectTrigger?.let { sensorManager.cancelTriggerSensor(it, detectSensor) }
        detectEvents?.let { sensorManager.unregisterListener(it) }
        detectTrigger = null
        detectEvents = null
    }

    // B3-1: only one trigger per cooldown may advance a cycle; the others are counted, and one waiting trigger
    // is delivered when the cooldown ends (a real start of movement still gets its cycle).
    private fun fired(source: MotionWakeGate.Source) {
        val now = System.currentTimeMillis()
        val detect = source == MotionWakeGate.Source.MOTION_DETECT
        if (gate.onTrigger(source, now) == TriggerGate.Verdict.ACCEPT) {
            LogFile.log(TAG, "wake trigger fired: sensor=${source.id}")
            UsageStats.global.motionTrigger(true, detect)
            deliver(source)
        } else {
            UsageStats.global.motionTrigger(false, detect)
            val due = gate.pendingDueAt(source)
            if (due != null && deliveryPosted.add(source)) {
                handler?.postDelayed({
                    deliveryPosted.remove(source)
                    if (gate.takePending(source, System.currentTimeMillis()) && (!detect || detectWanted)) {
                        LogFile.log(TAG, "wake trigger from the cooldown delivered now: sensor=${source.id}")
                        deliver(source)
                    }
                }, (due - now).coerceAtLeast(1_000L))
            }
        }
    }

    private fun deliver(source: MotionWakeGate.Source) {
        holdWake()
        triggerChannel.trySend(source)
    }

    /** Keeps the CPU on for the cycle a trigger asked for; released by [releaseWake], at the latest after the timeout. */
    fun holdWake() {
        runCatching { wakeLock?.acquire(MvSettings.ms(appContext, MvSettings.CYCLE_WAKELOCK_S)) }
    }

    fun releaseWake() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock.release() }
    }

    @Synchronized
    fun stop() {
        try {
            listener?.let { sensorManager.cancelTriggerSensor(it, sensor) }
            disarmDetect()
        } catch (e: Exception) {
            LogFile.log(TAG, "cancelTriggerSensor failed: ${e.message}")
        }
        listener = null
        detectWanted = false
        handler?.removeCallbacksAndMessages(null)
        handler = null
        deliveryPosted.clear()
        thread?.quitSafely()
        thread = null
        releaseWake()
    }

    /** One element per accepted trigger (conflated): the sensor that fired. */
    val triggers: kotlinx.coroutines.channels.ReceiveChannel<MotionWakeGate.Source> get() = triggerChannel
}
