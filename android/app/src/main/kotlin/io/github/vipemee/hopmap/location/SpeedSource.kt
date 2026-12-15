package io.github.vipemee.hopmap.location

/**
 * MV9 (pure): which fixes may speak about ground speed. Fused and network fixes often carry a speed that is a spike (69, 80 and
 * 318 m/s with a 3-5 m accuracy in the 2026-12-15 log) or a smoothed guess; only a GPS fix's doppler speed is evidence.
 * A provider that is not known (old points) is left alone.
 */
object SpeedSource {
    fun trusted(provider: String?): Boolean = provider == null || provider == "gps"
}
