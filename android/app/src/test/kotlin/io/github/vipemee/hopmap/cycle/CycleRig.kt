package io.github.vipemee.hopmap.cycle

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.location.Location
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import io.github.vipemee.hopmap.auth.MvSettings
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.group.FakeKeys
import io.github.vipemee.hopmap.group.HopMapOnMemory
import io.github.vipemee.hopmap.location.ContinuousGnss
import io.github.vipemee.hopmap.location.LocationForegroundService
import io.github.vipemee.hopmap.location.LocationProvider
import io.github.vipemee.hopmap.location.MotionWakeGate
import io.github.vipemee.hopmap.location.MovementDetector
import io.github.vipemee.hopmap.location.SignificantMotionWatcher
import io.github.vipemee.hopmap.location.StepCounter
import io.github.vipemee.hopmap.store.TraceStore
import io.github.vipemee.hopmap.sync.SyncReceiver
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.robolectric.Robolectric
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.spec.SecretKeySpec
import kotlin.coroutines.Continuation

/** One measured position. [cont]: from the continuous GPS, else from a check. */
class Shot(
    val t: Long, val lat: Double, val lon: Double, val acc: Float?, val provider: String, val speed: Float? = null, val cont: Boolean = false,
)

/** One check of the recording: when, what the sensors say then, and the positions the phone delivers during it (none = no fix). */
class Beat(
    val t: Long, val shots: List<Shot>, val moving: Boolean = true, val steps: Long? = null, val stepAgeMs: Long? = null,
    /** Fixes of the continuous GPS before this check; delivered only when that request is open. */
    val stream: List<Shot> = emptyList(),
)

/** What the simulated phone's sensors say now. */
object Sensors {
    @Volatile var beat: Beat? = null
    @Volatile var next = 0
    @Volatile var stepsRead = false
    @Volatile var lastStepReadMs = 0L
    @Volatile var stepReads = 0
    @Volatile var fixesAsked = 0

    /** The limit of the long wait asked for during this check; 0 = only normal waits. */
    @Volatile var longWaitMs = 0L

    /** A slow fix (real ms), and how many fixes were waited for at once at most. */
    @Volatile var slowMs = 0L
    val waiting = AtomicInteger()
    val mostWaiting = AtomicInteger()

    fun reset() { longWaitMs = 0L; slowMs = 0L; waiting.set(0); mostWaiting.set(0); beat = null; next = 0; stepsRead = false; lastStepReadMs = 0L; stepReads = 0; fixesAsked = 0 }
    fun set(b: Beat) { longWaitMs = 0L; beat = b; next = 0; stepsRead = false }
}

fun Shot.location() = Location(provider).also { l ->
    l.latitude = lat; l.longitude = lon; l.time = t
    acc?.let { l.accuracy = it }
    speed?.let { l.speed = it }
}

@Implements(LocationProvider::class)
class FakeFixes {
    @Implementation
    fun getFreshLocation(context: Context, longWait: Boolean, longWaitMaxMs: Long, onProvisional: Function1<Location, Unit>?): Location {
        Sensors.fixesAsked++
        if (longWait) Sensors.longWaitMs = longWaitMaxMs
        Sensors.mostWaiting.accumulateAndGet(Sensors.waiting.incrementAndGet(), ::maxOf)
        if (Sensors.slowMs > 0L) Thread.sleep(Sensors.slowMs)
        Sensors.waiting.decrementAndGet()
        val shot = Sensors.beat?.shots?.getOrNull(Sensors.next++) ?: throw IllegalStateException("No position in this check")
        CycleRig.clock(shot.t + 1_000L)
        return shot.location()
    }
}

@Implements(StepCounter::class)
class FakeSteps {
    @Implementation
    fun sample(context: Context, waitMs: Long): StepCounter.Sample {
        val now = SystemClock.uptimeMillis()
        val b = Sensors.beat
        Sensors.stepReads++
        val dt = if (Sensors.lastStepReadMs > 0L) now - Sensors.lastStepReadMs else 0L
        if (b?.steps == null) return StepCounter.Sample(null, 0L)
        Sensors.lastStepReadMs = now
        val d = if (Sensors.stepsRead) 0L else b.steps
        Sensors.stepsRead = true
        return StepCounter.Sample(d, dt, b.stepAgeMs)
    }
}

@Implements(MovementDetector::class)
class FakeMotion {
    @Implementation
    fun getMoving(): Boolean = Sensors.beat?.moving ?: true

    @Implementation
    fun start(handler: android.os.Handler?) {}
}

@Implements(MovementDetector.Companion::class)
class FakeMotionSample {
    @Implementation
    fun sampleMotion(context: Context, waitMs: Long, done: Continuation<Boolean>): Any = Sensors.beat?.moving ?: true
}

/**
 * OC1: the REAL recording service and the REAL sync alarm of the app, on a simulated phone: the real encrypted store, the real rules, a clock
 * and sensors set by the test. The same scenes and backups run on two versions of the app; the lines they give are compared.
 */
