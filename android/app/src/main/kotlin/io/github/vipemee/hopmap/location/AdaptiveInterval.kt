package io.github.vipemee.hopmap.location

/**
 * How often a position is taken (ADR 10, simplified by the owner's request OF-B1/B2 of 2026-12-26): ONE target delay per
 * movement state (see [MovementStateMachine]), no range and no random draw. Two ready-made modes, [Mode.ACCURATE] and
 * [Mode.ECO], set the three targets at once; any other combination (Advanced settings) is [Mode.CUSTOM].
 */
object AdaptiveInterval {

    /** The target delays (ms), settings of the user. */
    data class Targets(val vehicleMs: Long, val walkingMs: Long, val stoppedMs: Long) {
        fun of(state: MovementState): Long = when (state) {
            MovementState.VEHICLE -> vehicleMs
            MovementState.WALKING -> walkingMs
            MovementState.STOPPED -> stoppedMs
        }
    }

    enum class Mode { ACCURATE, ECO, CUSTOM }

    val ACCURATE = Targets(vehicleMs = 15_000L, walkingMs = 60_000L, stoppedMs = 15 * 60_000L)
    val ECO = Targets(vehicleMs = 2 * 60_000L, walkingMs = 5 * 60_000L, stoppedMs = 60 * 60_000L)

    /** Shortest and longest target accepted from the settings screen. */
    const val MIN_MS = 5_000L
    const val MAX_MS = 6 * 3_600_000L

    fun modeOf(t: Targets): Mode = when (t) { ACCURATE -> Mode.ACCURATE; ECO -> Mode.ECO; else -> Mode.CUSTOM }

    /** OD-1: status renewal while still, default 5 minutes. */
    const val DEFAULT_STATUS_HEARTBEAT_MS = 5 * 60_000L

    /**
     * The ranges (min, max in ms) that could be chosen until beta37, in the order of the stored index. Kept only to carry an
     * old choice over ([fromOldPresets], [middleOf]); nothing new is stored as an index.
     */
    val OLD_PRESETS: List<Pair<Long, Long>> = listOf(
        15_000L to 30_000L, 30_000L to 60_000L, 60_000L to 120_000L, 120_000L to 300_000L,
        300_000L to 900_000L, 900_000L to 1_800_000L, 300_000L to 300_000L,
    )
    const val OLD_DEFAULT_VEHICLE = 0
    const val OLD_DEFAULT_WALKING = 2
    const val OLD_DEFAULT_STOPPED = 4

    /** The middle of an old range: the same average pace as before. */
    fun middleOf(idx: Int): Long = OLD_PRESETS[idx.coerceIn(OLD_PRESETS.indices)].let { (it.first + it.second) / 2 }

    /**
     * The targets of an install that has no targets yet. A state left on its old default takes the Accurate value; a range the
     * user had picked keeps its average pace (so the choice is not lost: the screen then says "Custom").
     */
    fun fromOldPresets(vehicleIdx: Int, walkingIdx: Int, stoppedIdx: Int): Targets = Targets(
        vehicleMs = if (vehicleIdx == OLD_DEFAULT_VEHICLE) ACCURATE.vehicleMs else middleOf(vehicleIdx),
        walkingMs = if (walkingIdx == OLD_DEFAULT_WALKING) ACCURATE.walkingMs else middleOf(walkingIdx),
        stoppedMs = if (stoppedIdx == OLD_DEFAULT_STOPPED) ACCURATE.stoppedMs else middleOf(stoppedIdx),
    )

    /** Delay before the next cycle. */
    fun next(state: MovementState, targets: Targets = ACCURATE): Long = targets.of(state)

    /**
     * A2-2: the state whose interval schedules the next cycle. While an UPGRADE is pending
     * (candidate faster than the confirmed state, e.g. a trip starting), the next fix comes at
     * the candidate's pace, so the move is confirmed within a minute or two instead of after a
     * whole stopped interval. A pending downgrade keeps the current, faster pace.
     */
    fun effectiveState(state: MovementState, candidate: MovementState?): MovementState =
        if (candidate != null && candidate.ordinal > state.ordinal) candidate else state

    /** Runtime variant: targets read from the user settings (AGENTS.md rule), candidate-aware. */
    fun next(context: android.content.Context, state: MovementState, targets: Targets): Long {
        val candidate = io.github.vipemee.hopmap.auth.SecureStore.loadMovementCandidate(context)?.let { MovementState.fromLabel(it) }
        val effective = effectiveState(state, candidate)
        val planned = NextCycle.capFor(context, state, next(effective, targets)) // F6/F7: a seen displacement or a coarse cycle asks for an earlier look
        return AfterTripWatch.capFor(context, effective, planned, targets.vehicleMs) // AT1
    }

    /**
     * Next delay before a stopped HEARTBEAT: the shared position's datetime is re-published without a GPS fix. Only used when
     * the batched upload is switched off (Debug); it follows the ONE sharing delay (OF-B3).
     */
    fun heartbeatNext(context: android.content.Context): Long = io.github.vipemee.hopmap.auth.SecureStore.loadFixedUploadIntervalMs(context)
}
