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
)

/** B2-1: what the last [MovementStateMachine.evaluate] looked at (no coordinates), for the log and the event detail. */
class MovementDecision(
    val speedMps: Float?, val speedAccM: Float?, val speedProvider: String?, val speedUsed: String,
    val impliedMps: Float?, val impliedPairs: Int, val impliedSpanMs: Long, val gapMps: Float?,
    val holdAgeS: Long?, val hits: Int, val steps: Long?, val candidate: String, val moving: Boolean,
) {
    fun describe(): String {
        fun f(v: Float?) = if (v == null) "-" else String.format(java.util.Locale.US, "%.1f", v)
        return "gps_speed=${f(speedMps)}@${speedProvider ?: "-"}/${speedAccM?.let { Math.round(it) } ?: "-"}m(${speedUsed}) implied=${f(impliedMps)}(${impliedPairs}p,${impliedSpanMs / 1000}s) " +
            "gap=${f(gapMps)} hold_age=${holdAgeS?.let { "${it}s" } ?: "-"} hits=$hits cand=$candidate steps=${steps ?: "-"} moving=$moving"
    }
}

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
) {
    /** B2-1: set by every [evaluate]. */
    var lastDecision: MovementDecision? = null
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
    ): MovementState {
        val fresh = if (speedMps != null && speedMps >= 0f && speedAgeMs <= speedMaxAgeMs) speedMps else null
        // B2-2: a vehicle-level reading counts only from a good GPS fix and only when confirmed; anything else is
        // "no usable speed" (it neither upgrades nor arms the hold). A slow reading is always usable and breaks a run of hits.
        var speedUsed = if (fresh == null) "none" else "used"
        val speed: Float? = when {
            fresh == null -> null
            gate == null || fresh < vehicleSpeedMps -> { if (gate != null) vehicleHits = 0; fresh }
            else -> {
                val qualifies = (!gate.gpsOnly || speedProvider == "gps") && speedAccM != null && speedAccM > 0f && speedAccM <= gate.maxAccM
                val impliedAgrees = impliedSpeedMps != null && impliedPairs >= impliedMinPairs && impliedSpeedMps >= vehicleSpeedMps &&
                    (gate.impliedMinSpanMs <= 0L || impliedSpanMs >= gate.impliedMinSpanMs)
                if (!qualifies) { speedUsed = "ignored:not_good_gps"; null }
                else {
                    vehicleHits = if (lastHitAtMs > 0L && nowMs - lastHitAtMs in 0..gate.confirmWindowMs) vehicleHits + 1 else 1
                    lastHitAtMs = nowMs
                    if (vehicleHits >= gate.confirmFixes || impliedAgrees) { speedUsed = "confirmed"; fresh } else { speedUsed = "unconfirmed"; null }
                }
            }
        }
        fun note(c: String, impliedUsed: Float?) {
            lastDecision = MovementDecision(
                speedMps = fresh ?: speedMps, speedAccM = speedAccM, speedProvider = speedProvider, speedUsed = speedUsed,
                impliedMps = impliedSpeedMps, impliedPairs = impliedPairs, impliedSpanMs = impliedSpanMs, gapMps = gapSpeedMps,
                holdAgeS = if (lastVehicleSpeedAtMs > 0L) (nowMs - lastVehicleSpeedAtMs) / 1000 else null,
                hits = vehicleHits, steps = stepsDelta, candidate = c, moving = moving,
            )
        }
        if (speed != null && speed >= vehicleSpeedMps) lastVehicleSpeedAtMs = nowMs
        // F11: average speed over a gap (GPS lost, then a good fix again) at vehicle level: the
        // ride is already sustained, so the upgrade is immediate. It never downgrades.
        if (gapSpeedMps != null && gapSpeedMps >= vehicleSpeedMps) {
            lastVehicleSpeedAtMs = nowMs
            if (state != MovementState.VEHICLE) {
                state = MovementState.VEHICLE
                candidate = null
                candidateSinceMs = 0L
                note("gap_speed", null)
                return state
            }
        }
        // F11: speed between successive good fixes. Trusted only with enough pairs.
        val implied = if (impliedSpeedMps != null && impliedPairs >= impliedMinPairs) impliedSpeedMps else null
        val impliedVehicleOk = implied != null && implied >= vehicleSpeedMps && (gate == null || gate.impliedMinSpanMs <= 0L || impliedSpanMs >= gate.impliedMinSpanMs)
        if (speed == null && impliedVehicleOk) lastVehicleSpeedAtMs = nowMs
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
        val vehicleHeld = speed == null && vehicleHoldMs > 0 && lastVehicleSpeedAtMs > 0 &&
            nowMs - lastVehicleSpeedAtMs in 0..vehicleHoldMs
        val cand = when {
            vehicleHeld -> MovementState.VEHICLE
            speed != null && speed >= vehicleSpeedMps -> MovementState.VEHICLE
            // F11 cross-check: a GPS speed reading that the fixes do not confirm (jitter) is noise.
            speed != null && speed >= walkingSpeedMps && implied != null && implied < walkingSpeedMps -> MovementState.STOPPED
            speed != null && speed >= walkingSpeedMps -> MovementState.WALKING
            // ...and a zero speed while the fixes clearly travel is a stale reading.
            speed != null && impliedVehicleOk -> MovementState.VEHICLE
            // Fresh GPS speed below the walking threshold = not moving over ground;
            // the accelerometer cannot veto it (micro-vibrations of a still phone).
            speed != null -> MovementState.STOPPED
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
            moving -> MovementState.WALKING
            else -> MovementState.STOPPED
        }
        note(cand.label + (if (vehicleHeld) "(held)" else ""), null)
        if (cand == state) {
            candidate = null
            candidateSinceMs = 0L
            return state
        }
        if (candidate != cand) {
            candidate = cand
            candidateSinceMs = nowMs
        }
        // Asymmetric confirmation time: fast up, slow down.
        val required = if (cand.ordinal > state.ordinal) upgradeConfirmMs else downgradeAfterMs
        if (nowMs - candidateSinceMs >= required) {
            state = cand
            candidate = null
            candidateSinceMs = 0L
        }
        return state
    }
}
