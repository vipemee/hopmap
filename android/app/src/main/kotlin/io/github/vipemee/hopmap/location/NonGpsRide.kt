package io.github.vipemee.hopmap.location

/**
 * GW2 (pure, unit-tested): the GPS gives nothing, but precise non-GPS fixes follow each other like a drive. That is only a reason to try
 * harder for a GPS fix (continuous GPS, checks close together): these fixes are never stored in the clean trace, shown or sent, and they
 * change neither the movement state nor "still since". One isolated fix never counts (a false place hundreds of km away with a "3 m"
 * accuracy was seen): what counts is a LEG between two successive fixes whose distance, time and reported speed agree on a drive.
 * The state lives in memory; when the alarm records alone also on the phone, encrypted (GW4: Android may end the app between two alarms).
 */
object NonGpsRide {
    class Fix(val lat: Double, val lon: Double, val timeMs: Long, val accM: Float, val speedMps: Float)

    class Params(
        /** Legs needed; 0 = off. */
        val minLegs: Int,
        val maxAccM: Float,
        /** Driving speed (m/s). */
        val minSpeedMps: Float,
        /** A leg faster than this (m/s) is a jump. */
        val maxSpeedMps: Float,
        /** Two fixes further apart in time than this (ms) are not successive. */
        val maxGapMs: Long,
    )

    /**
     * GW4: does the alarm, when it records alone, look again soon? It has no motion sensor and no open GPS, so it does not wait for the whole
     * series: one driving leg is enough, or the FIRST fix with a driving speed (one early look only: a false speed that stays costs no more).
     */
    fun closer(before: State, now: State, p: Params): Boolean {
        fun drives(s: State) = (s.last?.speedMps ?: 0f) >= p.minSpeedMps
        return p.minLegs > 0 && (now.legs > 0 || drives(now) && !drives(before))
    }

    /** What the alarm keeps between two checks. It holds positions: stored encrypted only, and gone with the trace. */
    class Kept(val state: State, val close: Boolean)

    fun toJson(k: Kept): String? = k.state.last?.let {
        org.json.JSONObject().put("lat", it.lat).put("lon", it.lon).put("t", it.timeMs).put("acc", it.accM.toDouble()).put("v", it.speedMps.toDouble())
            .put("legs", k.state.legs).put("close", k.close).toString()
    }

    fun fromJson(s: String?): Kept? = if (s.isNullOrEmpty()) null else try {
        val o = org.json.JSONObject(s)
        val f = Fix(o.getDouble("lat"), o.getDouble("lon"), o.getLong("t"), o.getDouble("acc").toFloat(), o.getDouble("v").toFloat())
        Kept(State(f, o.getInt("legs")), o.optBoolean("close"))
    } catch (e: org.json.JSONException) { null }

    class State(val last: Fix? = null, val legs: Int = 0) {
        fun active(p: Params) = p.minLegs > 0 && legs >= p.minLegs
    }

    /** [fix] null = this check gave a usable GPS fix, or no precise non-GPS fix: the series ends. */
    fun advance(st: State, fix: Fix?, p: Params): State {
        if (p.minLegs <= 0 || fix == null || fix.accM <= 0f || fix.accM > p.maxAccM) return State()
        val a = st.last ?: return State(fix)
        val dt = fix.timeMs - a.timeMs
        if (dt <= 0L) return st
        if (dt > p.maxGapMs) return State(fix)
        val d = PositionAcceptance.distanceM(PositionAcceptance.Fix(a.lat, a.lon, a.timeMs, a.accM, false), PositionAcceptance.Fix(fix.lat, fix.lon, fix.timeMs, fix.accM, false))
        val mps = d / (dt / 1000.0)
        val reported = maxOf(a.speedMps, fix.speedMps)
        val apart = d > a.accM + fix.accM
        return when {
            apart && mps > p.maxSpeedMps -> State(fix) // a jump: start again from here
            apart && mps >= p.minSpeedMps && reported >= p.minSpeedMps && mps <= 2.0 * reported -> State(fix, minOf(st.legs + 1, p.minLegs + 1))
            else -> State(fix, maxOf(st.legs - 1, 0)) // a red light or a slow stretch takes one leg back
        }
    }
}
