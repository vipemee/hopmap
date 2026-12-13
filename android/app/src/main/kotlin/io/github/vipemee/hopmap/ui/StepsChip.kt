package io.github.vipemee.hopmap.ui

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import io.github.vipemee.hopmap.R
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.days.DayText
import io.github.vipemee.hopmap.days.StepsToday
import io.github.vipemee.hopmap.location.StepCounter
import io.github.vipemee.hopmap.util.LogFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId

/**
 * U4-2: the discreet "4,210 steps" chip of the Map. The live step-counter listener exists ONLY between [start] (Map resumed)
 * and [stop] (Map paused): nothing runs in the background for it. Shown only when the permission is granted, the Settings
 * switch is on and today has steps; never "0 steps". The recording loop keeps writing the stored total; this chip adds the
 * steps counted since the last stored read (see [StepsToday]).
 */
internal class StepsChip(private val activity: AppCompatActivity, private val chip: TextView, private val scope: CoroutineScope) {

    private var listening = false
    private var lastCompute = 0L
    private val sm get() = activity.getSystemService(android.content.Context.SENSOR_SERVICE) as SensorManager
    private val listener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            if (event.sensor.type != Sensor.TYPE_STEP_COUNTER) return
            val now = SystemClock.elapsedRealtime()
            if (now - lastCompute < MIN_GAP_MS) return // thinned: the chip does not need every step
            lastCompute = now
            refresh(event.values[0].toLong())
        }
        override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {}
    }

    fun start() {
        scope.launch {
            val on = withContext(Dispatchers.IO) { SecureStore.loadShowStepsChip(activity) }
            if (!on || !StepCounter.present(activity) || !StepCounter.allowed(activity)) { hide(); return@launch }
            val sensor = sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER, false) ?: run { hide(); return@launch }
            if (!listening) {
                listening = sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL)
                LogFile.log("StepsChip", "live listener on=$listening")
            }
            refresh(null) // stored total at once; the first counter event adds the live part
        }
    }

    fun stop() {
        if (listening) {
            sm.unregisterListener(listener)
            listening = false
            LogFile.log("StepsChip", "live listener off")
        }
    }

    private fun hide() { chip.visibility = android.view.View.GONE }

    private fun refresh(current: Long?) {
        scope.launch {
            val total = withContext(Dispatchers.IO) {
                val today = LocalDate.now()
                val stored = SecureStore.daysStore(activity).loadSteps()[today.toEpochDay()] ?: 0L
                StepsToday.total(stored, SecureStore.loadLastStepCount(activity), SecureStore.loadLastStepMs(activity), current ?: -1L, System.currentTimeMillis(), ZoneId.systemDefault())
            }
            val show = StepsToday.shown(StepCounter.allowed(activity), true, total)
            if (!show) { hide(); return@launch }
            chip.text = DayText.steps(total!!)
            chip.contentDescription = activity.getString(R.string.steps_chip_desc, DayText.steps(total))
            chip.visibility = android.view.View.VISIBLE
        }
    }

    companion object { private const val MIN_GAP_MS = 5_000L }
}
