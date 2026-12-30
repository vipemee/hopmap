package io.github.vipemee.hopmap.location

/**
 * Movement state machine (ADR 10, revised): three coarse states — STOPPED, WALKING, VEHICLE —
 * driving the adaptive sampling interval. The state is PERSISTED (SecureStore) so the foreground
 * loop and the daemon (app closed) share the same classification.
 *
 * Asymmetric hysteresis (the traffic-jam case):
 * - UPGRADE (stopped→walking→vehicle) is FAST: the candidate state must hold for
 *   [upgradeConfirmMs] (short burst of fixes, user setting).
 * - DOWNGRADE (vehicle→walking→stopped) is SLOW: the lower candidate must hold for
 *   [downgradeAfterMs] (user setting), so a red light or a 30 s crawl in a jam does not
 *   reclassify the device.
 * - VE1, the exception: walking STEPS with a walking GPS speed end "vehicle" at once (nobody walks 30 steps in a car at
 *   a red light). The first steps are remembered ([VehicleWalk]), so the walk can be dated from them.
 *
 * Evidence per evaluation: last GPS speed + accelerometer "moving" flag. A speed older than
 * [speedMaxAgeMs] (user setting) is ignored (network fixes carry no speed: the last speed must
 * not pin a stale class). When a FRESH speed is available it is authoritative about ground
 * motion: below the walking threshold the candidate is STOPPED even if the accelerometer
 * reports micro-vibrations (a phone held in a still hand reads speed=0 but "moving").
 * The accelerometer is only used when no fresh speed exists.
 *
 * All thresholds are user settings passed by the caller (AGENTS.md rule: never hardcoded).
 */
enum class MovementState(val label: String) {
    STOPPED("stopped"),
    WALKING("walking"),
    VEHICLE("vehicle");

    companion object {
        fun fromLabel(label: String?): MovementState = when (label) {
            STOPPED.label -> STOPPED
            VEHICLE.label -> VEHICLE
            else -> WALKING
        }
    }
}

/**
 * B2-2 / B2-3: how much a vehicle-speed reading must prove before it counts. Every value is a SETTING (Advanced, Reset).
 * `null` (the default of [MovementStateMachine.evaluate]) keeps the older rule where any fresh speed reading counts.
 */
