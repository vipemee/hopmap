package io.github.vipemee.hopmap.location

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.coroutines.coroutineContext
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.sync.CycleUpload
import io.github.vipemee.hopmap.sync.Heartbeat
import io.github.vipemee.hopmap.sync.SyncScheduler
import io.github.vipemee.hopmap.util.LogFile

/**
 * Continuous sharing foreground service (foregroundServiceType="location", persistent notification
 * mandatory). Adaptive loop (ADR 10): each cycle, current position
 * (LocationProvider) → GeoJSON RFC 7946 → MLS encryption → PUT pos/ + hist/, then incoming sync
 * (other members' positions + relayed MLS messages) and cooperative history purge.
 * Interval: one target delay per movement state, see [AdaptiveInterval].
 * No wakelock of its own (the sync alarm that wakes this loop holds one until the cycle is over, see [ServiceCycles]). When the app is in the background the same cycle is driven by AlarmManager wake-ups
 * (SyncScheduler / SyncReceiver; there is no WorkManager in this app) and by the significant-motion trigger.
 */
class LocationForegroundService : Service() {

    companion object {
        private const val TAG = "LocationService"
        private const val NOTIF_ID = 1
        const val ACTION_START = "io.github.vipemee.hopmap.action.START"
        const val ACTION_STOP = "io.github.vipemee.hopmap.action.STOP"
        private const val EXTRA_CAUSE = "cause"

        @Volatile
        var running = false
            private set

        /** OF-A1: how the sync alarm wakes the loop below at the due time. */
        val cycles = ServiceCycles()

        /** [cause] says whether the owner did this (the visible notification channel) or not (the quiet one), see [ServiceStartCause]. */
        /**
         * R1: false when Android refused: from the background it throws ForegroundServiceStartNotAllowedException (Android 12+) or
         * SecurityException. Never throws; without the service the sync alarm records alone.
         */
        fun start(context: Context, cause: ServiceStartCause = ServiceStartCause.OTHER): Boolean = try {
            val i = Intent(context, LocationForegroundService::class.java).setAction(ACTION_START).putExtra(EXTRA_CAUSE, cause.id)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(i)
            } else {
                context.startService(i)
            }
            true
        } catch (e: Exception) {
            LogFile.log(TAG, "start refused by Android: cause=${cause.id} ${e.javaClass.simpleName}")
            false
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, LocationForegroundService::class.java))
        }
    }

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    @Volatile private var detector: MovementDetector? = null
    @Volatile private var motionWatcher: SignificantMotionWatcher? = null
    private var sensorThread: android.os.HandlerThread? = null
    private var loopStarted = false
    @Volatile private var startCause = ServiceStartCause.OTHER
    private var gaspReceiver: io.github.vipemee.hopmap.sync.GaspReceiver? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        LogFile.init(this)
        LogFile.log(TAG, "onCreate")
        // Nothing else here: startForeground must come first (onStartCommand), and the sensor
        // setup reads SecureStore (disk/Keystore I/O) — it is done on IO in the loop.
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            shutdown()
            return START_NOT_STICKY
        }
        val cause = ServiceStartCause.of(intent != null, intent?.getStringExtra(EXTRA_CAUSE))
        // startForeground FIRST, before any other work (the 5 s startForegroundService deadline).
        // It can throw (Android 12+ ForegroundServiceStartNotAllowedException from the background,
        // Android 14 SecurityException without the location permission): never crash the app
        // for it — log, stop, and let the alarm daemon keep recording.
        try {
            createNotificationChannels()
            androidx.core.app.ServiceCompat.startForeground(
                this,
                NOTIF_ID,
                buildNotification(ServiceStartCause.channelFor(cause)),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                } else {
                    0
                },
            )
        } catch (e: Exception) {
            LogFile.log(TAG, "startForeground refused, service not started: ${e.javaClass.simpleName}: ${e.message}")
            shutdown()
            val app = applicationContext
            if (cause != ServiceStartCause.USER) Thread { runCatching { ServiceRestart.noteRefused(app) } }.start() // R1: reads the disk
            return START_NOT_STICKY
        }
        LogFile.log(TAG, "onStartCommand action=${intent?.action} cause=${cause.id} channel=${ServiceStartCause.channelFor(cause)} previous_exit=${previousExit()}")
        io.github.vipemee.hopmap.util.UsageStats.global.serviceStart(cause.id)
        running = true
        startCause = cause
        if (!loopStarted) {
            loopStarted = true
            scope.launch { loop() }
        }
        return START_STICKY
    }

    /** Sensors on a dedicated HandlerThread (never the main looper), set up from IO. */
    private fun startSensors() {
        try {
            val t = android.os.HandlerThread("fgs-sensors").apply { start() }
            sensorThread = t
            detector = MovementDetector(this).also { it.start(android.os.Handler(t.looper)) }
            // Ultra-low-power wake-up on movement start (one-shot hardware trigger, re-armed).
            motionWatcher = SignificantMotionWatcher(this).also { it.start() }
            // F1: one batched step-counter listener for as long as recording runs (the one-shot read gave 0 steps on a walking phone).
            StepSensor.start(this, io.github.vipemee.hopmap.auth.MvSettings.ms(this, io.github.vipemee.hopmap.auth.MvSettings.STEP_BATCH_S))
            // F10-3: last-gasp broadcasts (low battery, shutdown, location switch) while recording.
            if (gaspReceiver == null) {
                val r = io.github.vipemee.hopmap.sync.GaspReceiver()
                androidx.core.content.ContextCompat.registerReceiver(this, r, io.github.vipemee.hopmap.sync.GaspReceiver.filter(), androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
                gaspReceiver = r
            }
        } catch (e: Exception) {
            LogFile.log(TAG, "sensor setup failed: ${e.message}")
        }
    }

    private suspend fun loop() {
        LogFile.log(TAG, "loop started")
        // R1: only the owner starts recording. Any other start, also the system's own, follows the owner's switch
        // (just after the owner's tap the switch may not be stored yet).
        if (startCause != ServiceStartCause.USER && !SecureStore.loadSharingActive(this)) {
            LogFile.log(TAG, "recording is off: service stopped (cause=${startCause.id})")
            shutdown()
            return
        }
        ServiceRestart.noteRunning(this)
        startSensors()
        SecureStore.loadGasp(this) // F2: drops a "shutdown" gasp of an earlier boot
        RecordingCycle.forget()
        val upload = CycleUpload(TAG)
        var wokenBy: MotionWakeGate.Source? = null // BF2: the previous wait ended on a wake-up sensor (which one)
        motionWatcher?.setStopped(MovementState.fromLabel(SecureStore.loadMovementClass(this)) == MovementState.STOPPED) // AT2
        var retryPending = false // BF2: this cycle is a quick retry after a motion cycle with no acceptable fix
        var retriesDone = 0
        var followUpPending = false // OF-A5: this cycle is a quick check after a motion trigger that found the phone still in place
        var followUpsDone = 0
        while (coroutineContext.isActive) {
            val account = SecureStore.loadAccount(this)
            if (account == null && !SecureStore.loadSharingActive(this)) {
                LogFile.log(TAG, "neither Murena account nor sharing — stopping service")
                shutdown()
                return
            }
            // Heartbeat: when stopped and due, refresh the shared position's datetime
            // WITHOUT taking a GPS fix (the costly part) — just a cheap re-publish.
            val now0 = System.currentTimeMillis()
            if (Heartbeat.isDue(this, now0)) {
                Heartbeat.publish(this)
                val hb = AdaptiveInterval.heartbeatNext(this)
                SecureStore.saveNextHbDueTs(this, now0 + hb)
                SyncScheduler.enqueue(this)
                LogFile.log(TAG, "heartbeat cycle (no GPS fix), next heartbeat in ${hb / 1000} s")
                waitForWake(hb)
                continue
            }
            val cycleStartTs = System.currentTimeMillis()
            cycles.cycleBegins()
            val thisWoken = wokenBy != null
            // AT2: motion detect also fires when the phone is only picked up: no series of long GPS retries for it.
            val thisWokenMoved = wokenBy == MotionWakeGate.Source.SIGNIFICANT_MOTION
            val thisRetry = retryPending
            wokenBy = null
            retryPending = false
            val thisFollowUp = followUpPending
            followUpPending = false
            val lockWaitMs = io.github.vipemee.hopmap.auth.MvSettings.ms(this, io.github.vipemee.hopmap.auth.MvSettings.CYCLE_WAKELOCK_S)
            val result = RecordingCycle.run(this, caller(longWait = thisRetry), lockWaitMs) {
                thisWoken || thisRetry || thisFollowUp || SecureStore.loadNextFixDueTs(this) <= System.currentTimeMillis() + 1_000L
            }
            if (result == null) { // OC3: the alarm ran this very cycle, or something still holds the lock
                if (SecureStore.loadNextFixDueTs(this) <= System.currentTimeMillis() + 1_000L)
                    SecureStore.saveNextFixDueTs(this, System.currentTimeMillis() + io.github.vipemee.hopmap.auth.MvSettings.ms(this, io.github.vipemee.hopmap.auth.MvSettings.RETRY_MIN_S))
                LogFile.log(TAG, "cycle left to another one")
                cycles.cycleEnds()
                motionWatcher?.releaseWake()
                wokenBy = waitUntilDue(cycleStartTs)
                continue
            }
            upload.send(this, result)
            // Re-arm the wake-up alarm at every cycle: even if it was lost (Doze, kill),
            // the foreground loop keeps the daemon alive while the app process lives.
            // The alarm interval follows the same movement state as this loop.
            io.github.vipemee.hopmap.sync.StatusPublisher.answerIfWatched(this) // F6: the watch answer, then re-arm
            val normalInterval = RecordingCycle.plannedMs(this, result)
            // BF2: a motion-triggered cycle (or its retry) with no acceptable fix is retried soon, up to a cap, instead of sleeping the stopped interval.
            val retryDecision = MotionRetryPolicy.decide(thisWokenMoved, thisRetry, result.accepted, retriesDone, SecureStore.loadMotionRetryMax(this), SecureStore.loadMotionRetryDelayMs(this), normalInterval)
            retryPending = retryDecision.retry
            retriesDone = retryDecision.retriesDone
            // OF-A5: the trigger came before the ride: look again soon a few times instead of one whole stopped interval later.
            val m = io.github.vipemee.hopmap.auth.MvSettings
            val follow = MotionFollowUp.decide(thisWoken || thisRetry, thisFollowUp, result.state, followUpsDone, m.get(this, m.FOLLOW_MAX).toInt(), m.ms(this, m.FOLLOW_S), normalInterval)
            followUpPending = follow.followUp && !retryDecision.retry
            followUpsDone = if (followUpPending) follow.done else 0
            val interval = if (followUpPending) follow.intervalMs else retryDecision.intervalMs
            if (followUpPending) LogFile.log(TAG, "motion trigger, phone still in place: quick check ${follow.done}/${m.get(this, m.FOLLOW_MAX).toInt()} in ${interval / 1000} s")
            if (retryDecision.retry) {
                io.github.vipemee.hopmap.util.UsageStats.global.motionRetry()
                LogFile.log(TAG, "motion cycle without an acceptable fix: retry ${retryDecision.retriesDone}/${SecureStore.loadMotionRetryMax(this)} in ${interval / 1000} s")
            }
            SecureStore.saveLastIntervalMs(this, interval)
            SecureStore.saveNextFixDueTs(this, System.currentTimeMillis() + interval)
            SyncScheduler.enqueue(this) // after the due time is stored: the alarm is armed for it
            LogFile.log(TAG, "next cycle in ${interval / 1000} s (state=${result.state.label})")
            io.github.vipemee.hopmap.sync.CycleNotes.noteQuiet(this, result.state)
            cycles.cycleEnds()
            motionWatcher?.setStopped(MovementState.fromLabel(SecureStore.loadMovementClass(this)) == MovementState.STOPPED) // AT2: armed only while stopped (the stored state: a failed cycle has no machine)
            motionWatcher?.releaseWake()
            wokenBy = waitUntilDue(cycleStartTs)
        }
    }

    /**
     * Sleeps until the next cycle OR until the significant-motion trigger fires (returned): when movement starts, the next point is taken
     * soon instead of waiting for the full (possibly "stopped") interval.
     * F5-3: the wait is a coroutine timeout on the UPTIME clock, which stops while the CPU is in deep sleep, so it can last far longer than
     * asked. The sync alarm (wall clock, wakes the phone) wakes this loop, or runs the cycle when it is overdue, and stores the next due time:
     * the wait goes in slices against the STORED time (the alarm or a watch lease may change it).
     */
    private suspend fun waitUntilDue(cycleStartTs: Long): MotionWakeGate.Source? {
        var trigger: MotionWakeGate.Source? = null
        while (trigger == null && coroutineContext.isActive) {
            val remaining = SecureStore.loadNextFixDueTs(this) - System.currentTimeMillis()
            if (remaining <= 1_000L) break
            trigger = waitForWake(minOf(remaining, SecureStore.loadServiceSliceMs(this)))
        }
        if (trigger == null) return null
        motionWatcher?.holdWake()
        // The event keeps its name (the desktop viewer knows it); the detail says which sensor woke the app.
        val detail = "state=${SecureStore.loadMovementClass(this)} sensor=${trigger.id}"
        SecureStore.logEvent(this, "significant_motion", detail)
        SecureStore.saveOwnTraceEvent(this, "significant_motion", detail, SecureStore.loadUserRetentionDays(this))
        // Debounce: the one-shot sensor can fire repeatedly; a trigger right after a cycle must not start another one immediately.
        val minMotion = SecureStore.loadMotionCycleMinIntervalMs(this)
        val elapsed = System.currentTimeMillis() - cycleStartTs
        // B3-1: a plain wait (it used to wait for the NEXT trigger, which ended the wait at once in a storm).
        if (elapsed < minMotion) kotlinx.coroutines.delay(minMotion - elapsed)
        return trigger
    }

    /** Waits [ms], or less when a wake-up sensor fires (returned) or the sync alarm wakes the loop (null: the caller looks at the due time again). */
    private suspend fun waitForWake(ms: Long): MotionWakeGate.Source? = kotlinx.coroutines.withTimeoutOrNull(ms) {
        val motion = motionWatcher?.triggers
        kotlinx.coroutines.selects.select<MotionWakeGate.Source?> {
            if (motion != null) motion.onReceive { it }
            cycles.wake.onReceive { null }
        }
    }

    /** What the shared cycle is told by this service: its sensor is always on, and Android lets it keep the GPS on. */
    private fun caller(longWait: Boolean) = CycleCaller(
        who = "service", tag = TAG, moving = { detector?.moving ?: true }, continuousGps = true, longWait = longWait, noPositionIsWalk = true,
    )

    private fun shutdown() {
        running = false
        cycles.cycleEnds()
        loopStarted = false
        scope.cancel()
        ContinuousGnss.stop(this)
        detector?.stop()
        motionWatcher?.stop()
        StepSensor.stop()
        gaspReceiver?.let { runCatching { unregisterReceiver(it) } }
        gaspReceiver = null
        sensorThread?.quitSafely()
        sensorThread = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        shutdown()
        super.onDestroy()
    }

    /**
     * N1: two channels. The owner's own (re)activation of recording uses the first (importance LOW, as before); every other
     * start (system restart, map reopened, boot, alarm) uses the second, importance MIN (no sound, no heads-up, no status-bar
     * icon). An app cannot raise a channel's importance after creation, hence two channels instead of switching one.
     */
    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(NotificationChannel(ServiceStartCause.CHANNEL_USER, getString(io.github.vipemee.hopmap.R.string.channel_recording_user), NotificationManager.IMPORTANCE_LOW))
            nm.createNotificationChannel(NotificationChannel(ServiceStartCause.CHANNEL_QUIET, getString(io.github.vipemee.hopmap.R.string.channel_recording_quiet), NotificationManager.IMPORTANCE_MIN))
        }
    }

    /** The reason the previous process ended (ApplicationExitInfo, API 30), or "unknown"; only the reason code, never content. */
    private fun previousExit(): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return "unknown"
        return try {
            val am = getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            am.getHistoricalProcessExitReasons(packageName, 0, 1).firstOrNull()?.let { "reason=${it.reason}" } ?: "none"
        } catch (e: Exception) { "unknown" }
    }

    private fun buildNotification(channelId: String): Notification {
        // Android requires a notification while the location foreground service runs, but it
        // is now silent, non-ongoing and minimal: it appears when recording is (re)activated
        // and can be dismissed — it no longer nags persistently.
        return NotificationCompat.Builder(this, channelId)
            .setContentTitle(getString(io.github.vipemee.hopmap.R.string.notif_recording_title))
            .setContentText(getString(io.github.vipemee.hopmap.R.string.notif_recording_text))
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setOngoing(false)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()
    }
}
