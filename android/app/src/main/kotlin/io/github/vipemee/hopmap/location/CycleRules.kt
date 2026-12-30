package io.github.vipemee.hopmap.location

import android.content.Context
import io.github.vipemee.hopmap.auth.MvSettings
import io.github.vipemee.hopmap.auth.SecureStore

/** OC2: the thresholds one cycle judges with, all of them settings. Read once, so that a whole cycle uses the same values. */
class CycleSettings(
    val gate: VehicleGate = VehicleGate(),
    val still: StillStop.Params = StillStop.Params(),
    val ride: NonGpsRide.Params = NonGpsRide.Params(2, 20f, 4f, 40f, 240_000L),
    val vehicleSpeedMps: Float = 4f,
    val walkingSpeedMps: Float = 0.5f,
    val speedMaxAgeMs: Long = 300_000L,
    val upgradeConfirmMs: Long = 60_000L,
    val downgradeAfterMs: Long = 300_000L,
    val vehicleHoldMs: Long = 900_000L,
    val impliedMinPairs: Int = 3,
    val noFixCycles: Int = 3,
    val maxAccuracyM: Float = 100f,
    val jumpRejectedInVehicle: Boolean = false,
) {
    companion object {
        fun load(context: Context): CycleSettings = CycleSettings(
            gate = SecureStore.loadVehicleGate(context),
            still = SecureStore.loadStillStopParams(context),
            ride = NonGpsRide.Params(
                MvSettings.get(context, MvSettings.NONGPS_RIDE_LEGS).toInt(), SecureStore.loadGoodAccuracyM(context), SecureStore.loadVehicleSpeedMps(context),
                SecureStore.loadMaxSpeedMps(context), MvSettings.ms(context, MvSettings.NONGPS_RIDE_GAP_S),
            ),
            vehicleSpeedMps = SecureStore.loadVehicleSpeedMps(context),
            walkingSpeedMps = SecureStore.loadWalkingSpeedMps(context),
            speedMaxAgeMs = SecureStore.loadSpeedMaxAgeMs(context),
            upgradeConfirmMs = SecureStore.loadMovementUpgradeConfirmMs(context),
            downgradeAfterMs = SecureStore.loadMovementDowngradeAfterMs(context),
            vehicleHoldMs = SecureStore.loadVehicleHoldMs(context),
            impliedMinPairs = SecureStore.loadImpliedMinPairs(context),
            noFixCycles = SecureStore.loadNoFixCycles(context),
            maxAccuracyM = SecureStore.loadMaxAccuracyM(context),
            jumpRejectedInVehicle = MvSettings.flag(context, MvSettings.STATIONARY_JUMP_VEHICLE),
        )
    }
}

/** What a cycle needs to know of a measured position to judge the movement; no coordinates. */
class SeenFix(
    val provider: String?,
    /** Null = unknown. */
    val accuracyM: Float?,
    val speedMps: Float?,
    val timeMs: Long,
    /** R3: measured long before it was received: it says nothing about now. */
    val old: Boolean = false,
) {
    val gps: Boolean get() = provider == "gps"
}

/**
 * OC2: the decisions of a recording cycle, for every caller, without Android: what the movement state machine is told, when the no-GPS mode,
 * the still stop and the continuous GPS apply. [RecordingCycle] measures, asks these rules, and stores.
 */
object CycleRules {

    /** The steps per second of this check: [steps] since [sinceMs]; null = unknown. */
    fun stepsPerS(steps: Long?, sinceMs: Long, nowMs: Long): Float? = steps?.let { it * 1000f / (nowMs - sinceMs).coerceAtLeast(1_000L) }

    /** When the steps of this check began: the previous cycle, or a minute ago when there is none. */
    fun stepsSince(prevCycleMs: Long, nowMs: Long): Long = if (prevCycleMs > 0L) prevCycleMs else nowMs - 60_000L

    /**
     * One reading for the state machine. [streamed] (MV2): the latest fix of the continuous GPS with a speed; it speaks for a [fix] that
     * is not a GPS fix with a speed. [fromPrevious]: the distance since the fix before this one (R2).
     */
    fun evaluate(
        machine: MovementStateMachine, s: CycleSettings, fix: SeenFix, streamed: SeenFix?, moving: Boolean, steps: StepCounter.Sample, stepsSinceMs: Long,
        evidence: ImpliedSpeed.Evidence, displacement: MovementEvidence.Displacement?, fromPrevious: MovementEvidence.Displacement?,
        probation: Boolean, satsUsed: Int?, nowMs: Long,
    ) {
        val alt = if (fix.gps && fix.speedMps != null) null else streamed
        val used = alt ?: fix
        val speed = if (fix.old && alt == null) null else used.speedMps
        machine.evaluate(
            moving = moving,
            speedMps = speed,
            speedAgeMs = if (speed != null) (nowMs - used.timeMs).coerceAtLeast(0L) else Long.MAX_VALUE,
            nowMs = nowMs,
            vehicleSpeedMps = s.vehicleSpeedMps,
            walkingSpeedMps = s.walkingSpeedMps,
            speedMaxAgeMs = s.speedMaxAgeMs,
            upgradeConfirmMs = s.upgradeConfirmMs,
            downgradeAfterMs = s.downgradeAfterMs,
            stepsDelta = steps.delta,
            vehicleHoldMs = s.vehicleHoldMs,
            impliedSpeedMps = evidence.speedMps,
            impliedPairs = evidence.pairs,
            gapSpeedMps = evidence.gapSpeedMps,
            impliedMinPairs = s.impliedMinPairs,
            speedAccM = used.accuracyM,
            speedProvider = used.provider,
            impliedSpanMs = evidence.spanMs,
            gate = s.gate,
            stepsPerS = stepsPerS(steps.delta, stepsSinceMs, nowMs),
            displacementM = displacement?.distM, displacementAccSumM = displacement?.accSumM, displacementDtMs = displacement?.dtMs ?: 0L,
            fromHitM = fromPrevious?.distM, fromHitAccSumM = fromPrevious?.accSumM, fromHitDtMs = fromPrevious?.dtMs ?: 0L,
            probation = probation,
            satsUsed = satsUsed,
            stepsDtMs = steps.dtMs,
            stepAgeMs = steps.ageMs,
        )
    }