class CycleRig(private val by: By) {
    enum class By { SERVICE, ALARM }

    val app: HopMapOnMemory = ApplicationProvider.getApplicationContext()
    private var service: ServiceController<LocationForegroundService>? = null

    init {
        Sensors.reset()
        ContinuousGnss.stop(app)
        // each application of the simulated phone has its own files: the store of the test before is closed
        TraceStore::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
        org.robolectric.Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION)
        val lm = app.getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager
        org.robolectric.Shadows.shadowOf(lm).setProviderEnabled(android.location.LocationManager.GPS_PROVIDER, true)
        FakeKeys.keys["hopmap_store_mac_v1"] = SecretKeySpec(ByteArray(32) { it.toByte() }, "HmacSHA256") // the simulated keystore makes AES keys only
        SecureStore.saveSharingActive(app, true)
        MvSettings.put(app, MvSettings.PROBATION_DELAY, 0f) // a real wait: the time of the extra fix comes from the test
        MvSettings.put(app, MvSettings.RESTART_MAX, 0f) // the alarm does not start the service here
        MvSettings.put(app, MvSettings.RETRY_MAX_S, MvSettings.get(app, MvSettings.RETRY_MIN_S)) // no chance in the results
    }

    /** One check; returns its line. */
    fun beat(b: Beat): String {
        for (s in b.stream) if (ContinuousGnss.isRunning()) { clock(s.t); onFix.invoke(ContinuousGnss, s.location()) }
        Sensors.set(b)
        clock(b.t)
        SecureStore.saveNextFixDueTs(app, b.t)
        if (by == By.SERVICE) serviceCycle() else alarmCycle()
        return line(b)
    }

    private fun serviceCycle() {
        val cycles = LocationForegroundService.cycles
        val ticket = cycles.ticket()
        if (service == null) service = Robolectric.buildService(LocationForegroundService::class.java).create().startCommand(0, 1) else cycles.poke()
        runBlocking {
            check(cycles.answered(ticket, 60_000L)) { "the loop did not run" }
            cycles.idle(60_000L)
        }
    }

    fun alarmCycle() {
        val receiver = SyncReceiver()
        val pending = Class.forName("org.robolectric.shadows.ShadowBroadcastPendingResult")
        val result = pending.getDeclaredMethod("create", Int::class.java, String::class.java, android.os.Bundle::class.java, Boolean::class.java)
            .apply { isAccessible = true }.invoke(null, 0, null, null, false) as BroadcastReceiver.PendingResult
        BroadcastReceiver::class.java.getMethod("setPendingResult", BroadcastReceiver.PendingResult::class.java).invoke(receiver, result)
        receiver.onReceive(app, Intent(app, SyncReceiver::class.java).setAction(SyncReceiver.ACTION_SYNC))
        val shadow = Shadow.extract<Any>(result)
        val done = pending.getDeclaredMethod("getFuture").apply { isAccessible = true }.invoke(shadow) as java.util.concurrent.Future<*>
        done.get(60, TimeUnit.SECONDS)
    }

    /** The motion sensor of the running service fires. */
    fun motion() {
        val watcher = LocationForegroundService::class.java.getDeclaredField("motionWatcher").apply { isAccessible = true }.get(service!!.get()) as SignificantMotionWatcher
        @Suppress("UNCHECKED_CAST")
        val channel = SignificantMotionWatcher::class.java.getDeclaredField("triggerChannel").apply { isAccessible = true }.get(watcher) as Channel<MotionWakeGate.Source>
        channel.trySend(MotionWakeGate.Source.SIGNIFICANT_MOTION)
    }

    private fun line(b: Beat): String {
        val raw = SecureStore.parkingStore(app).loadTraceRowsBetween(TraceStore.KIND_RAW, b.t, b.t + 600_000L).asReversed().asSequence()
            .map { JSONObject(it) }.firstOrNull { !it.isNull("geometry") }?.getJSONObject("properties")
        val state = SecureStore.loadMovementClass(app)
        val cand = SecureStore.loadMovementCandidate(app)
        return "$state${cand?.let { ">$it" } ?: ""} ${raw?.optString("rejected")?.ifEmpty { "ok" } ?: "-"} ${raw?.optString("movement") ?: "-"} gps=${if (ContinuousGnss.isRunning()) "on" else "off"}"
    }

    fun rows(kind: Int, from: Long, to: Long): List<JSONObject> =
        SecureStore.parkingStore(app).loadTraceRowsBetween(kind, from, to).map { JSONObject(it) }.sortedBy { it.getJSONObject("properties").optString("timestamp") }

    fun close() {
        service?.destroy()
        service = null
        ContinuousGnss.stop(app)
    }

    companion object {
        private val onFix = ContinuousGnss::class.java.getDeclaredMethod("onFix", Location::class.java).apply { isAccessible = true }

        /** The simulated clock never goes back. */
        fun clock(t: Long) { if (t > SystemClock.uptimeMillis()) SystemClock.setCurrentTimeMillis(t) }
    }
}
