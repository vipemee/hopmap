package io.github.vipemee.hopmap.days

import io.github.vipemee.hopmap.util.Geo
import kotlin.math.max

/** GT: the straight direction to one target, which may move. Pure, unit-tested; every reference value is a parameter read from the settings. */
object Direction {

    class State(val distanceM: Double, val bearingDeg: Double, val arrived: Boolean)

    /**
     * Arrived within max([arriveM], the accuracy). Never final: the direction comes back beyond [leaveM] (never less than the arrival
     * distance), so that it does not flicker at the edge and follows a target that moves away.
     */
    fun of(lat: Double, lon: Double, accM: Double, target: ReturnPath.P, wasArrived: Boolean, arriveM: Double, leaveM: Double): State {
        val d = Geo.distanceM(lat, lon, target.lat, target.lon)
        val near = max(arriveM, accM)
        return State(d, ReturnPath.bearingDeg(lat, lon, target.lat, target.lon), d <= if (wasArrived) max(leaveM, near) else near)
    }

    /** Where to turn, in eight words. */
    enum class Turn { AHEAD, AHEAD_RIGHT, RIGHT, BEHIND_RIGHT, BEHIND, BEHIND_LEFT, LEFT, AHEAD_LEFT }

    /** [relativeDeg]: the angle to turn, positive = right (see [ReturnPath.relativeDeg]). */
    fun turn(relativeDeg: Double): Turn = Turn.values()[Math.floorMod(Math.round(relativeDeg / 45.0).toInt(), 8)]

    /** The distance as it is spoken: round figures, so that GPS jitter is no news. */
    fun spokenM(m: Double): Long {
        val step = if (m < 100) 10L else if (m < 1000) 50L else 100L
        return max(step, Math.round(m / step) * step)
    }
}

/** GT: what is said aloud: only what changed, and not more often than every [everyMs], except for what cannot wait (arrived, target gone) and what comes after it. */
class SpokenPace(private val everyMs: Long) {
    private var last: String? = null
    private var at = 0L
    private var lastUrgent = false

    /** The text to say now, or null. */
    fun next(text: String, nowMs: Long, urgent: Boolean = false): String? {
        if (text == last || (!urgent && !lastUrgent && last != null && nowMs - at < everyMs)) return null
        last = text
        at = nowMs
        lastUrgent = urgent
        return text
    }
}
