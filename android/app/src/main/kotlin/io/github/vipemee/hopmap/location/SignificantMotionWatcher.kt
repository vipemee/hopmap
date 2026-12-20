package io.github.vipemee.hopmap.location

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.hardware.TriggerEvent
import android.hardware.TriggerEventListener
import android.os.HandlerThread
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.util.LogFile
import io.github.vipemee.hopmap.util.UsageStats

/**
 * TYPE_SIGNIFICANT_MOTION watcher: a one-shot hardware trigger that fires when the sensor hub
 * detects motion likely to change the location (starting to walk, bike, drive…). It is the
 * ultra-low-power WAKE-UP signal — no GPS, no wakelock, no continuous accelerometer sampling.
 *
 * The trigger fires once and must be re-armed: [start] re-arms it after every fire, so
 * [awaitTrigger] can be called repeatedly. It only signals "movement started" (edge from
 * still); some phones also re-fire within seconds while moving in a pocket, so every trigger goes through a
 * [TriggerGate] cooldown (user setting) and a trigger suppressed meanwhile is delivered once when it ends.
 * While already moving (e.g. creeping in a traffic jam) it may NOT re-fire —
 * re-classification then comes from the regular fixes fed to the [MovementStateMachine].
 *
 * [requestTriggerSensor] delivers the trigger on the main looper (the callback only gates the trigger and
 * sends to a channel, so it stays cheap). The private HandlerThread is used only for the delayed delivery of a
 * trigger that was held back by the cooldown (the daemon runs on Dispatchers.IO threads, which have no Looper).
 */
class SignificantMotionWatcher(context: Context) {

    companion object {
        private const val TAG = "SignificantMotion"
    }

    private val appContext = context.applicationContext
    private val sensorManager = appContext.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val sensor = sensorManager.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION)
    private val triggerChannel = Channel<Unit>(Channel.CONFLATED)

    private val gate = TriggerGate { SecureStore.loadMotionCooldownMs(appContext) }
    private var handler: android.os.Handler? = null
    @Volatile private var deliveryPosted = false

    private var thread: HandlerThread? = null
    private var listener: TriggerEventListener? = null

    @Synchronized
    fun start() {
        if (sensor == null) {
            LogFile.log(TAG, "TYPE_SIGNIFICANT_MOTION not available on this device")
            return
        }
        stop()
        thread = HandlerThread("significant-motion").apply { start() }
        handler = android.os.Handler(thread!!.looper)
        val l = object : TriggerEventListener() {
            override fun onTrigger(event: TriggerEvent) {
                // B3-1: only one trigger per cooldown may advance a cycle; the others are counted, and one waiting trigger
                // is delivered when the cooldown ends (a real start of movement still gets its cycle).
                val now = System.currentTimeMillis()
                if (gate.onTrigger(now) == TriggerGate.Verdict.ACCEPT) {
                    LogFile.log(TAG, "significant motion trigger fired")
                    UsageStats.global.motionTrigger(true)
                    triggerChannel.trySend(Unit)
                } else {
                    UsageStats.global.motionTrigger(false)
                    val due = gate.pendingDueAt()
                    if (due != null && !deliveryPosted) {
                        deliveryPosted = true
                        handler?.postDelayed({
                            deliveryPosted = false
                            if (gate.takePending(System.currentTimeMillis())) {
                                LogFile.log(TAG, "significant motion: a trigger from the cooldown is delivered now")
                                triggerChannel.trySend(Unit)
                            }
                        }, (due - now).coerceAtLeast(1_000L))
                    }
                }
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

    @Synchronized
    fun stop() {
        try {
            listener?.let { sensorManager.cancelTriggerSensor(it, sensor) }
        } catch (e: Exception) {
            LogFile.log(TAG, "cancelTriggerSensor failed: ${e.message}")
        }
        listener = null
        handler?.removeCallbacksAndMessages(null)
        handler = null
        deliveryPosted = false
        thread?.quitSafely()
        thread = null
    }

    /**
     * Suspends until the trigger fires or [timeoutMs] elapses.
     * Returns true when significant motion was detected before the timeout.
     */
    suspend fun awaitTrigger(timeoutMs: Long): Boolean =
        withTimeoutOrNull(timeoutMs) {
            triggerChannel.receive()
            true
        } ?: false
}