    /** MV1 + DS1: does this cycle take one more position to settle what it has just seen? */
    fun extraFix(machine: MovementStateMachine, s: CycleSettings, taken: Int, allowed: Boolean): Boolean =
        allowed && machine.probationWanted && taken < s.gate.probationMax

    /** F7: the continuous GPS opens at the first credible vehicle reading, before the extra fix. */
    fun streamForExtraFix(machine: MovementStateMachine): Boolean = machine.lastDecision?.probation.let { it == "asked" || it == "disp" }

    /** MV4: is this check's fix one that a phone with GPS reception gives? */
    fun usable(fix: SeenFix, verdict: PositionAcceptance.Verdict?): Boolean = !fix.old && NoGpsFix.usable(verdict)

    /** MV4 + MV8: how many checks in a row without a usable fix start the no-GPS mode. */
    fun noFixCycles(s: CycleSettings, state: MovementState, still: Boolean): Int = StillStop.noFixCycles(s.noFixCycles, state, still, s.still)

    /**
     * MV4 + A4: without a GPS signal the state machine is not fed, because it would guess from the accelerometer alone. Except for a stopped
     * phone whose precise non-GPS position is refused only because the GPS spoke a short time ago: its steps and distances still show that
     * it leaves, and nothing else would before the GPS is back.
     */
    fun judged(noFix: Boolean, state: MovementState, verdict: PositionAcceptance.Verdict?): Boolean =
        !noFix || (state == MovementState.STOPPED && verdict == PositionAcceptance.Verdict.REJECT_NON_GPS_AFTER_GPS)

    /** MV8: a still phone without a good GPS fix, neither [fix] nor [streamed], is not in a vehicle any more. */
    fun stillStop(state: MovementState, still: Boolean, fix: SeenFix, verdict: PositionAcceptance.Verdict?, streamed: SeenFix?, s: CycleSettings): Boolean {
        val good = (NoGpsFix.usable(verdict) && StillStop.goodGps(fix.provider, fix.accuracyM, s.gate.maxAccM)) ||
            streamed != null && StillStop.goodGps(streamed.provider, streamed.accuracyM, s.gate.maxAccM)
        return StillStop.shouldStop(state, still, good, s.still)
    }

    /** F7: a check that brought no precise position: one retry soon ([NextCycle]). */
    fun coarse(fix: SeenFix, s: CycleSettings): Boolean = fix.old || fix.accuracyM == null || fix.accuracyM > s.maxAccuracyM

    /** GW2: a fix that may belong to a drive without GPS, or null when this check ends the series. */
    fun rideFix(fix: SeenFix, lat: Double, lon: Double): NonGpsRide.Fix? =
        if (fix.old || fix.gps || fix.accuracyM == null || fix.speedMps == null) null else NonGpsRide.Fix(lat, lon, fix.timeMs, fix.accuracyM, fix.speedMps)

    /** A2-3 + GW2: is the continuous GPS on until the next check? [allowed]: this caller can keep it, and the setting is on. */
    fun continuousGps(state: MovementState, rideWithoutGps: Boolean, allowed: Boolean): Boolean = allowed && (state == MovementState.VEHICLE || rideWithoutGps)
}

/**
 * OC2: the accelerometer as the alarm sees it: one look of two seconds, not a sensor that is always on. One still look proves nothing (a red
 * light): the phone counts as still only when the looks have all been still for the same delay as in the service.
 */
object SampledMotion {
    /** Since when every look was still; 0 = the last one saw a movement. */
    fun stillSince(previousMs: Long, movedNow: Boolean, nowMs: Long): Long = if (movedNow) 0L else if (previousMs in 1L..nowMs) previousMs else nowMs

    fun moving(stillSinceMs: Long, nowMs: Long, stillAfterMs: Long): Boolean = stillSinceMs <= 0L || nowMs - stillSinceMs <= stillAfterMs

    /** Looks (at most two seconds), remembers, answers. */
    suspend fun look(context: Context): Boolean {
        val moved = MovementDetector.sampleMotion(context)
        val now = System.currentTimeMillis()
        val since = stillSince(SecureStore.loadSampledStillSince(context), moved, now)
        SecureStore.saveSampledStillSince(context, since)
        return moving(since, now, SecureStore.loadStillAfterMs(context))
    }
}