class VehicleGate(
    /** A speed reading counts as vehicle evidence only from a fix at least this accurate (m). */
    val maxAccM: Float = 30f,
    /** Only a real GPS fix gives vehicle evidence: never a fused or network fix (their speed is often a spike). */
    val gpsOnly: Boolean = true,
    /** Qualifying readings needed in a row (1 = no confirmation) unless the speed between good fixes agrees. */
    val confirmFixes: Int = 2,
    /** The readings of a confirmation must come within this time of each other (ms). */
    val confirmWindowMs: Long = 180_000L,
    /** Walking-level speed between good fixes for this long ends a vehicle hold at once (ms); 0 = never override. */
    val holdOverrideMs: Long = 120_000L,
    /** The speed between good fixes counts as vehicle evidence only over a window at least this long (ms); 0 = no minimum. */
    val impliedMinSpanMs: Long = 15_000L,
    /** MV1: one credible reading (see [probationMaxAccM]) asks for ONE extra fix and upgrades at once if it agrees. */
    val probation: Boolean = true,
    /** MV1: a probation reading must come from a fix at least this accurate (m). */
    val probationMaxAccM: Float = 15f,
    /** MV1: the extra fix is taken this long after the credible reading (ms). */
    val probationDelayMs: Long = 12_000L,
    /** DS1: how many extra fixes one cycle may take: a second one when the first shows a vehicle speed that nothing confirms yet. */
    val probationMax: Int = 2,
    /** DS2: two good vehicle readings at two checks, with a distance between them that agrees, switch at once instead of waiting for the confirmation delay. */
    val twoChecksNow: Boolean = true,
    /** DS3: when the last step is older than this, the steps counted since the last check say nothing about now (ms); 0 = off. */
    val stepStaleMs: Long = 20_000L,
    /** DS3: a good GPS speed from here on without steps is no walk: it asks for one extra fix (m/s); 0 = off. */
    val noStepsMps: Float = 1.5f,
    /** DS4: a distance covered without one step (at least [noStepsDispFactor] times the two accuracies, at [noStepsMps] or more on average) asks for one too. */
    val noStepsDispFactor: Float = 2f,
    val noStepsMinDtMs: Long = 45_000L,
    /**
     * R2: after ONE good GPS reading at a vehicle speed, a fix without a usable speed (fused, network) confirms it when the distance
     * covered since then is at least this many times the two accuracies, at a vehicle speed; 0 = off.
     */
    val confirmDistFactor: Float = 2f,
    /** MV1: bike speed (m/s) accepted when the steps are few (< [bikeMaxStepsPerS]); 0 = off (only the vehicle speed counts). */
    val bikeSpeedMps: Float = 2.5f,
    /** MV1: steps per second below which a speed between the bike and the vehicle threshold is not a walk or a run. */
    val bikeMaxStepsPerS: Float = 0.3f,
    /** MV1: a vehicle reading from a fix up to this accuracy (m) counts when the displacement proves it; 0 = off. */
    val farMaxAccM: Float = 100f,
    /** MV1: the doppler speed (m/s) a coarse fix must show to count through its displacement. */
    val farMinSpeedMps: Float = 4f,
    /** MV1: the displacement from the previous fix must be at least this many times the sum of the two accuracies. */
    val farDisplacementFactor: Float = 5f,
    /** MV2: a good GPS reading below this speed (m/s) is a "slow" reading. */
    val slowSpeedMps: Float = 0.5f,
    /** MV2: this many slow readings in a row (within [slowWindowMs]) shorten the downgrade delay to [fastDowngradeMs]. */
    val slowFixes: Int = 2,
    val slowWindowMs: Long = 300_000L,
    /** MV2: downgrade delay (ms) once the slow readings agree; 0 = keep the normal delay. */
    val fastDowngradeMs: Long = 120_000L,
    /** MV2: a speedless fix inside the vehicle hold leaves a pending downgrade alone (false = the older rule: it resets it). */
    val freezePending: Boolean = true,
    /** MV9: walking needs evidence (steps, a GPS speed from an accurate fix, or the speed between good fixes): the accelerometer alone and the speed of a non-GPS fix do not count. */
    val walkNeedsEvidence: Boolean = true,
    /** F5: the vehicle hold (ms) after a ride that was NOT fast; the long hold ([MovementStateMachine.evaluate] vehicleHoldMs) only follows [holdFastHits] readings of at least [holdFastMps]; 0 = always the long hold. */
    val holdShortMs: Long = 300_000L,
    val holdFastMps: Float = 8f,
    val holdFastHits: Int = 3,
    /** F5: the hold ends when this many satellites or fewer were used for [lowSatMs] (not after a fast ride); 0 = off. */
    val lowSatMax: Int = 4,
    val lowSatMs: Long = 120_000L,
    /** F5: ONE slow good reading plus a speed between good fixes below [slowImpliedMps] over at least [slowImpliedSpanMs] downgrades after [oneSlowDowngradeMs]; 0 = needs [slowFixes] readings. */
    val slowImpliedMps: Float = 2f,
    val slowImpliedSpanMs: Long = 60_000L,
    val oneSlowDowngradeMs: Long = 60_000L,
    /** F6: a displacement independent of the provider (>= [dispFactor] times the two accuracies, [dispMinDtMs] or more apart, accuracy sum at most 2 x [dispMaxAccM]) at [dispMinMps] or more asks for a vehicle probation (own GPS fix); 0 = off. */
    val dispMinDtMs: Long = 120_000L,
    val dispFactor: Float = 5f,
    val dispMinMps: Float = 2.5f,
    val dispMaxAccM: Float = 30f,
    /** F6: walking probation: while stopped, a good GPS reading between the walking and the vehicle speed, or a zero-doppler reading with a displacement of [zeroDispMinMps]..[zeroDispMaxMps], asks for one extra fix; it upgrades at once if it agrees. */
    val walkProbation: Boolean = true,
    val zeroDispMinMps: Float = 0.8f,
    val zeroDispMaxMps: Float = 2.5f,
    /** OF-A3: at least this many steps per second AND a displacement beyond the two accuracies mean walking, even when the GPS speed reads 0; 0 = off. */
    val walkStepsPerS: Float = 0.5f,
    /** VE1: from this many steps per second a reading of the step counter is a walk; 0 = off (steps never end a vehicle state, nor date the walk). */
    val stepsExitPerS: Float = 1f,
    /** VE1: this many such readings in a row, each with a walking GPS speed from a good fix, end the vehicle state... */
    val stepsExitFixes: Int = 2,
    /** VE1: ...once they counted this many steps together... */
    val stepsExitMinSteps: Int = 30,
    /** VE1: ...with every GPS speed below this (m/s): a passenger who walks in a moving train is not out of it. */
    val stepsExitMaxMps: Float = 2.5f,
    /** VE1: more steps per second than this are a batch delivered late, not a walk of this moment. */
    val stepsExitMaxPerS: Float = 4f,
    /** VE1: a step reading that covers more time than this says nothing about now, and two readings further apart are not in a row (ms). */
    val stepsExitMaxGapMs: Long = 300_000L,
)

/** B2-1: what the last [MovementStateMachine.evaluate] looked at (no coordinates), for the log and the event detail. */
class MovementDecision(
    val speedMps: Float?, val speedAccM: Float?, val speedProvider: String?, val speedUsed: String,
    val impliedMps: Float?, val impliedPairs: Int, val impliedSpanMs: Long, val gapMps: Float?,
    val holdAgeS: Long?, val hits: Int, val steps: Long?, val candidate: String, val moving: Boolean, val probation: String = "",
    val disp: String = "",
    /** VE1: seconds since the first steps after the ride (null = no walk seen), and the walking readings in a row. */
    val walkAgeS: Long? = null, val stepHits: Int = 0,
) {
    fun describe(): String {
        fun f(v: Float?) = if (v == null) "-" else String.format(java.util.Locale.US, "%.1f", v)
        return "gps_speed=${f(speedMps)}@${speedProvider ?: "-"}/${speedAccM?.let { Math.round(it) } ?: "-"}m(${speedUsed}) implied=${f(impliedMps)}(${impliedPairs}p,${impliedSpanMs / 1000}s) " +
            "gap=${f(gapMps)} hold_age=${holdAgeS?.let { "${it}s" } ?: "-"} hits=$hits cand=$candidate steps=${steps ?: "-"} moving=$moving${if (probation.isEmpty()) "" else " probation=$probation"}${if (disp.isEmpty()) "" else " $disp"}${if (walkAgeS == null) "" else " walk_age=${walkAgeS}s step_hits=$stepHits"}"
    }
}

