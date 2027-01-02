package io.github.vipemee.hopmap.location

import android.content.Context
import android.location.Location
import io.github.vipemee.hopmap.auth.MvSettings
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.days.ParkingRecorder
import io.github.vipemee.hopmap.days.ParkingTrigger
import io.github.vipemee.hopmap.days.VehicleWalks
import io.github.vipemee.hopmap.sync.CheckSource
import io.github.vipemee.hopmap.sync.CycleNotes
import io.github.vipemee.hopmap.sync.UploadPacer
import io.github.vipemee.hopmap.sync.WatchMode
import io.github.vipemee.hopmap.trace.TraceRecorder
import io.github.vipemee.hopmap.util.CycleRing
import io.github.vipemee.hopmap.util.LogFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** OC2: everything that differs between the callers of [RecordingCycle.record]. Whatever is not here is the same for all. */
class CycleCaller(
    /** "service" or "daemon": who writes the log line of the movement. */
    val who: String,
    val tag: String,
    /** The accelerometer: a sensor that is always on in the service, one look ([SampledMotion]) in the alarm. */
    val moving: () -> Boolean,
    /**
     * May this caller keep the GPS on after its cycle? Only while the recording service runs. Without a foreground service Android gives a
     * background app a few positions per hour, and nothing would be left to close the request: the alarm takes extra fixes and comes back sooner.
     */
    val continuousGps: Boolean,
    /** May the cycle take extra positions to settle what it saw (MV1, DS1)? */
    val extraFixes: Boolean = true,
    /** BF2: wait longer for the GPS (a retry after a movement). */
    val longWait: Boolean = false,
    /** GW4: the long wait never lasts more than this (the alarm keeps the CPU awake for a limited time). */
    val longWaitMaxMs: Long = Long.MAX_VALUE,
    /** The next check after a cycle without any position: as for a walk (the service), else as the stored movement says (the alarm). */
    val noPositionIsWalk: Boolean = false,
    /** Why this cycle runs, for the reason of a gap (F5-2). */
    val trigger: GapReason.Trigger = GapReason.Trigger.SERVICE_LOOP,
    val alarmLateMs: Long = 0L,
)

/** What a cycle found and stored. */
class CycleResult(
    val state: MovementState,
    /** The measured position; null = none in this cycle. */
    val geojson: String? = null,
    /** The position to show and to share (an earlier one may be kept). */
    val current: String? = null,
    val accepted: Boolean = false,
    /** MV4: no GPS signal for several checks, the movement is unknown. */
    val noFix: Boolean = false,
    /** GW2 */
    val rideWithoutGps: Boolean = false,
    /** F4-3: in a vehicle the points to upload are these, not the measured one; null = no thinning. */
    val thinned: List<String>? = null,
    val error: Exception? = null,
) {
    /** What waits for an upload after this cycle. */
    val toUpload: List<String> get() = if (!accepted || geojson == null) emptyList() else thinned ?: listOf(geojson)
}

/** A position after the acceptance rule: what was decided, and stored. */
class StoredFix(val measured: String, val verdict: PositionAcceptance.Verdict, val previous: String?, val current: String, val thinned: List<String>?) {
    val accepted: Boolean get() = verdict.accepted
}

/**
 * OC2: ONE recording cycle: measure, judge the movement, judge the position, store. The recording service and the sync alarm both run it (they
 * used to have a copy each, and the copies disagreed); the refresh of the map uses its last part, [store]. The decisions are in [CycleRules].
 * Uploads and the time of the next cycle are not here: see [io.github.vipemee.hopmap.sync.CycleUpload] and [plannedMs].
 */
object RecordingCycle {
    private const val TAG = "RecordingCycle"

    /** GW2: in memory only; the checks of a drive follow each other within minutes. */
    private var ride = NonGpsRide.State()
    private var rideWithoutGps = false

    /** A new recording service: nothing is left of an earlier series. */
    fun forget(context: Context) {
        ride = NonGpsRide.State()
        rideWithoutGps = false
        SecureStore.saveNonGpsRide(context, null)
    }

