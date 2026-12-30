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
import io.github.vipemee.hopmap.group.GroupSync
import io.github.vipemee.hopmap.sync.Heartbeat
import io.github.vipemee.hopmap.sync.PositionOutbox
import io.github.vipemee.hopmap.sync.SoloSync
import io.github.vipemee.hopmap.sync.SyncScheduler
import io.github.vipemee.hopmap.util.LogFile
import io.github.vipemee.hopmap.webdav.DavCredentials
import io.github.vipemee.hopmap.webdav.WebDavClient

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
    private var lastSpeed: Float? = null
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
        // With a Murena account the personal trace is also kept in the account's HopMap/solo/ (ADR 15).
        var solo: SoloSync? = null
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
            // F5-2: the gap check compares with the PREVIOUS cycle, so it runs before the time is overwritten.
            SyncScheduler.checkRecordingGap(this, cycleStartTs)
            val prevCycleTs = SecureStore.loadLastCycleTs(this) // MV1: for the steps per second of this cycle
            SecureStore.saveLastCycleTs(this, cycleStartTs)
            var geojson: String? = null
            var accepted = false
            var noFixNow = false // MV4: no GPS signal for several cycles: the movement state is unknown, the state machine is not fed
            var thinnedUpload: List<String>? = null // F4-3: points to queue instead of the fresh fix (vehicle state)
            var machine = MovementStateMachine()
            try {
                val retention = SecureStore.loadUserRetentionDays(this)
                val loc = LocationProvider.getFreshLocation(this, longWait = thisRetry) { provisional ->
                    // Coarse provisional fixes received while waiting for a refined one go to
                    // the RAW trace verbatim (flagged provisional) — only the qualified fix can
                    // reach the filtered trace.
                    try {
                        SecureStore.saveOwnTracePointRaw(
                            this,
                            LocationProvider.stampGeoJson(
                                LocationProvider.buildGeoJson(provisional),
                                SecureStore.loadLastIntervalMs(this),
                                provisional = true,
                                movement = SecureStore.loadMovementClass(this),
                            ),
                            retention,
                        )
                    } catch (e: Exception) {
                        LogFile.log(TAG, "raw provisional point: ${e.message}")
                    }
                }
                val oldFix = FixAge.noteCheck(this, loc) // ST2 + R3: a real check, what it got, and when that was measured
                lastSpeed = if (loc.hasSpeed() && !oldFix) loc.speed else null // R3: an old speed says nothing about now
                val stillFixes = mutableListOf(StillSince.fixOf(this, loc)) // R2: read now, while the age of the fix is known
                // Hardware step counter (free non-wakeup read at each cycle): delta since the
                // last cycle, used as walking evidence when no fresh GPS speed exists.
                val stepSample = StepCounter.sample(this)
                val stepsDelta = stepSample.delta
                // Persist the raw movement inputs so the daemon (app closed) uses the same
                // interval rule as this foreground loop.
                SecureStore.saveMovementState(this, detector?.moving ?: true, lastSpeed)
                // Feed the shared movement state machine (asymmetric hysteresis: fast upgrade,
                // slow downgrade — a traffic jam does not reclassify the device).
                machine = SecureStore.restoreMovementMachine(this)
                // Age of the speed = age of the fix that carries it (the stored "last speed at"
                // was just rewritten by saveMovementState above, so it was always ~0).
                val speedAgeMs = if (lastSpeed != null) {
                    (System.currentTimeMillis() - loc.time).coerceAtLeast(0L)
                } else {
                    Long.MAX_VALUE
                }
                // F11: speed between successive good fixes + average speed over a gap.
                val locGeo = LocationProvider.buildGeoJson(loc)
                // MV4: a cycle with only a coarse or non-GPS fix is unusable; after a few in a row the phone says so instead of guessing walking.
                val preVerdict = try { PositionGate.check(this, locGeo, SecureStore.loadMovementClass(this), commit = false) } catch (e: Exception) { null }
                val stillNow = !(detector?.moving ?: true) // MV8: the accelerometer reports stillness (its own delay)
                val stillP = SecureStore.loadStillStopParams(this)
                noFixNow = noteFixOutcome(!oldFix && NoGpsFix.usable(preVerdict), StillStop.noFixCycles(SecureStore.loadNoFixCycles(this), MovementState.fromLabel(SecureStore.loadMovementClass(this)), stillNow, stillP)).inNoFix
                noteNonGpsRide(loc, !oldFix && NoGpsFix.usable(preVerdict) && loc.provider == android.location.LocationManager.GPS_PROVIDER, oldFix) // GW2
                var evidence = ImpliedSpeed.Evidence()
                val prevState = machine.state
                val gateNow = SecureStore.loadVehicleGate(this)
                val disp = if (noFixNow) null else MovementEvidence.displacement(this, locGeo) // MV1: before observe/check advance anything
                if (!noFixNow) evidence = MovementEvidence.observe(this, locGeo)
                fun evalFix(l: android.location.Location, stepRead: StepCounter.Sample, ev: io.github.vipemee.hopmap.location.ImpliedSpeed.Evidence, d: MovementEvidence.Displacement?, probation: Boolean, since: Long, old: Boolean, fromPrevious: MovementEvidence.Displacement? = d) {
                    // MV2: the cycle's own fix may be a fused one without a speed: prefer the latest continuous GPS fix that has one.
                    val l0 = l
                    val steps = stepRead.delta
                    val alt = if (!(l0.provider == "gps" && l0.hasSpeed())) ContinuousGnss.latestGpsSpeed(SecureStore.loadSpeedMaxAgeMs(this)) else null
                    val l = alt ?: l0
                    val spd = if (l.hasSpeed() && !(old && alt == null)) l.speed else null
                    machine.evaluate(
                        moving = detector?.moving ?: true,
                        speedMps = spd,
                        speedAgeMs = if (spd != null) (System.currentTimeMillis() - l.time).coerceAtLeast(0L) else Long.MAX_VALUE,
                        nowMs = System.currentTimeMillis(),
                        vehicleSpeedMps = SecureStore.loadVehicleSpeedMps(this),
                        walkingSpeedMps = SecureStore.loadWalkingSpeedMps(this),
                        speedMaxAgeMs = SecureStore.loadSpeedMaxAgeMs(this),
                        upgradeConfirmMs = SecureStore.loadMovementUpgradeConfirmMs(this),
                        downgradeAfterMs = SecureStore.loadMovementDowngradeAfterMs(this),
                        stepsDelta = steps,
                        vehicleHoldMs = SecureStore.loadVehicleHoldMs(this),
                        impliedSpeedMps = ev.speedMps,
                        impliedPairs = ev.pairs,
                        gapSpeedMps = ev.gapSpeedMps,
                        impliedMinPairs = SecureStore.loadImpliedMinPairs(this),
                        speedAccM = if (l.hasAccuracy()) l.accuracy else null,
                        speedProvider = l.provider,
                        impliedSpanMs = ev.spanMs,
                        gate = gateNow,
                        stepsPerS = steps?.let { it * 1000f / (System.currentTimeMillis() - since).coerceAtLeast(1_000L) },
                        displacementM = d?.distM, displacementAccSumM = d?.accSumM, displacementDtMs = d?.dtMs ?: 0L,
                        fromHitM = fromPrevious?.distM, fromHitAccSumM = fromPrevious?.accSumM, fromHitDtMs = fromPrevious?.dtMs ?: 0L,
                        probation = probation,
                        satsUsed = LocationProvider.satsUsedRecent(),
                        stepsDtMs = stepRead.dtMs,
                        stepAgeMs = stepRead.ageMs,
                    )
                }
                if (!noFixNow) evalFix(loc, stepSample, evidence, disp, false, prevCycleTs.takeIf { it > 0L } ?: (System.currentTimeMillis() - 60_000L), oldFix)
                // MV1: ONE credible vehicle reading asks for ONE extra fix a few seconds later; it upgrades at once if it agrees.
                // DS1: when the extra fix is itself the first one at a vehicle speed, one more is taken (never more than probationMax in a cycle).
                var extraFixes = 0
                var lastFixTime = loc.time
                var lastFixGeo = locGeo
                while (machine.probationWanted && extraFixes < gateNow.probationMax) {
                    extraFixes++
                    var gotOne = false
                    try {
                        // F7: the continuous GNSS starts at the first credible reading, so the extra fix (and the fixes after it) come from a stream, not a cold start.
                        if (io.github.vipemee.hopmap.auth.MvSettings.flag(this, io.github.vipemee.hopmap.auth.MvSettings.GNSS_AT_PROBATION) && SecureStore.loadVehicleContinuousGps(this) && machine.lastDecision?.probation.let { it == "asked" || it == "disp" }) {
                            ContinuousGnss.ensure(this, SecureStore.loadVehicleGpsIntervalMs(this), SecureStore.loadVehicleGpsMinDistanceM(this), SecureStore.loadGnssDutyParams(this))
                        }
                        kotlinx.coroutines.delay(gateNow.probationDelayMs)
                        val loc2 = LocationProvider.getFreshLocation(this)
                        if (loc2.time > lastFixTime) {
                            gotOne = true
                            lastFixTime = loc2.time
                            val g2 = LocationProvider.buildGeoJson(loc2)
                            val d2 = MovementEvidence.displacement(this, g2)
                            val ev2 = MovementEvidence.observe(this, g2)
                            val steps2 = StepCounter.sample(this)
                            val t2 = System.currentTimeMillis()
                            val old2 = FixAge.noteCheck(this, loc2)
                            stillFixes.add(StillSince.fixOf(this, loc2))
                            evalFix(loc2, steps2, ev2, d2, true, t2 - gateNow.probationDelayMs, old2, MovementEvidence.between(lastFixGeo, g2))
                            lastFixGeo = g2
                            LogFile.log(TAG, "probation (${machine.lastDecision?.probation ?: "-"}): extra fix ${(loc2.time - loc.time) / 1000} s later, result ${machine.lastDecision?.describe()}")
                            // The extra fix is a normal point of the trace (raw always, filtered when accepted).
                            val g2s = LocationProvider.stampGeoJson(g2, SecureStore.loadLastIntervalMs(this), movement = machine.state.label)
                            val v2 = PositionGate.check(this, g2s)
                            SecureStore.saveOwnTracePointRaw(this, PositionGate.markRaw(g2s, v2), retention)
                            if (v2 == PositionAcceptance.Verdict.ACCEPT && loc2.hasAccuracy() && loc2.accuracy < SecureStore.loadGoodAccuracyM(this)) OwnPosition.advance(this, g2s) // FB2
                            if (v2.accepted && loc2.hasAccuracy() && loc2.accuracy < SecureStore.loadGoodAccuracyM(this)) {
                                for (t in io.github.vipemee.hopmap.trace.TraceRecorder.offer(this, g2s, vehicle = machine.state == MovementState.VEHICLE)) {
                                    SecureStore.saveOwnTracePoint(this, t, retention)
                                    if (io.github.vipemee.hopmap.sync.UploadPacer.enabled(this)) io.github.vipemee.hopmap.sync.UploadPacer.defer(this, t)
                                }
                            }
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        LogFile.log(TAG, "vehicle probation: no extra fix (${LogFile.brief(e)})")
                    }
                    if (!gotOne) break
                }
                // MV8: a still phone with no good GPS fix (this cycle or the continuous GNSS) leaves the vehicle state now.
                val goodGpsNow = (NoGpsFix.usable(preVerdict) && StillStop.goodGps(loc.provider, if (loc.hasAccuracy()) loc.accuracy else null, gateNow.maxAccM)) ||
                    ContinuousGnss.latestGpsSpeed(SecureStore.loadSpeedMaxAgeMs(this))?.let { StillStop.goodGps(it.provider, if (it.hasAccuracy()) it.accuracy else null, gateNow.maxAccM) } == true
                if (StillStop.shouldStop(machine.state, stillNow, goodGpsNow, stillP)) {
                    LogFile.log(TAG, "still phone, no good GPS fix: vehicle -> stopped (no movement for the still delay)")
                    machine.forceStopped(System.currentTimeMillis())
                }
                val vehicleWalk = if (prevState == MovementState.VEHICLE) machine.vehicleWalk else null // VE3: before the parking and the days look at the trace
                if (vehicleWalk != null) SecureStore.addVehicleWalk(this, vehicleWalk, retention)
                SecureStore.saveMovementAux(this, machine)
                SecureStore.saveMovementClass(this, machine.state.label, machine.candidate?.label, machine.candidateSinceMs, stillFixes.filterNotNull())
                SecureStore.saveLastVehicleSpeedAtMs(this, machine.lastVehicleSpeedAtMs)
                // F6/F7: what the next planning needs (a displacement seen while stopped, a coarse-only cycle).
                NextCycle.note(this, oldFix || !(loc.hasAccuracy() && loc.accuracy <= SecureStore.loadMaxAccuracyM(this)), !noFixNow && machine.displacementSeen && machine.state == MovementState.STOPPED)
                // A2-3: continuous GNSS while in a vehicle (setting), off otherwise.
                // F3-2: duty-cycled (relaxed when speed and heading are steady, closed after a still minute).
                // GW2: also while other precise positions show a drive and the GPS says nothing.
                if ((machine.state == MovementState.VEHICLE || rideWithoutGps) && SecureStore.loadVehicleContinuousGps(this)) {
                    ContinuousGnss.noteCycleFix(lastSpeed)
                    ContinuousGnss.ensure(
                        this, SecureStore.loadVehicleGpsIntervalMs(this), SecureStore.loadVehicleGpsMinDistanceM(this),
                        SecureStore.loadGnssDutyParams(this),
                    )
                } else {
                    ContinuousGnss.stop(this)
                }
                // Fixes the continuous request got since the last cycle: into the trace, so the
                // drive is dense (raw always; filtered when accurate enough).
                val drainedFixes = ContinuousGnss.drainBefore(loc.time)
                // MV3: a cycle that ran late is no recording gap when the fixes stored in between are dense (a ride with the continuous GNSS).
                SecureStore.peekGapReason(this)?.let { pending ->
                    if (pending in GapReason.SOFT && GapReason.coveredByFixes(drainedFixes.map { it.time } + loc.time, prevCycleTs, loc.time, SecureStore.loadDenseGapMs(this))) {
                        SecureStore.savePendingGapReason(this, null)
                        LogFile.log(TAG, "recording gap '$pending' dropped: ${drainedFixes.size} stored fixes cover the ${(loc.time - prevCycleTs) / 1000} s")
                    }
                }
                for (f in drainedFixes) {
                    val fixState = if (vehicleWalk != null) io.github.vipemee.hopmap.days.VehicleWalks.stateAt(vehicleWalk, f.time) else MovementState.VEHICLE // VE3
                    val g = LocationProvider.stampGeoJson(LocationProvider.buildGeoJson(f), SecureStore.loadLastIntervalMs(this), movement = fixState.label)
                    // F2: same acceptance rule as every other point (raw keeps it either way).
                    val v = PositionGate.check(this, g, MovementState.VEHICLE.label)
                    SecureStore.saveOwnTracePointRaw(this, PositionGate.markRaw(g, v), retention)
                    if (v == PositionAcceptance.Verdict.ACCEPT && f.accuracy < SecureStore.loadGoodAccuracyM(this)) OwnPosition.advance(this, g) // FB2
                    if (v.accepted && f.accuracy < SecureStore.loadGoodAccuracyM(this)) {
                        // F4-3: thinned in vehicle state; only final points reach the trace and the upload queue.
                        for (t in io.github.vipemee.hopmap.trace.TraceRecorder.offer(this, g, vehicle = fixState == MovementState.VEHICLE)) {
                            SecureStore.saveOwnTracePoint(this, t, retention)
                            if (io.github.vipemee.hopmap.sync.UploadPacer.enabled(this)) io.github.vipemee.hopmap.sync.UploadPacer.defer(this, t)
                        }
                    }
                }
                EvalLog.note(this, TAG, "service", prevState, machine, System.currentTimeMillis()) // F8
                if (machine.state != prevState) {
                    // B2-1: the evidence behind the change (no coordinates) goes to the log and to the event detail.
                    val detail = "${prevState.label}->${machine.state.label} | ${machine.lastDecision?.describe() ?: ""}"
                    LogFile.log(TAG, "movement state change: $detail")
                    SecureStore.logEvent(this, "movement_state", detail)
                    SecureStore.saveOwnTraceEvent(this, "movement_state", detail, retention)
                }
                geojson = LocationProvider.stampGeoJson(LocationProvider.buildGeoJson(loc), SecureStore.loadLastIntervalMs(this), movement = if (noFixNow) "unknown" else machine.state.label, steps = stepsDelta, gapMovement = MovementEvidence.gapClass(this, evidence), gapReason = if (noFixNow) null else SecureStore.peekGapReason(this))
                // Display policy: if the new fix is less accurate than the previous one and the
                // previous point is inside the new accuracy circle, the new point still goes to
                // the history but the previous position stays the displayed current one.
                // (The AGE of the previous point plays no role in this decision.)
                val previous = SecureStore.loadOwnLastPosition(this)
                // If the previous point is kept (reused), it is stamped with the replaced
                // (fresh) fix's datetime so the live display and the trace show it.
                // F2 + F8: the shared acceptance rule first. A rejected fix (coarse, non-GPS while
                // moving or just after GPS, stale repeat, duplicate, impossible jump) stays in the
                // RAW trace only: no displayed position, no filtered point, no upload, no queue.
                val verdict = PositionGate.check(this, geojson)
                accepted = verdict.accepted
                if (verdict.accepted && !noFixNow) SecureStore.clearGapReason(this) // CR-B14: the reason is consumed only by an accepted point
                val current = if (verdict == io.github.vipemee.hopmap.location.PositionAcceptance.Verdict.ACCEPT) {
                    PositionPolicy.displayedCurrent(this, previous, geojson, moving = PositionPolicy.movingForJump(detector?.moving ?: true, machine.state == MovementState.VEHICLE, lastSpeed, io.github.vipemee.hopmap.auth.MvSettings.flag(this, io.github.vipemee.hopmap.auth.MvSettings.STATIONARY_JUMP_VEHICLE), SecureStore.loadVehicleGate(this).bikeSpeedMps))
                } else {
                    previous ?: geojson
                }
                // RAW trace: every measurement, unfiltered (for investigation) — always the fresh fix.
                SecureStore.saveOwnTracePointRaw(this, PositionGate.markRaw(geojson, verdict), retention)
                // MV6: one short line per cycle in a ring that outlasts the text log (no coordinates)
                io.github.vipemee.hopmap.util.CycleRing.record(this, io.github.vipemee.hopmap.util.CycleRing.format(System.currentTimeMillis(), loc.provider, if (loc.hasAccuracy()) loc.accuracy else null, verdict.name, if (noFixNow) "unknown" else machine.state.label), SecureStore.loadCycleRingLines(this))
                if (verdict == io.github.vipemee.hopmap.location.PositionAcceptance.Verdict.ACCEPT) {
                    // LOCAL STORAGE IS ALWAYS WRITTEN (local-first): works with no account at all;
                    // Murena (when present) is only a backup of this local trace.
                    OwnPosition.set(this, current)
                    // FILTERED trace: only when the point becomes the displayed current position.
                    val vehicleNow = machine.state == MovementState.VEHICLE
                    if (io.github.vipemee.hopmap.trace.TraceRecorder.thinningActive(this, vehicleNow)) thinnedUpload = emptyList()
                    if (current != previous) {
                        // F4-3: thinned in vehicle state (the current position above stays current).
                        val finals = io.github.vipemee.hopmap.trace.TraceRecorder.offer(this, current, vehicleNow)
                        for (t in finals) SecureStore.saveOwnTracePoint(this, t, retention)
                        if (thinnedUpload != null) thinnedUpload = finals
                    }
                } else if (verdict.accepted) {
                    SecureStore.saveOwnTracePoint(this, geojson, retention) // older GPS fix: trace only, sorted by time on load
                }
                // D5 + MV3: a drive just ended: look for the parking at the first ACCEPTED walking point (or after a still stop), a few times.
                run {
                    val pp = SecureStore.loadParkingPending(this)
                    val d = io.github.vipemee.hopmap.days.ParkingTrigger.decide(
                        io.github.vipemee.hopmap.days.ParkingTrigger.State(pp[0], pp[1].toInt(), pp[2]), prevState.label, machine.state.label,
                        accepted, System.currentTimeMillis(), SecureStore.loadParkingParams(this),
                    )
                    var st = d.state
                    // DS5: the parked car left. A drive that never became "vehicle" still has an end to look for.
                    if (accepted && io.github.vipemee.hopmap.days.ParkingRecorder.onPosition(this, geojson) && machine.state != MovementState.VEHICLE && st.pendingSinceMs <= 0L)
                        st = io.github.vipemee.hopmap.days.ParkingTrigger.State(pendingSinceMs = System.currentTimeMillis())
                    if (d.run && io.github.vipemee.hopmap.days.ParkingRecorder.onWalking(this)) st = io.github.vipemee.hopmap.days.ParkingTrigger.recorded()
                    SecureStore.saveParkingPending(this, st.pendingSinceMs, st.runs.toLong(), st.lastRunMs)
                }
                // Revised ADR 15: EVERY position is first recorded in the account's PRIVATE folder
                // (HopMap/solo/) + the systematic local cache — this is the personal trace,
                // identical in solo mode and in group mode.
                // Shared group folder FIRST: the latest position is pushed there at every
                // cycle (i.e. at the user-defined frequency) so group members see it in
                // near real time. Only the latest position goes to the shared folder.
                if (!accepted) {
                    LogFile.log(TAG, "cycle OK (fix not accepted: kept in the raw trace only, nothing recorded or uploaded)")
                } else if (io.github.vipemee.hopmap.sync.UploadPacer.enabled(this) || (account != null && io.github.vipemee.hopmap.sync.NetBackoff.waiting(this))) {
                    // A1-12 fixed schedule: no network in the movement-paced cycle; the point
                    // waits for the next upload slot (run by the sync alarm).
                    val tu = thinnedUpload
                    if (tu != null) {
                        for (t in tu) io.github.vipemee.hopmap.sync.UploadPacer.defer(this, t)
                    } else {
                        io.github.vipemee.hopmap.sync.UploadPacer.defer(this, geojson)
                    }
                    LogFile.log(TAG, "cycle OK (recorded; uploaded at the next fixed slot)")
                } else {
                    val failure = GroupSync.roundAndPublish(this, current)
                    LogFile.log(TAG, if (failure == null) "groups OK" else "groups: ${LogFile.brief(failure)}")
                // Private folder (HopMap/solo/) + systematic local cache: the personal trace.
                // Local storage is always written (works with no account at all); Murena is
                // the backup when an account exists.
                if (account != null) {
                    if (solo == null) {
                        val base = WebDavClient().findAccountBase(account.server, DavCredentials.Account(account.login, account.appPassword))
                        solo = SoloSync.prepare(this, WebDavClient(), account, base, SecureStore.getOrCreateMemberId(this))
                    }
                    // Offline: the queue is flushed to the private folder first.
                    // Flushed raw points go to the history only: the displayed current
                    // position must NOT be overwritten by an unchecked point (PositionPolicy).
                    PositionOutbox.flushBatched(this, SecureStore.loadFixedUploadBatchMax(this)) { pts -> solo!!.publishSlot(this, pts, null) } // MV5: one batch, not one file per point
                    solo!!.publishPosition(this, geojson, currentGeojson = current)
                    solo!!.purgeRetention(SecureStore.loadUserRetentionDays(this))
                    io.github.vipemee.hopmap.pairing.Pairing.resealViewerIfDue(this, solo!!)
                } else {
                    LogFile.log(TAG, "cycle OK (solo, trace in the private folder)")
                }
                } // end of the movement-paced uploads
            } catch (e: Exception) {
                // Network unavailable: the position goes to the local queue, re-sent later.
                LogFile.log(TAG, "cycle error (position queued): ${e.message}")
                io.github.vipemee.hopmap.sync.NetBackoff.noteFailure(this, e)
                if (geojson == null) {
                    ride = NonGpsRide.State() // GW2: no fix, no series
                    rideWithoutGps = false
                    val why = io.github.vipemee.hopmap.sync.CycleNotes.reasonOf(e)
                    io.github.vipemee.hopmap.sync.CycleNotes.skipped(this, why) // F5-2
                    io.github.vipemee.hopmap.util.CycleRing.record(this, io.github.vipemee.hopmap.util.CycleRing.format(System.currentTimeMillis(), null, null, why, machine.state.label), SecureStore.loadCycleRingLines(this)) // MV6
                    SecureStore.saveLastCheck(this, System.currentTimeMillis(), io.github.vipemee.hopmap.sync.CheckSource.NONE) // ST2: a check that got no fix
                    if (why == GapReason.NO_FIX) noFixNow = noteFixOutcome(false).inNoFix // MV4: no fix at all counts as an unusable cycle
                    NextCycle.note(this, true, false) // F7: no fix at all: one retry soon
                }
                // No second getFreshLocation here (it cost another 15 s of GPS): if the fix
                // itself failed there is nothing to queue, the next cycle retries.
                if (geojson != null && accepted) {
                    PositionOutbox.enqueue(this, geojson)
                } else {
                    LogFile.log(TAG, "nothing to queue (no accepted position this cycle)")
                }
            }
            // Re-arm the wake-up alarm at every cycle: even if it was lost (Doze, kill),
            // the foreground loop keeps the daemon alive while the app process lives.
            // The alarm interval follows the same movement state as this loop.
            io.github.vipemee.hopmap.sync.StatusPublisher.answerIfWatched(this) // F6: the watch answer, then re-arm
            val normalInterval = io.github.vipemee.hopmap.sync.WatchMode.capInterval(this, AdaptiveInterval.next(this, machine.state, SecureStore.loadIntervalTargets(this)).let { NoGpsFix.interval(it, noFixNow, SecureStore.loadNoFixIntervalMs(this), rideWithoutGps, io.github.vipemee.hopmap.auth.MvSettings.ms(this, io.github.vipemee.hopmap.auth.MvSettings.NONGPS_RIDE_INTERVAL_S)) })
            // BF2: a motion-triggered cycle (or its retry) with no acceptable fix is retried soon, up to a cap, instead of sleeping the stopped interval.
            val retryDecision = MotionRetryPolicy.decide(thisWokenMoved, thisRetry, accepted, retriesDone, SecureStore.loadMotionRetryMax(this), SecureStore.loadMotionRetryDelayMs(this), normalInterval)
            retryPending = retryDecision.retry
            retriesDone = retryDecision.retriesDone
            // OF-A5: the trigger came before the ride: look again soon a few times instead of one whole stopped interval later.
            val m = io.github.vipemee.hopmap.auth.MvSettings
            val follow = MotionFollowUp.decide(thisWoken || thisRetry, thisFollowUp, machine.state, followUpsDone, m.get(this, m.FOLLOW_MAX).toInt(), m.ms(this, m.FOLLOW_S), normalInterval)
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
            LogFile.log(TAG, "next cycle in ${interval / 1000} s (state=${machine.state.label})")
            io.github.vipemee.hopmap.sync.CycleNotes.noteQuiet(this, machine.state)
            cycles.cycleEnds()
            motionWatcher?.setStopped(MovementState.fromLabel(SecureStore.loadMovementClass(this)) == MovementState.STOPPED) // AT2: armed only while stopped (the stored state: a failed cycle has no machine)
            motionWatcher?.releaseWake()
            // Sleep until the next cycle OR until the significant-motion trigger fires:
            // when movement starts, the next point is taken immediately instead of waiting
            // for the full (possibly "stopped") interval.
            // F5-3: this wait is a coroutine timeout on the UPTIME clock, which stops while the CPU is
            // in deep sleep, so it can last far longer than asked. The sync alarm (wall clock, wakes
            // the phone) now runs the cycle when this loop is overdue and stores the next due time:
            // after each wait the loop re-reads that time and waits for the rest instead of cycling again.
            var trigger: MotionWakeGate.Source? = null // waits in slices against the STORED due time (the alarm or a watch lease may change it)
            while (trigger == null && coroutineContext.isActive) {
                val remaining = SecureStore.loadNextFixDueTs(this) - System.currentTimeMillis()
                if (remaining <= 1_000L) break
                val slice = minOf(remaining, SecureStore.loadServiceSliceMs(this))
                trigger = waitForWake(slice)
            }
            if (trigger != null) {
                wokenBy = trigger
                motionWatcher?.holdWake()
                // The event keeps its name (the desktop viewer knows it); the detail says which sensor woke the app.
                val detail = "state=${machine.state.label} sensor=${trigger.id}"
                SecureStore.logEvent(this, "significant_motion", detail)
                SecureStore.saveOwnTraceEvent(this, "significant_motion", detail, SecureStore.loadUserRetentionDays(this))
                // Debounce: the one-shot sensor can fire repeatedly; a trigger right after a
                // cycle must not start another full GPS+network cycle immediately.
                val minMotion = SecureStore.loadMotionCycleMinIntervalMs(this)
                val elapsed = System.currentTimeMillis() - cycleStartTs
                // B3-1: a plain wait (it used to wait for the NEXT trigger, which ended the wait at once in a storm).
                if (elapsed < minMotion) {
                    kotlinx.coroutines.delay(minMotion - elapsed)
                }
            }
        }
    }

    /** Waits [ms], or less when a wake-up sensor fires (returned) or the sync alarm wakes the loop (null: the caller looks at the due time again). */
    private suspend fun waitForWake(ms: Long): MotionWakeGate.Source? = kotlinx.coroutines.withTimeoutOrNull(ms) {
        val motion = motionWatcher?.triggers
        kotlinx.coroutines.selects.select<MotionWakeGate.Source?> {
            if (motion != null) motion.onReceive { it }
            cycles.wake.onReceive { null }
        }
    }

    private var ride = NonGpsRide.State()
    private var rideWithoutGps = false

    /** GW2: precise non-GPS fixes in a row that look like a drive: a reason to look harder for the GPS, never a position. */
    private fun noteNonGpsRide(loc: android.location.Location, usableGps: Boolean, old: Boolean) {
        val m = io.github.vipemee.hopmap.auth.MvSettings
        val p = NonGpsRide.Params(m.get(this, m.NONGPS_RIDE_LEGS).toInt(), SecureStore.loadGoodAccuracyM(this), SecureStore.loadVehicleSpeedMps(this), SecureStore.loadMaxSpeedMps(this), m.ms(this, m.NONGPS_RIDE_GAP_S))
        val nonGps = !usableGps && !old && loc.provider != android.location.LocationManager.GPS_PROVIDER && loc.hasAccuracy() && loc.hasSpeed()
        ride = NonGpsRide.advance(ride, if (nonGps) NonGpsRide.Fix(loc.latitude, loc.longitude, loc.time, loc.accuracy, loc.speed) else null, p)
        val now = ride.active(p)
        if (now != rideWithoutGps) LogFile.log(TAG, if (now) "no GPS fix, but other precise positions agree on a drive (${ride.legs} legs): continuous GPS, close checks" else "drive without GPS: over (${if (usableGps) "GPS fix" else "the positions no longer agree"})")
        rideWithoutGps = now
    }

    /** MV4: feeds the no-GPS tracker with this cycle's outcome, persists it, writes the events, and stamps the recovery gap reason. */
    private fun noteFixOutcome(usable: Boolean, minCycles: Int = SecureStore.loadNoFixCycles(this)): NoGpsFix.Step {
        val prev = SecureStore.loadNoFix(this)
        val step = NoGpsFix.advance(NoGpsFix.State(prev[0].toInt(), prev[1]), usable, System.currentTimeMillis(), minCycles)
        SecureStore.saveNoFix(this, step.state.streak, step.state.sinceMs)
        val retention = SecureStore.loadUserRetentionDays(this)
        if (step.becameActive) {
            val d = "cycles=${step.state.streak} since=${step.state.sinceMs / 1000}"
            LogFile.log(TAG, "no GPS signal: $d (only coarse or non-GPS fixes), movement state unknown, cycles every ${SecureStore.loadNoFixIntervalMs(this) / 1000} s")
            SecureStore.logEvent(this, "no_gps_fix", d)
            SecureStore.saveOwnTraceEvent(this, "no_gps_fix", d, retention)
        }
        if (step.recovered) {
            LogFile.log(TAG, "GPS signal back after ${prev[0]} unusable cycles")
            SecureStore.logEvent(this, "gps_back", "cycles=${prev[0]}")
            SecureStore.saveOwnTraceEvent(this, "gps_back", "cycles=${prev[0]}", retention)
            SecureStore.savePendingGapReason(this, GapReason.NO_GPS_FIX) // stamped on the first point after the hole
        }
        return step
    }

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
