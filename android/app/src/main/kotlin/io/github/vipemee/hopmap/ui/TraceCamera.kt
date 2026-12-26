package io.github.vipemee.hopmap.ui

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.tan

/**
 * U9, OF-C3: who may move the map camera, and when. The Map asks [allows] before EVERY camera move.
 *
 * - Trace mode: the trace is fitted once per opening ([Move.FIT_TRACE]); after that only the user moves the camera. The own
 *   position never does, and it never uses up the fit: that was the fault of beta37 and beta38 (the last known position is
 *   drawn a few milliseconds after the screen opens, before the trace is loaded, and it was fitted instead of the trace).
 * - Live mode: the camera follows the own position until the user moves the map.
 *
 * Pure, unit-tested; changed on the main thread only ([inTrace] is also read by the background jobs).
 */
class TraceCamera {
    enum class Move { FIT_TRACE, FOLLOW_OWN, USER_ASKED }

    @Volatile var inTrace = false
        private set

    /** The trace of this opening has not been shown whole yet. */
    var fitPending = false
        private set
    private var userMoved = false

    fun openTrace() { inTrace = true; fitPending = true; userMoved = false }
    fun openLive() { inTrace = false; fitPending = false; userMoved = false }

    /** True for the first gesture since the last opening or fit. */
    fun userGesture(): Boolean = !userMoved.also { userMoved = true }

    fun allows(move: Move): Boolean = when (move) {
        Move.FIT_TRACE -> inTrace && fitPending
        Move.FOLLOW_OWN -> !inTrace && !userMoved
        Move.USER_ASKED -> { userMoved = true; true }
    }

    /** The camera shows the whole trace now. */
    fun fitted() { fitPending = false; userMoved = false }
}

/** OF-C3: the camera that shows a box of the map inside the free part of the screen. Pure Mercator arithmetic, no map needed. */
object TraceFit {
    class Camera(val lat: Double, val lon: Double, val zoom: Double)

    /** MapLibre Native: the world is 512 density-independent pixels wide at zoom 0 (util::tileSize_D). */
    private const val WORLD_DP = 512.0
    private const val MIN_FREE_DP = 80.0

    /**
     * [lat], [lon] centre of the box, [latHalf], [lonHalf] half its size (degrees). [width], [height] of the map, [freeTop] and
     * [freeBottom] the y between which nothing covers it, [margin] kept free around the box: all in density-independent pixels.
     * Null when the map has no size yet: the caller must wait, a fit computed then would be nonsense.
     */
    fun camera(
        lat: Double, lon: Double, latHalf: Double, lonHalf: Double, width: Double, height: Double,
        freeTop: Double, freeBottom: Double, margin: Double, maxZoom: Double = 18.0,
    ): Camera? {
        if (width <= 0.0 || height <= 0.0) return null
        val yN = mercY(lat + latHalf); val yS = mercY(lat - latHalf)
        val boxW = max(2 * abs(lonHalf) / 360.0, 1e-12)
        val boxH = max(yS - yN, 1e-12)
        val freeW = max(width - 2 * margin, MIN_FREE_DP)
        val freeH = max(freeBottom - freeTop - 2 * margin, MIN_FREE_DP)
        val zoom = min(log2(freeW / (boxW * WORLD_DP)), log2(freeH / (boxH * WORLD_DP))).coerceIn(0.0, maxZoom)
        // The box goes to the middle of the free part, not of the map: the camera centre is that much lower or higher.
        val down = height / 2 - (freeTop + freeBottom) / 2
        val y = (yN + yS) / 2 + down / (WORLD_DP * 2.0.pow(zoom))
        return Camera(latOf(y), lon, zoom)
    }

    /** Position on the map view (dp) of a point under [c]; for the tests and for the check in the log. */
    fun screen(c: Camera, lat: Double, lon: Double, width: Double, height: Double): DoubleArray {
        val s = WORLD_DP * 2.0.pow(c.zoom)
        return doubleArrayOf(width / 2 + (lon - c.lon) / 360.0 * s, height / 2 + (mercY(lat) - mercY(c.lat)) * s)
    }

    /** 0 at the north edge of the Mercator world, 1 at the south edge. */
    private fun mercY(lat: Double): Double {
        val r = Math.toRadians(lat.coerceIn(-85.0511, 85.0511))
        return (1 - ln(tan(r) + 1 / cos(r)) / PI) / 2
    }

    private fun latOf(y: Double): Double = Math.toDegrees(2 * atan(exp(PI * (1 - 2 * y.coerceIn(0.0, 1.0)))) - PI / 2)
}