    /**
     * GW4: the alarm records alone and its last check saw signs of a drive without GPS: the next one comes soon, by an exact alarm also while
     * "stopped", and waits longer for the GPS. Not for ever: signs older than the gap of the series count no more.
     */
    fun closeChecks(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean {
        val k = NonGpsRide.fromJson(SecureStore.loadNonGpsRide(context)) ?: return false
        return k.close && nowMs - (k.state.last?.timeMs ?: 0L) in 0L..MvSettings.ms(context, MvSettings.NONGPS_RIDE_GAP_S)
    }

    /** A coarse position received while a better one is awaited: raw trace only, flagged. */
    fun storeProvisional(context: Context, loc: Location) {
        try {
            SecureStore.saveOwnTracePointRaw(
                context,
                LocationProvider.stampGeoJson(LocationProvider.buildGeoJson(loc), SecureStore.loadLastIntervalMs(context), provisional = true, movement = SecureStore.loadMovementClass(context)),
                SecureStore.loadUserRetentionDays(context),
            )
        } catch (e: Exception) {
            LogFile.log(TAG, "raw provisional point: ${LogFile.brief(e)}")
        }
    }

    /** OC3: one cycle at a time, whoever runs it. */
    val lock = CycleLock()

    /**
     * Runs a whole cycle alone and stores when the next check is due. Null = not run: another cycle held the lock for more than [waitMs], or it
     * did what was wanted while this one waited ([stillWanted] is asked only then).
     */
    suspend fun run(context: Context, caller: CycleCaller, waitMs: Long, stillWanted: () -> Boolean): CycleResult? {
        var done: CycleResult? = null
        lock.alone(waitMs) { waited ->
            if (waited && !stillWanted()) return@alone
            done = record(context, caller).also {
                // Stored before the lock is free: whoever comes next sees that nothing is due. The caller plans again after its uploads.
                SecureStore.saveNextFixDueTs(context, System.currentTimeMillis() + plannedMs(context, it))
            }
        }
        return done
    }

    /** Never throws, except when it is cancelled; without any position the result says so. */
    private suspend fun record(context: Context, caller: CycleCaller): CycleResult {
        val startMs = System.currentTimeMillis()
        // F5-2: the gap is measured against the PREVIOUS cycle, so before its time is overwritten.
        CycleNotes.beginCycle(context, startMs, caller.trigger, caller.alarmLateMs)
        val prevCycleMs = SecureStore.loadLastCycleTs(context) // MV1: for the steps per second of this cycle
        SecureStore.saveLastCycleTs(context, startMs)
        val loc = try {
            LocationProvider.getFreshLocation(context, longWait = caller.longWait, longWaitMaxMs = caller.longWaitMaxMs) { storeProvisional(context, it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return noPosition(context, caller, e)
        }
        return try {
            Run(context, caller, loc, prevCycleMs).go()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LogFile.log(TAG, "cycle not started: ${LogFile.brief(e)}")
            CycleResult(MovementState.WALKING, error = e)
        }
    }

    /** No position at all in this cycle. */
    private fun noPosition(context: Context, caller: CycleCaller, e: Exception): CycleResult {
        LogFile.log(TAG, "no position in this cycle: ${LogFile.brief(e)}")
        forget(context) // GW2: no fix, no series
        val state = if (caller.noPositionIsWalk) MovementState.WALKING else MovementState.fromLabel(SecureStore.loadMovementClass(context))
        val why = CycleNotes.reasonOf(e)
        CycleNotes.skipped(context, why) // F5-2
        CycleRing.record(context, CycleRing.format(System.currentTimeMillis(), null, null, why, state.label), SecureStore.loadCycleRingLines(context)) // MV6
        SecureStore.saveLastCheck(context, System.currentTimeMillis(), CheckSource.NONE) // ST2: a check that got no fix
        val noFix = why == GapReason.NO_FIX && noteFixOutcome(context, false, SecureStore.loadNoFixCycles(context)).inNoFix // MV4
        NextCycle.note(context, true, false) // F7: no fix at all: one retry soon
        lock.noteStored(false)
        return CycleResult(state, noFix = noFix, error = e)
    }

    /** One cycle that has its first position. */
    private class Run(val context: Context, val caller: CycleCaller, val loc: Location, val prevCycleMs: Long) {
        val s = CycleSettings.load(context)
        val retention = SecureStore.loadUserRetentionDays(context)
        val goodAccM = SecureStore.loadGoodAccuracyM(context)
        val machine = SecureStore.restoreMovementMachine(context)
        val before = machine.state
        val stillFixes = ArrayList<StillSince.Fix?>()
        val streamAllowed = caller.continuousGps && SecureStore.loadVehicleContinuousGps(context)

        var noFix = false
        var closer = false
        var measured: String? = null
        var stored: StoredFix? = null

        suspend fun go(): CycleResult = try {
            val old = FixAge.noteCheck(context, loc) // ST2 + R3: a real check, what it got, and when that was measured
            val fix = loc.seen(old)
            stillFixes += StillSince.fixOf(context, loc) // R2: read now, while the age of the fix is known
            val steps = StepCounter.sample(context)
            judgeMovement(fix, steps)
            storeStream()
            noteChange()
            storeFix(fix, steps)
            parking()
            result(null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LogFile.log(TAG, "cycle error: ${LogFile.brief(e)}")
            result(e)
        }

        fun result(e: Exception?) = CycleResult(
            machine.state, measured, stored?.current, stored?.accepted == true, noFix, rideWithoutGps || closer, stored?.thinned, e,
        )

        fun streamed(): SeenFix? = ContinuousGnss.latestGpsSpeed(s.speedMaxAgeMs)?.seen(false)

        fun evaluate(fix: SeenFix, steps: StepCounter.Sample, sinceMs: Long, geo: String, probation: Boolean, from: String?) {
            val d = MovementEvidence.displacement(context, geo) // MV1: before observe advances anything
            val evidence = MovementEvidence.observe(context, geo)
            if (!probation) firstEvidence = evidence
            CycleRules.evaluate(
                machine, s, fix, streamed(), caller.moving(), steps, sinceMs, evidence, d, if (from == null) d else MovementEvidence.between(from, geo),
                probation, LocationProvider.satsUsedRecent(), System.currentTimeMillis(),
            )
        }

        var firstEvidence = ImpliedSpeed.Evidence()

        suspend fun judgeMovement(fix: SeenFix, steps: StepCounter.Sample) {
            val geo = LocationProvider.buildGeoJson(loc)
            val verdict = try { PositionGate.check(context, geo, SecureStore.loadMovementClass(context), commit = false) } catch (e: Exception) { null }
            val still = !caller.moving() // MV8: the accelerometer reports stillness, after its own delay
            // MV4: after a few checks without a usable fix the phone says "no GPS" instead of guessing: the state machine is not fed.
            noFix = noteFixOutcome(context, CycleRules.usable(fix, verdict), CycleRules.noFixCycles(s, machine.state, still)).inNoFix
            noteNonGpsRide(CycleRules.rideFix(fix, loc.latitude, loc.longitude), fix.gps)
            val judged = CycleRules.judged(noFix, machine.state, verdict)
            if (judged) evaluate(fix, steps, CycleRules.stepsSince(prevCycleMs, System.currentTimeMillis()), geo, false, null)
            extraFixes(geo)
            if (noFix && judged && machine.state != before) { // the phone left: quick checks again, the count of checks without GPS begins anew
                noFix = false
                SecureStore.saveNoFix(context, 0, 0L)
                SecureStore.savePendingGapReason(context, GapReason.NO_GPS_FIX)
            }
            if (CycleRules.stillStop(machine.state, still, fix, verdict, streamed(), s)) {
                LogFile.log(caller.tag, "still phone, no good GPS fix: vehicle -> stopped (no movement for the still delay)")
                machine.forceStopped(System.currentTimeMillis())
            }
            // VE3: before the parking and the days look at the trace
            walk = if (before == MovementState.VEHICLE) machine.vehicleWalk else null
            walk?.let { SecureStore.addVehicleWalk(context, it, retention) }
            SecureStore.saveMovementAux(context, machine)
            SecureStore.saveMovementClass(context, machine.state.label, machine.candidate?.label, machine.candidateSinceMs, stillFixes.filterNotNull())
            SecureStore.saveLastVehicleSpeedAtMs(context, machine.lastVehicleSpeedAtMs)
            // F6/F7: what the next planning needs (a displacement seen while stopped, a coarse-only cycle).
            NextCycle.note(context, CycleRules.coarse(fix, s), judged && machine.displacementSeen && machine.state == MovementState.STOPPED)
            // A2-3: continuous GPS in a vehicle, and (GW2) while other precise positions show a drive and the GPS says nothing.
            if (CycleRules.continuousGps(machine.state, rideWithoutGps, streamAllowed)) {
                ContinuousGnss.noteCycleFix(if (fix.old) null else fix.speedMps)
                openStream()
            } else ContinuousGnss.stop(context)
            FreeGps.follow(context, machine.state, caller.continuousGps) // M2
        }

        var walk: VehicleWalk? = null

        fun openStream() = ContinuousGnss.ensure(context, SecureStore.loadVehicleGpsIntervalMs(context), SecureStore.loadVehicleGpsMinDistanceM(context), SecureStore.loadGnssDutyParams(context))

        /** MV1 + DS1: one credible reading asks for one more position a few seconds later; it settles the matter at once if it agrees. */
        suspend fun extraFixes(firstGeo: String) {
            var taken = 0
            var lastTime = loc.time
            var lastGeo = firstGeo
            while (CycleRules.extraFix(machine, s, taken, caller.extraFixes)) {
                taken++
                try {
                    // F7: the extra fix, and those after it, come from a stream, not from a cold start.
                    if (streamAllowed && MvSettings.flag(context, MvSettings.GNSS_AT_PROBATION) && CycleRules.streamForExtraFix(machine)) openStream()
                    delay(s.gate.probationDelayMs)
                    val extra = LocationProvider.getFreshLocation(context)
                    if (extra.time <= lastTime) return
                    lastTime = extra.time
                    val geo = LocationProvider.buildGeoJson(extra)
                    val steps = StepCounter.sample(context)
                    val now = System.currentTimeMillis()
                    val old = FixAge.noteCheck(context, extra)
                    stillFixes += StillSince.fixOf(context, extra)
                    evaluate(extra.seen(old), steps, now - s.gate.probationDelayMs, geo, true, lastGeo)
                    lastGeo = geo
                    LogFile.log(caller.tag, "probation (${machine.lastDecision?.probation ?: "-"}): extra fix ${(extra.time - loc.time) / 1000} s later, result ${machine.lastDecision?.describe()}")
                    // The extra fix is a normal point of the trace (raw always, filtered when accepted).
                    storeBetween(extra, machine.state, null)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    LogFile.log(caller.tag, "vehicle probation: no extra fix (${LogFile.brief(e)})")
                    return
                }
            }
        }

        /** A position that is not the one of the cycle itself: raw always, in the trace when it is good. [judgedAs]: the state the acceptance rule sees. */
        fun storeBetween(l: Location, state: MovementState, judgedAs: String?) {
            val geo = LocationProvider.stampGeoJson(LocationProvider.buildGeoJson(l), SecureStore.loadLastIntervalMs(context), movement = state.label)
            val v = if (judgedAs == null) PositionGate.check(context, geo) else PositionGate.check(context, geo, judgedAs)
            SecureStore.saveOwnTracePointRaw(context, PositionGate.markRaw(geo, v), retention)
            if (!l.hasAccuracy() || l.accuracy >= goodAccM) return
            if (v == PositionAcceptance.Verdict.ACCEPT) OwnPosition.advance(context, geo) // FB2
            // F4-3: thinned in a vehicle; only final points reach the trace and the upload queue.
            if (v.accepted) for (t in TraceRecorder.offer(context, geo, vehicle = state == MovementState.VEHICLE)) {
                SecureStore.saveOwnTracePoint(context, t, retention)
                if (UploadPacer.enabled(context)) UploadPacer.defer(context, t)
            }
        }

        /** What the continuous GPS measured since the last cycle goes into the trace: a drive is dense. */
        fun storeStream() {
            val own = ContinuousGnss.drainBefore(loc.time)
            // M2: between two checks, from the GPS of another app: the same rules, the state of the phone at that time.
            val free = FreeGps.drainBefore(loc.time)
            val fixes = (own + free).sortedBy { it.time }
            val freeState = if (machine.state == MovementState.STOPPED) before else machine.state
            // MV3: a cycle that ran late is no recording gap when the fixes stored in between are dense.
            SecureStore.peekGapReason(context)?.let { pending ->
                if (pending in GapReason.SOFT && GapReason.coveredByFixes(fixes.map { it.time } + loc.time, prevCycleMs, loc.time, SecureStore.loadDenseGapMs(context))) {
                    SecureStore.savePendingGapReason(context, null)
                    LogFile.log(caller.tag, "recording gap '$pending' dropped: ${fixes.size} stored fixes cover the ${(loc.time - prevCycleMs) / 1000} s")
                }
            }
            for (f in fixes) {
                val state = if (f in free) freeState else MovementState.VEHICLE
                storeBetween(f, walk?.let { VehicleWalks.stateAt(it, f.time) } ?: state, state.label) // VE3
            }
        }

        fun noteChange() {
            EvalLog.note(context, caller.tag, caller.who, before, machine, System.currentTimeMillis()) // F8
            if (machine.state == before) return
            // B2-1: the evidence behind the change (no coordinates) goes to the log and to the event detail.
            val detail = "${before.label}->${machine.state.label} | ${machine.lastDecision?.describe() ?: ""}"
            LogFile.log(caller.tag, "movement state change: $detail")
            SecureStore.logEvent(context, "movement_state", detail)
            SecureStore.saveOwnTraceEvent(context, "movement_state", detail, retention)
        }

        fun storeFix(fix: SeenFix, steps: StepCounter.Sample) {
            val label = if (noFix) "unknown" else machine.state.label
            val geo = LocationProvider.stampGeoJson(
                LocationProvider.buildGeoJson(loc), SecureStore.loadLastIntervalMs(context), movement = label, steps = steps.delta,
                gapMovement = MovementEvidence.gapClass(context, firstEvidence), gapReason = if (noFix) null else SecureStore.peekGapReason(context),
            )
            measured = geo
            val jumpMoving = PositionPolicy.movingForJump(caller.moving(), machine.state == MovementState.VEHICLE, if (fix.old) null else fix.speedMps, s.jumpRejectedInVehicle, s.gate.bikeSpeedMps)
            val done = store(context, geo, vehicle = machine.state == MovementState.VEHICLE, jumpMoving = jumpMoving, keepGapReason = noFix)
            stored = done
            lock.noteStored(done.accepted)
            // MV6: one short line per cycle in a ring that outlasts the text log (no coordinates)
            CycleRing.record(context, CycleRing.format(System.currentTimeMillis(), loc.provider, fix.accuracyM, done.verdict.name, label), SecureStore.loadCycleRingLines(context))
        }

        /** D5 + MV3: a drive just ended: look for the parking at the first ACCEPTED walking point (or after a still stop), a few times. */
        fun parking() {
            val geo = measured ?: return
            val accepted = stored?.accepted == true
            val p = SecureStore.loadParkingPending(context)
            val d = ParkingTrigger.decide(
                ParkingTrigger.State(p[0], p[1].toInt(), p[2]), before.label, machine.state.label, accepted, System.currentTimeMillis(), SecureStore.loadParkingParams(context),
            )
            var next = d.state
            // DS5: the parked car left. A drive that never became "vehicle" still has an end to look for.
            if (accepted && ParkingRecorder.onPosition(context, geo) && machine.state != MovementState.VEHICLE && next.pendingSinceMs <= 0L)
                next = ParkingTrigger.State(pendingSinceMs = System.currentTimeMillis())
            if (d.run && ParkingRecorder.onWalking(context)) next = ParkingTrigger.recorded()
            SecureStore.saveParkingPending(context, next.pendingSinceMs, next.runs.toLong(), next.lastRunMs)
        }
    }

    /**
     * Judges a stamped position by the shared acceptance rule and stores it: raw always (with the reason of a refusal); a refused one is neither
     * shown, nor in the trace, nor sent. The shown position may stay the previous, more precise one ([PositionPolicy]).
     * [thin]: a refresh asked for by the owner is a point of its own, never thinned out.
     */
    fun store(context: Context, geojson: String, vehicle: Boolean, jumpMoving: Boolean, keepGapReason: Boolean = false, thin: Boolean = true): StoredFix {
        val retention = SecureStore.loadUserRetentionDays(context)
        val previous = SecureStore.loadOwnLastPosition(context)
        val verdict = PositionGate.check(context, geojson)
        if (verdict.accepted && !keepGapReason) SecureStore.clearGapReason(context) // CR-B14: only an accepted point uses the reason up
        val shown = verdict == PositionAcceptance.Verdict.ACCEPT
        val current = if (shown) PositionPolicy.displayedCurrent(context, previous, geojson, moving = jumpMoving) else previous ?: geojson
        SecureStore.saveOwnTracePointRaw(context, PositionGate.markRaw(geojson, verdict), retention)
        var thinned: List<String>? = null
        if (shown) {
            // Local first: this works without any account; the server only holds a copy.
            OwnPosition.set(context, current)
            if (thin && TraceRecorder.thinningActive(context, vehicle)) thinned = emptyList()
            if (current != previous) {
                val finals = if (thin) TraceRecorder.offer(context, current, vehicle) else listOf(current)
                for (t in finals) SecureStore.saveOwnTracePoint(context, t, retention)
                if (thinned != null) thinned = finals
            }
        } else if (verdict.accepted) {
            SecureStore.saveOwnTracePoint(context, geojson, retention) // an older GPS fix: trace only, sorted by time on load
        }
        return StoredFix(geojson, verdict, previous, current, thinned)
    }

    /** The delay until the next check, for every caller: the movement, no GPS signal, a drive without GPS, someone watching. */
    fun plannedMs(context: Context, r: CycleResult): Long {
        return CyclePlanner.plan(planFacts(context, r.state, r.noFix, r.rideWithoutGps)).delayMs
    }

    /** OC7: what [CyclePlanner] needs to know, read from the phone. */
    fun planFacts(context: Context, state: MovementState, noFix: Boolean = false, rideWithoutGps: Boolean = false): CyclePlanner.Facts {
        val now = System.currentTimeMillis()
        return CyclePlanner.Facts(
            state, SecureStore.loadMovementCandidate(context)?.let { MovementState.fromLabel(it) }, SecureStore.loadIntervalTargets(context),
            SecureStore.loadDisplacementSeen(context), MvSettings.ms(context, MvSettings.NEXT_AFTER_DISP_S),
            SecureStore.loadCoarseRetry(context), MvSettings.ms(context, MvSettings.RETRY_MIN_S), MvSettings.ms(context, MvSettings.RETRY_MAX_S),
            java.util.concurrent.ThreadLocalRandom.current().nextDouble(), SecureStore.loadAfterTrip(context), AfterTripWatch.params(context), now,
            noFix, SecureStore.loadNoFixIntervalMs(context), rideWithoutGps, MvSettings.ms(context, MvSettings.NONGPS_RIDE_INTERVAL_S),
            if (WatchMode.active(context, now)) SecureStore.loadWatchFixIntervalMs(context) else null,
        )
    }

    /** GW2: precise non-GPS fixes in a row that look like a drive: a reason to look harder for the GPS, never a position. */
    private fun Run.noteNonGpsRide(fix: NonGpsRide.Fix?, gps: Boolean) {
        val alone = !caller.continuousGps // GW4: the alarm, without the recording service
        val before = if (alone && ride.last == null) NonGpsRide.fromJson(SecureStore.loadNonGpsRide(context))?.state ?: ride else ride
        ride = NonGpsRide.advance(before, fix, s.ride)
        closer = alone && NonGpsRide.closer(before, ride, s.ride)
        if (alone) SecureStore.saveNonGpsRide(context, NonGpsRide.toJson(NonGpsRide.Kept(ride, closer)))
        val now = ride.active(s.ride)
        if (now != rideWithoutGps) LogFile.log(caller.tag, if (now) "no GPS fix, but other precise positions agree on a drive (${ride.legs} legs): closer checks" else "drive without GPS: over (${if (gps) "GPS fix" else "the positions no longer agree"})")
        rideWithoutGps = now
    }

    /** MV4: feeds the no-GPS tracker with this cycle's outcome, persists it, writes the events, and stamps the recovery gap reason. */
    private fun noteFixOutcome(context: Context, usable: Boolean, minCycles: Int): NoGpsFix.Step {
        val prev = SecureStore.loadNoFix(context)
        val step = NoGpsFix.advance(NoGpsFix.State(prev[0].toInt(), prev[1]), usable, System.currentTimeMillis(), minCycles)
        SecureStore.saveNoFix(context, step.state.streak, step.state.sinceMs)
        val retention = SecureStore.loadUserRetentionDays(context)
        if (step.becameActive) {
            val d = "cycles=${step.state.streak} since=${step.state.sinceMs / 1000}"
            LogFile.log(TAG, "no GPS signal: $d (only coarse or non-GPS fixes), movement state unknown, cycles every ${SecureStore.loadNoFixIntervalMs(context) / 1000} s")
            SecureStore.logEvent(context, "no_gps_fix", d)
            SecureStore.saveOwnTraceEvent(context, "no_gps_fix", d, retention)
        }
        if (step.recovered) {
            LogFile.log(TAG, "GPS signal back after ${prev[0]} unusable cycles")
            SecureStore.logEvent(context, "gps_back", "cycles=${prev[0]}")
            SecureStore.saveOwnTraceEvent(context, "gps_back", "cycles=${prev[0]}", retention)
            SecureStore.savePendingGapReason(context, GapReason.NO_GPS_FIX) // stamped on the first point after the hole
        }
        return step
    }

    private fun Location.seen(old: Boolean) = SeenFix(provider, if (hasAccuracy()) accuracy else null, if (hasSpeed()) speed else null, time, old)
}
