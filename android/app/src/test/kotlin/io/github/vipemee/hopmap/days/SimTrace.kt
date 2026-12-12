package io.github.vipemee.hopmap.days

/** Builds a synthetic trace piece by piece (invented coordinates); the cursor moves north at the given speed. */
/** Builds a trace piece by piece; the cursor moves north at the given speed. */
internal class Sim(startIso: String, var lat: Double = 10.0, var lon: Double = -30.0) {
    var t: Long = java.time.Instant.parse(startIso).toEpochMilli()
    val fixes = ArrayList<Fix>()
    private var nextGap: String? = null
    private var nextGapMovement: String? = null

    fun add(mv: String?) {
        fixes.add(Fix(t, lat, lon, 8.0, null, mv, nextGap, nextGapMovement))
        nextGap = null; nextGapMovement = null
    }

    fun still(minutes: Int, everyMin: Int = 5) {
        var m = 0
        while (m <= minutes) { add("stopped"); t += everyMin * 60_000L; m += everyMin }
        t -= everyMin * 60_000L
        t += everyMin * 60_000L // next piece starts one step later
    }

    fun move(minutes: Int, kmh: Double, mv: String, stepS: Int = 10) {
        val n = minutes * 60 / stepS
        for (i in 0 until n) {
            t += stepS * 1000L
            lat += kmh / 3.6 * stepS / 111_320.0
            add(mv)
        }
    }

    /** The next point carries an F5 gap reason, [minutes] after the previous one, [metres] farther north. */
    fun gap(minutes: Int, reason: String, metres: Double = 0.0, movement: String? = null) {
        t += minutes * 60_000L
        lat += metres / 111_320.0
        nextGap = reason
        nextGapMovement = movement
    }
}