/**
 * VE3: a walk that began while the state still said "vehicle": the first steps, the last ones, and the moment the state left "vehicle"
 * (epoch ms). Between the last two the person stood still.
 */
data class VehicleWalk(val fromMs: Long, val walkToMs: Long, val endMs: Long)

class MovementStateMachine(
    var state: MovementState = MovementState.WALKING,
    var candidate: MovementState? = null,
    var candidateSinceMs: Long = 0L,
    /** F2-4: time of the last fresh fix whose speed was at vehicle level (0 = never). */
    var lastVehicleSpeedAtMs: Long = 0L,
    /** B2-2: consecutive qualifying vehicle-speed readings so far, and the time of the last one. */
    var vehicleHits: Int = 0,
    var lastHitAtMs: Long = 0L,
    /** B2-3: since when the speed between good fixes has been at walking level (0 = not), and the last time it said so. */
    var walkEvidenceSinceMs: Long = 0L,
    var walkEvidenceAtMs: Long = 0L,
    /** MV2: consecutive slow good readings, the time of the last one, and the time of the previous evaluation (to freeze the downgrade timer). */
    var slowHits: Int = 0,
    var lastSlowAtMs: Long = 0L,
    var lastEvalAtMs: Long = 0L,
    /** F5: consecutive used readings at [VehicleGate.holdFastMps] or more (a fast ride keeps the long hold). */
    var fastHits: Int = 0,
    /** F5: since when only [VehicleGate.lowSatMax] satellites or fewer were used (0 = not). */
    var lowSatSinceMs: Long = 0L,
) {
    /** VE2: since when the state is VEHICLE without vehicle evidence; unlike [candidateSinceMs] a pause in a walk does not restart it (0 = not). */
    var offVehicleSinceMs: Long = 0L

    /** VE3: the first and the last walking steps since the last vehicle evidence (0 = none). */
    var walkSinceMs: Long = 0L
    var walkLastMs: Long = 0L

    /** VE1: walking readings in a row, their steps, and the time of the last one. */
    var stepHits: Int = 0
    var stepHitSteps: Long = 0L
    var lastStepHitAtMs: Long = 0L

    /** VE3: the reading just before a walk, when it holds its first few steps: count, time covered, time of the reading (0 = none). */
    var partialSteps: Long = 0L
    var partialDtMs: Long = 0L
    var partialAtMs: Long = 0L

    /** R2: time of the last good GPS reading at a vehicle speed that nothing confirmed yet (0 = none). */
    var lastGpsHitAtMs: Long = 0L

    /** VE3: set when this cycle left VEHICLE although a walk had begun before: when it began, how long it lasted. */
    var vehicleWalk: VehicleWalk? = null
        private set

    /** A3: the steps of this cycle so far, its extra fixes included; null = unknown. Not persisted: the machine lives as long as the cycle. */
    private var cycleSteps: Long? = null

    private fun resetStepHits() { stepHits = 0; stepHitSteps = 0L; lastStepHitAtMs = 0L }

    /** A vehicle again: the steps before it say nothing about the end of this ride. */
    private fun forgetWalk() { walkSinceMs = 0L; walkLastMs = 0L; partialAtMs = 0L; resetStepHits() }

    /** A2: the ride is over. Neither its hold nor its readings may bring the state back at the next fix without a speed. */
    private fun forgetRide() { lastVehicleSpeedAtMs = 0L; vehicleHits = 0; fastHits = 0; lastGpsHitAtMs = 0L }

    private fun noteVehicleWalk(nowMs: Long) {
        if (walkSinceMs <= 0L) return
        vehicleWalk = VehicleWalk(walkSinceMs, if (state == MovementState.WALKING) nowMs else walkLastMs, nowMs)
    }

    /** VE1/VE3: one reading of the step counter while nothing says "vehicle". [walkMps] = the GPS speed of a good fix taken during these steps, else null. */
    private fun trackSteps(g: VehicleGate, steps: Long?, dtMs: Long, walkMps: Float?, walkingSpeedMps: Float, nowMs: Long) {
        if (steps == null || dtMs <= 0L) return // unknown: no conclusion either way
        val rate = steps * 1000f / dtMs
        if (rate < g.stepsExitPerS || rate > g.stepsExitMaxPerS || dtMs > g.stepsExitMaxGapMs) {
            resetStepHits()
            partialAtMs = 0L
            if (steps > 0L && rate < g.stepsExitPerS && dtMs <= g.stepsExitMaxGapMs && walkMps != null) { partialSteps = steps; partialDtMs = dtMs; partialAtMs = nowMs }
            return
        }
        if (walkMps != null && walkMps >= g.stepsExitMaxMps) { partialAtMs = 0L; resetStepHits(); return }
        if (walkMps == null || walkMps < walkingSpeedMps) {
            // Steps, but no good GPS speed, or one that reads 0 as a walker's often does for one fix: neither for nor against.
            partialAtMs = 0L
            if (walkSinceMs > 0L) walkLastMs = nowMs
            return
        }
        if (stepHits > 0 && nowMs - lastStepHitAtMs > g.stepsExitMaxGapMs) resetStepHits()
        if (walkSinceMs <= 0L) {
            // The reading just before may hold the first steps: they are the end of its time, at the pace of this one.
            val from = if (partialAtMs > 0L && nowMs - dtMs <= partialAtMs) partialAtMs - minOf(partialDtMs, (partialSteps * 1000f / rate).toLong()) else nowMs - dtMs
            walkSinceMs = maxOf(from, lastVehicleSpeedAtMs)
        }
        partialAtMs = 0L
        walkLastMs = nowMs
        stepHits++
        stepHitSteps += steps
        lastStepHitAtMs = nowMs
    }

    /** MV8: the phone lies still and no good GPS fix arrives ([StillStop]): leave the vehicle state at once, clear the hold and the pending evidence. */
    fun forceStopped(nowMs: Long) {
        val wasVehicle = state == MovementState.VEHICLE
        state = MovementState.STOPPED
        candidate = null
        candidateSinceMs = 0L
        forgetRide()
        walkEvidenceSinceMs = 0L
        slowHits = 0
        lowSatSinceMs = 0L
        lastEvalAtMs = nowMs
        offVehicleSinceMs = 0L
        if (wasVehicle) noteVehicleWalk(nowMs)
        forgetWalk()
    }

    /** B2-1: set by every [evaluate]. */
    var lastDecision: MovementDecision? = null
        private set

    /** MV1: the last [evaluate] saw one credible vehicle reading: the caller takes ONE extra fix and evaluates again with probation = true. */
    var probationWanted: Boolean = false
        private set

    /** F6: a displacement (see [VehicleGate.dispFactor]) was seen while the state is stopped: the next cycle should not wait long. */
    var displacementSeen: Boolean = false
        private set

    /**
     * Feeds one observation and returns the (possibly updated) state.
     *
     * @param moving       accelerometer says the device is moving right now
     * @param speedMps     last GPS speed, null when unknown
     * @param speedAgeMs   age of the speed sample (now - speed timestamp)
     * @param nowMs        current time
     * @param vehicleSpeedMps / walkingSpeedMps / speedMaxAgeMs / upgradeConfirmMs / downgradeAfterMs
     *                     user settings
     */
    fun evaluate(
        moving: Boolean,
        speedMps: Float?,
        speedAgeMs: Long,
        nowMs: Long,
        vehicleSpeedMps: Float,
        walkingSpeedMps: Float,
        speedMaxAgeMs: Long,
        upgradeConfirmMs: Long,
        downgradeAfterMs: Long,
        stepsDelta: Long? = null,
        vehicleHoldMs: Long = 0L,
        impliedSpeedMps: Float? = null,
        impliedPairs: Int = 0,
        gapSpeedMps: Float? = null,
        impliedMinPairs: Int = 3,
        speedAccM: Float? = null,
        speedProvider: String? = null,
        impliedSpanMs: Long = 0L,
        gate: VehicleGate? = null,
        /** MV1: steps per second since the previous cycle; null = unknown (no permission, first cycle). */
        stepsPerS: Float? = null,
        /** MV1: distance and accuracy sum between this fix and the previous accepted one, and the time between them. */
        displacementM: Float? = null,
        displacementAccSumM: Float? = null,
        displacementDtMs: Long = 0L,
        /** R2: distance, accuracy sum and time since the fix before this one: for the extra fix of a probation the first fix of the cycle, else as above. */
        fromHitM: Float? = displacementM,
        fromHitAccSumM: Float? = displacementAccSumM,
        fromHitDtMs: Long = displacementDtMs,
        /** MV1: this evaluation is the ONE extra fix a probation asked for. */
        probation: Boolean = false,
        /** F5: satellites used by the GNSS chip at the time of this cycle's fix wait (null = not measured: a borrowed or continuous fix). */
        satsUsed: Int? = null,
        /** VE1: the real time covered by [stepsDelta] (between two reads of the counter, not between two cycles); 0 = unknown, the steps then never end a vehicle state. */
        stepsDtMs: Long = 0L,
        /** DS3: time since the last step was made (ms); null = unknown. */
        stepAgeMs: Long? = null,
    ): MovementState {
        if (!probation) vehicleWalk = null
        cycleSteps = if (!probation) stepsDelta else if (stepsDelta != null && stepsDelta > 0L) (cycleSteps ?: 0L) + stepsDelta else cycleSteps
        probationWanted = false
        displacementSeen = false
        lastEvalAtMs = nowMs
        var immediate = false
        var probationNote = ""
        var dispNote = ""
        val rawFresh = if (speedMps != null && speedMps >= 0f && speedAgeMs <= speedMaxAgeMs) speedMps else null
        // MV1: with few steps, a speed between the bike and the vehicle threshold is a bike, not a walk (two good fixes must agree).
        // DS3: steps that ended a while ago (the walk to the car) do not make a walk of now.
        val stepsOk = stepsPerS != null && gate != null &&
            (stepsPerS < gate.bikeMaxStepsPerS || (gate.stepStaleMs > 0L && stepAgeMs != null && stepAgeMs >= gate.stepStaleMs))
        val vThr = if (gate != null && gate.bikeSpeedMps > 0f && gate.bikeSpeedMps < vehicleSpeedMps && stepsOk) gate.bikeSpeedMps else vehicleSpeedMps
        // MV9: the speed field of a non-GPS fix is ignored (spikes of 69 to 318 m/s were seen with 3-5 m accuracy); a walking-level speed
        // from a GPS fix counts only when the fix is accurate (a coarse fix "moves" by its own error).
        val nonGpsSpeed = rawFresh != null && gate != null && gate.walkNeedsEvidence && gate.gpsOnly && !SpeedSource.trusted(speedProvider)
        val poorWalkSpeed = rawFresh != null && gate != null && gate.walkNeedsEvidence && rawFresh >= walkingSpeedMps && rawFresh < vThr &&
            speedAccM != null && speedAccM > gate.maxAccM
        val fresh = if (nonGpsSpeed || poorWalkSpeed) null else rawFresh
        // B2-2: a vehicle-level reading counts only from a good GPS fix and only when confirmed; anything else is
        // "no usable speed" (it neither upgrades nor arms the hold). A slow reading is always usable and breaks a run of hits.
        var speedUsed = if (fresh != null) "used" else if (nonGpsSpeed) "ignored:non_gps" else if (poorWalkSpeed) "ignored:poor_acc" else "none"
        // R2: one good GPS reading at a vehicle speed, then a fix without a usable speed that is as far away as that speed takes the phone.
        // The reading and the distance are two independent proofs; a distance alone (two network positions) never is one here.
        val coveredMps = if (fresh == null && gate != null && gate.confirmDistFactor > 0f && state != MovementState.VEHICLE &&
            lastGpsHitAtMs > 0L && nowMs - lastGpsHitAtMs in 0..gate.confirmWindowMs && fromHitM != null && fromHitAccSumM != null &&
            fromHitDtMs in 1L..gate.confirmWindowMs && fromHitAccSumM <= 2f * gate.dispMaxAccM && fromHitM >= gate.confirmDistFactor * fromHitAccSumM
        ) (fromHitM / (fromHitDtMs / 1000f)).takeIf { it >= vehicleSpeedMps } else null
        val speed: Float? = when {
            coveredMps != null -> {
                vehicleHits = maxOf(vehicleHits + 1, gate!!.confirmFixes); lastHitAtMs = nowMs; lastGpsHitAtMs = 0L
                speedUsed = "confirmed:distance"; probationNote = "distance"; immediate = true
                coveredMps
            }
            fresh == null -> null
            gate == null || fresh < vThr -> { if (gate != null) { vehicleHits = 0; lastGpsHitAtMs = 0L }; fresh }
            else -> {
                val isGps = !gate.gpsOnly || speedProvider == "gps"
                val goodGps = isGps && speedAccM != null && speedAccM > 0f && speedAccM <= gate.maxAccM
                // MV1: a coarse GPS fix (train, 90 m) counts when the doppler speed AND the displacement prove the ride.
                val far = !goodGps && isGps && gate.farMaxAccM > 0f && speedAccM != null && speedAccM > 0f && speedAccM <= gate.farMaxAccM &&
                    fresh >= gate.farMinSpeedMps && displacementM != null && displacementAccSumM != null && displacementDtMs > 0L &&
                    displacementM >= gate.farDisplacementFactor * displacementAccSumM &&
                    displacementM / (displacementDtMs / 1000f) >= gate.farMinSpeedMps
                val impliedAgrees = impliedSpeedMps != null && impliedPairs >= impliedMinPairs && impliedSpeedMps >= vehicleSpeedMps &&
                    (gate.impliedMinSpanMs <= 0L || impliedSpanMs >= gate.impliedMinSpanMs)
                if (!goodGps && !far) { speedUsed = "ignored:not_good_gps"; null }
                else if (far) { vehicleHits = gate.confirmFixes; lastHitAtMs = nowMs; speedUsed = "confirmed"; probationNote = "far"; immediate = true; fresh }
                else {
                    vehicleHits = if (lastHitAtMs > 0L && nowMs - lastHitAtMs in 0..gate.confirmWindowMs) vehicleHits + 1 else 1
                    lastHitAtMs = nowMs
                    if (vehicleHits >= gate.confirmFixes || impliedAgrees) {
                        lastGpsHitAtMs = 0L
                        speedUsed = "confirmed"; if (probation && vehicleHits >= gate.confirmFixes) probationNote = "agreed"
                        // DS2: the distance since the previous position proves the two readings of two checks.
                        val travelled = gate.twoChecksNow && speedAccM!! <= gate.probationMaxAccM && displacementM != null && displacementAccSumM != null &&
                            displacementDtMs > 0L && displacementM > displacementAccSumM && displacementM / (displacementDtMs / 1000f) >= vThr
                        immediate = vehicleHits >= gate.confirmFixes && (probation || travelled)
                        if (immediate && !probation && state != MovementState.VEHICLE) probationNote = "two_checks"
                        fresh
                    } else {
                        speedUsed = "unconfirmed"
                        // MV1: a credible single reading asks for one extra fix; nothing is asked when already in a vehicle.
                        // DS1: also when it is the extra fix itself that shows the first vehicle speed; the caller stops at [VehicleGate.probationMax].
                        if (gate.probation && (!probation || gate.probationMax > 1) && state != MovementState.VEHICLE && speedProvider == "gps" &&
                            speedAccM != null && speedAccM > 0f && speedAccM <= gate.probationMaxAccM) {
                            probationWanted = true
                            probationNote = "asked"
                        }
                        if (isGps && speedAccM!! <= gate.probationMaxAccM) lastGpsHitAtMs = nowMs
                        null
                    }
                }
            }
        }
        // MV2: two good GPS readings below the slow speed shorten the downgrade delay; any faster reading ends the run.
        if (gate != null && fresh != null) {
            val goodGps = (!gate.gpsOnly || speedProvider == "gps") && speedAccM != null && speedAccM > 0f && speedAccM <= gate.maxAccM
            if (fresh < gate.slowSpeedMps && goodGps) {
                slowHits = if (lastSlowAtMs > 0L && nowMs - lastSlowAtMs in 0..gate.slowWindowMs) slowHits + 1 else 1
                lastSlowAtMs = nowMs
            } else if (fresh >= gate.slowSpeedMps) slowHits = 0
        }
        // F5: a ride is FAST when the last [holdFastHits] used readings were at least [holdFastMps]: only then the long hold applies
        // (a train, a car in a tunnel). A slower ride (a bike, a crawl) holds only [holdShortMs]; any used slower reading ends the run.
        if (gate != null && speed != null) fastHits = if (speed >= gate.holdFastMps) fastHits + 1 else 0
        val fastRide = gate == null || gate.holdShortMs <= 0L || fastHits >= gate.holdFastHits
        // F5: GPS is blind (few satellites used for a while): the hold of a slow ride is no longer a reason to stay vehicle.
        var satEnded = false
        if (gate != null && gate.lowSatMs > 0L && satsUsed != null) {
            if (satsUsed <= gate.lowSatMax) { if (lowSatSinceMs == 0L) lowSatSinceMs = nowMs } else lowSatSinceMs = 0L
        }
        // blind: few satellites for long enough, after a slow ride; stays true while it lasts, so the fast delay below also applies at the cycles after the hold ended
        if (gate != null && gate.lowSatMs > 0L && lowSatSinceMs > 0L && nowMs - lowSatSinceMs >= gate.lowSatMs && !fastRide) {
            lastVehicleSpeedAtMs = 0L
            satEnded = true
        }
        val effectiveHoldMs = if (fastRide) vehicleHoldMs else minOf(vehicleHoldMs, gate!!.holdShortMs)
        fun note(c: String, impliedUsed: Float?) {
            lastDecision = MovementDecision(
                speedMps = fresh ?: speedMps, speedAccM = speedAccM, speedProvider = speedProvider, speedUsed = speedUsed,
                impliedMps = impliedSpeedMps, impliedPairs = impliedPairs, impliedSpanMs = impliedSpanMs, gapMps = gapSpeedMps,
                holdAgeS = if (lastVehicleSpeedAtMs > 0L) (nowMs - lastVehicleSpeedAtMs) / 1000 else null,
                hits = vehicleHits, steps = stepsDelta, candidate = c, moving = moving, probation = probationNote, disp = dispNote,
                walkAgeS = if (walkSinceMs > 0L) (nowMs - walkSinceMs) / 1000 else null, stepHits = stepHits,
            )
        }
        if (speed != null && speed >= vThr) lastVehicleSpeedAtMs = nowMs
        // F11: average speed over a gap (GPS lost, then a good fix again) at vehicle level: the
        // ride is already sustained, so the upgrade is immediate. It never downgrades.
        if (gapSpeedMps != null && gapSpeedMps >= vehicleSpeedMps) {
            lastVehicleSpeedAtMs = nowMs
            if (state != MovementState.VEHICLE) {
                state = MovementState.VEHICLE
                candidate = null
                candidateSinceMs = 0L
                offVehicleSinceMs = 0L
                forgetWalk()
                note("gap_speed", null)
                return state
            }
        }
        // F11: speed between successive good fixes. Trusted only with enough pairs.
        val implied = if (impliedSpeedMps != null && impliedPairs >= impliedMinPairs) impliedSpeedMps else null
        // VE1: a window that began before the first steps still holds the end of the ride: it says nothing about now.
        val impliedStale = walkSinceMs > 0L && nowMs - impliedSpanMs < walkSinceMs
        val impliedVehicleOk = implied != null && implied >= vehicleSpeedMps && !impliedStale && (gate == null || gate.impliedMinSpanMs <= 0L || impliedSpanMs >= gate.impliedMinSpanMs)
        if (speed == null && impliedVehicleOk) lastVehicleSpeedAtMs = nowMs
        // VE1: walking steps with a walking GPS speed, twice in a row, end the vehicle state at once.
        if (gate != null && gate.stepsExitPerS > 0f) {
            val goodGps = speedProvider == "gps" && speedAccM != null && speedAccM > 0f && speedAccM <= gate.maxAccM
            // One fast reading that is not confirmed yet already breaks the run of walking readings.
            val vehicleEvidence = (speed != null && speed >= vThr) || (goodGps && rawFresh != null && rawFresh >= vThr) ||
                (speed == null && impliedVehicleOk) || (gapSpeedMps != null && gapSpeedMps >= vehicleSpeedMps)
            if (vehicleEvidence) forgetWalk()
            else trackSteps(gate, stepsDelta, stepsDtMs, if (goodGps && speedAgeMs <= stepsDtMs) rawFresh else null, walkingSpeedMps, nowMs)
            if (state == MovementState.VEHICLE && stepHits >= gate.stepsExitFixes && stepHitSteps >= gate.stepsExitMinSteps) {
                state = MovementState.WALKING
                candidate = null
                candidateSinceMs = 0L
                offVehicleSinceMs = 0L
                forgetRide()
                slowHits = 0
                noteVehicleWalk(nowMs)
                note("walking(steps)", null)
                return state
            }
        } else forgetWalk()
        // B2-3: the hold is for GPS loss, not for evidence that contradicts it. Walking-level speed between good fixes for
        // holdOverrideMs ends the hold at once.
        if (gate != null && gate.holdOverrideMs > 0L) {
            if (implied != null && implied < vehicleSpeedMps) {
                val continuing = walkEvidenceSinceMs > 0L && nowMs - walkEvidenceAtMs <= 3 * gate.holdOverrideMs
                if (!continuing) walkEvidenceSinceMs = nowMs
                walkEvidenceAtMs = nowMs
                if (nowMs - walkEvidenceSinceMs >= gate.holdOverrideMs && lastVehicleSpeedAtMs > 0L) lastVehicleSpeedAtMs = 0L
            } else if (implied != null) {
                walkEvidenceSinceMs = 0L
            }
        }
        // F2-4: GPS lost right after vehicle-speed fixes (train, tunnel): a missing speed is
        // "unknown", not "slow". Keep the vehicle evidence for vehicleHoldMs; otherwise the
        // accelerometer says "walking" and resets the pending upgrade at every cycle.
        val vehicleHeld = speed == null && effectiveHoldMs > 0 && lastVehicleSpeedAtMs > 0 &&
            nowMs - lastVehicleSpeedAtMs in 0..effectiveHoldMs
        // F6: evidence that does not depend on the provider. A displacement of at least [dispFactor] times the two accuracies over [dispMinDtMs] or
        // more is a real move (a stay drifts inside its accuracy circles). Fast enough = a vehicle probation with the app's own GPS fix; at walking
        // pace while stopped (including a first fix whose doppler reads 0) = a walking probation. The probation fix upgrades at once if it agrees.
        var walkConfirmed = false
        if (gate != null && gate.dispMinDtMs > 0L) {
            val dispOk = displacementM != null && displacementAccSumM != null && displacementDtMs >= gate.dispMinDtMs &&
                displacementM >= gate.dispFactor * displacementAccSumM && displacementAccSumM <= 2f * gate.dispMaxAccM
            val avg = if (dispOk) displacementM!! / (displacementDtMs / 1000f) else 0f
            if (dispOk) {
                dispNote = String.format(java.util.Locale.US, "disp=%dm/acc%dm/%ds=%.1fm/s", Math.round(displacementM!!), Math.round(displacementAccSumM!!), displacementDtMs / 1000, avg)
                if (state == MovementState.STOPPED) displacementSeen = true
            }
            if (dispOk && avg >= gate.dispMinMps && state != MovementState.VEHICLE && gate.probation) {
                if (!probation && !probationWanted) {
                    probationWanted = true; probationNote = "disp"
                    vehicleHits = maxOf(vehicleHits, gate.confirmFixes - 1); lastHitAtMs = nowMs // one good GPS reading at the vehicle speed then confirms
                }
            }
            // DS3, DS4: moving without steps, slower than a vehicle speed (leaving a parking place, a queue): look again at once.
            if (gate.probation && gate.noStepsMps > 0f && !probation && !probationWanted && state != MovementState.VEHICLE && stepsOk) {
                val goodGps = speedProvider == "gps" && speedAccM != null && speedAccM > 0f && speedAccM <= gate.probationMaxAccM
                val travelled = stepsDelta == 0L && displacementM != null && displacementAccSumM != null && displacementDtMs in gate.noStepsMinDtMs..gate.confirmWindowMs &&
                    stepsDtMs >= displacementDtMs * 0.8 && displacementAccSumM <= 2f * gate.dispMaxAccM &&
                    displacementM >= gate.noStepsDispFactor * displacementAccSumM && displacementM / (displacementDtMs / 1000f) >= gate.noStepsMps
                if (travelled) { vehicleHits = maxOf(vehicleHits, gate.confirmFixes - 1); lastHitAtMs = nowMs } // one good reading at the vehicle speed then confirms
                if (travelled || (goodGps && fresh != null && fresh >= gate.noStepsMps && fresh < vThr)) { probationWanted = true; probationNote = "no_steps" }
            }
            if (gate.walkProbation && state == MovementState.STOPPED && avg < gate.dispMinMps) {
                val goodGps = (!gate.gpsOnly || speedProvider == "gps") && speedAccM != null && speedAccM > 0f && speedAccM <= gate.probationMaxAccM
                val speedBand = fresh != null && fresh >= walkingSpeedMps && fresh < vThr && goodGps
                val zeroDisp = dispOk && avg >= gate.zeroDispMinMps && avg < gate.zeroDispMaxMps && (fresh == null || fresh < walkingSpeedMps) &&
                    speedAccM != null && speedAccM > 0f && speedAccM <= gate.probationMaxAccM
                if (speedBand || zeroDisp) {
                    // A3: only a good GPS fix confirms a walk, and never when the step counter saw no step in the whole cycle (a car that pulls out).
                    if (probation) { if (goodGps && cycleSteps != 0L) { walkConfirmed = true; probationNote = "walk_agreed" } else probationNote = "walk_refused" }
                    else if (!probationWanted) { probationWanted = true; probationNote = "walk" }
                }
            }
        }
        // OF-A3: a walker's GPS speed often reads 0.0 for one fix; the steps and the distance covered say more than that reading.
        val stepsWalk = gate != null && gate.walkStepsPerS > 0f && stepsPerS != null && stepsPerS >= gate.walkStepsPerS &&
            displacementM != null && displacementAccSumM != null && displacementM > displacementAccSumM
        val cand0 = when {
            vehicleHeld -> MovementState.VEHICLE
            speed != null && speed >= vThr -> MovementState.VEHICLE
            // F11 cross-check: a GPS speed reading that the fixes do not confirm (jitter) is noise.
            speed != null && speed >= walkingSpeedMps && implied != null && implied < walkingSpeedMps -> MovementState.STOPPED
            speed != null && speed >= walkingSpeedMps -> MovementState.WALKING
            // ...and a zero speed while the fixes clearly travel is a stale reading.
            speed != null && impliedVehicleOk -> MovementState.VEHICLE
            // Fresh GPS speed below the walking threshold = not moving over ground;
            // the accelerometer cannot veto it (micro-vibrations of a still phone).
            speed != null -> if (stepsWalk) MovementState.WALKING else MovementState.STOPPED
            // F11: no fresh speed (network fix, GPS lost): the speed between good fixes is upgrade evidence.
            impliedVehicleOk -> MovementState.VEHICLE
            implied != null && implied >= walkingSpeedMps -> MovementState.WALKING
            // Fixes that do not move (inside their accuracy circles): the accelerometer alone
            // (a hand, a pocket) does not make a walk; the step counter still does.
            implied != null && !(stepsDelta != null && stepsDelta > 0) -> MovementState.STOPPED
            // No fresh speed (coarse network fix, stale sample): hardware step counter first
            // (free read at each cycle; 0 steps in a car corroborates "not walking"),
            // then the accelerometer.
            stepsDelta != null && stepsDelta > 0 -> MovementState.WALKING
            // MV9: the accelerometer alone (a significant-motion trigger, a hand, a bump) is no evidence of a walk when the gate asks for evidence: steps or a GPS speed.
            moving && !(gate != null && gate.walkNeedsEvidence) -> MovementState.WALKING
            else -> MovementState.STOPPED
        }
        val cand = if (walkConfirmed && cand0 == MovementState.STOPPED) MovementState.WALKING else cand0 // F6: the walking probation agreed
        note(cand.label + (if (vehicleHeld) "(held)" else ""), null)
        if (cand == state) {
            // MV2: a speedless fix inside the vehicle hold FREEZES a pending downgrade: it is "no information", it neither counts
            // nor resets the candidate (the old rule reset it, so alternating GPS and fused fixes never downgraded).
            if (vehicleHeld && gate != null && gate.freezePending && candidate != null) return state
            candidate = null
            candidateSinceMs = 0L
            offVehicleSinceMs = 0L
            return state
        }
        if (candidate != cand) {
            // VE2: a pause in a walk (walking, stopped, walking) is not a new start. Only once walking steps were seen: a jam
            // that crawls and stops without steps keeps restarting the timer, as before.
            if (state != MovementState.VEHICLE || candidate == null || offVehicleSinceMs <= 0L || walkSinceMs <= 0L) offVehicleSinceMs = nowMs
            candidate = cand
            candidateSinceMs = nowMs
        }
        // F6: a walking probation that agreed upgrades stopped -> walking at once.
        if (walkConfirmed && cand == MovementState.WALKING && state == MovementState.STOPPED) {
            state = cand
            candidate = null
            candidateSinceMs = 0L
            return state
        }
        // MV1: a probation that agreed, or a coarse fix proven by its displacement, upgrades at once (no 60 s wait).
        if (immediate && cand == MovementState.VEHICLE) {
            state = cand
            candidate = null
            candidateSinceMs = 0L
            return state
        }
        // Asymmetric confirmation time: fast up, slow down.
        val fastDown = gate != null && gate.fastDowngradeMs > 0L && slowHits >= gate.slowFixes
        // F5: ONE slow good reading with a low speed between good fixes over a minute is enough (the 2026-12-17 walk after a ride: 2 readings and 120 s came 1 min 40 s late).
        val oneSlowDown = gate != null && gate.oneSlowDowngradeMs > 0L && slowHits >= 1 && impliedSpeedMps != null && impliedPairs >= 1 &&
            impliedSpanMs >= gate.slowImpliedSpanMs && impliedSpeedMps < gate.slowImpliedMps
        // F5: the hold was just ended by the satellites: the fast delay applies (nothing proves the ride goes on).
        var down = downgradeAfterMs // the shortest delay that applies wins
        if (fastDown) down = minOf(down, gate!!.fastDowngradeMs)
        if (oneSlowDown) down = minOf(down, gate!!.oneSlowDowngradeMs)
        if (satEnded && gate != null && gate.fastDowngradeMs > 0L) down = minOf(down, gate.fastDowngradeMs)
        val required = if (cand.ordinal > state.ordinal) upgradeConfirmMs else down
        val due = nowMs - candidateSinceMs >= required
        // VE2: the normal delay also runs from the end of the vehicle evidence; the fast delays above only from the candidate itself.
        val walkDue = state == MovementState.VEHICLE && walkSinceMs > 0L && offVehicleSinceMs > 0L && nowMs - offVehicleSinceMs >= downgradeAfterMs
        if (due || walkDue) {
            val wasVehicle = state == MovementState.VEHICLE
            // A walker who stands still at the very moment the delay ends is still on a walk.
            state = if (!due && cand == MovementState.STOPPED && nowMs - walkLastMs <= upgradeConfirmMs) MovementState.WALKING else cand
            candidate = null
            candidateSinceMs = 0L
            offVehicleSinceMs = 0L
            if (wasVehicle) { noteVehicleWalk(nowMs); forgetRide() }
            if (state == MovementState.VEHICLE) forgetWalk()
        }
        return state
    }
}
