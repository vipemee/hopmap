package io.github.vipemee.hopmap.days

/**
 * MV3: WHEN the parking detection runs. It used to run once, at the cycle where the state became "walking", on whatever fix that
 * cycle had (often a rejected network fix: no walking point stored, nothing found, never retried). Now a drive that has just ended
 * leaves a PENDING mark and the detection runs at the first ACCEPTED walking point, or once the state has been "stopped" for
 * [ParkingParams.stoppedConfirmS]; a failed run is repeated a few times, not at every cycle. Pure and unit-tested; every value is a setting.
 */
object ParkingTrigger {

    /** What is persisted between two cycles. */
    class State(val pendingSinceMs: Long = 0L, val runs: Int = 0, val lastRunMs: Long = 0L)

    class Decision(val state: State, val run: Boolean)

    /**
     * @param prev / now        the movement labels of the previous and of this cycle ("vehicle", "walking", "stopped")
     * @param acceptedNow       this cycle stored an accepted fix
     * @param minRunGapMs       two runs are at least this far apart
     * @param maxRuns           a pending mark gives up after this many runs
     */
    fun decide(st: State, prev: String, now: String, acceptedNow: Boolean, nowMs: Long, p: ParkingParams, minRunGapMs: Long = 120_000L, maxRuns: Int = 3): Decision {
        var s = st
        if (now == "vehicle") return Decision(State(), false) // the drive goes on: nothing is pending
        if (prev == "vehicle") s = State(pendingSinceMs = nowMs) // the drive may just have ended
        if (s.pendingSinceMs <= 0L) return Decision(s, false)
        if (nowMs - s.pendingSinceMs > p.lookbackMin * 60_000L || s.runs >= maxRuns) return Decision(State(), false)
        val ready = acceptedNow && (now == "walking" || (now == "stopped" && p.stoppedConfirmS > 0 && nowMs - s.pendingSinceMs >= p.stoppedConfirmS * 1000L))
        if (!ready || (s.lastRunMs > 0L && nowMs - s.lastRunMs < minRunGapMs)) return Decision(s, false)
        return Decision(State(s.pendingSinceMs, s.runs + 1, nowMs), true)
    }

    /** A run that recorded a parking ends the pending mark. */
    fun recorded(): State = State()
}
