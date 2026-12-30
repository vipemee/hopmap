package io.github.vipemee.hopmap.days

/**
 * D6-1: every reference value of the activity guess. They are SETTINGS (AGENTS.md rule, Advanced, with Reset):
 * [io.github.vipemee.hopmap.auth.SecureStore.loadGuessParams] reads them; the defaults below are only the defaults.
 */
class GuessParams(
    /** Typical speed (km/h) up to which a trip on foot is a walk. */
    val walkMaxKmh: Double = 6.5,
    /** Without step data: typical speed up to which a fast pace is taken for a run rather than a bike (km/h). */
    val runMaxKmh: Double = 11.0,
    /** With step data: above this typical speed the steps cannot come from the feet (km/h). */
    val footMaxKmh: Double = 16.0,
    /** Typical speed above which a trip is a vehicle, not a bike (km/h). */
    val bikeMaxKmh: Double = 30.0,
    /** Fast speed (95th percentile) above which a trip is a vehicle, whatever the typical speed (km/h). */
    val vehicleFastKmh: Double = 40.0,
    /** Steps per second from which the movement is on foot. */
    val stepsFootPerS: Double = 0.8,
    /** Steps per second below which there are no steps (a bike, a car); between the two nothing is concluded. */
    val stepsNonePerS: Double = 0.3,
    /** Steps per second from which a foot pace is a run. */
    val stepsRunPerS: Double = 2.3,
    /** Seconds of moving time with step data needed before the steps count as evidence. */
    val stepsMinS: Long = 60,
    /** A trip with less moving time than this gets a low confidence (s). */
    val minMovingS: Long = 60,
    /** F4: without steps (a counter that reads 0 on a walking phone), a foot-pace trip is a bike only from this typical speed (km/h); below it is a walk. */
    val bikeNoStepsMinKmh: Double = 8.0,
    /** F4: a segment implying more than this (km/h) is a GPS jump: it is dropped from the distance and the speed percentiles. */
    val spikeKmh: Double = 360.0,
    /** F4: an out-and-back excursion of a walk (two legs at least this long (m), at least [spikeLegMinKmh], the straight line is at most [spikeReturn] of the path through the point) is a GPS glitch and is dropped. */
    val spikeLegM: Double = 100.0,
    val spikeLegMinKmh: Double = 10.8,
    val spikeReturn: Double = 0.5,
    /** F4: confidence taken off a walk, run or bike guess when the phone gave no step data (unknown, not "no steps"). */
    val stepsUnknownPenalty: Double = 0.05,
    /** R4: a step reading counts for the time since the previous reading, up to this long (s); a longer one only for the last interval. */
    val stepsSpanS: Long = 300,
) {
    /** Changes whenever a setting changes: stored with the guess so that a stale guess can be recomputed. */
    fun fingerprint(): Int = listOf(walkMaxKmh, runMaxKmh, footMaxKmh, bikeMaxKmh, vehicleFastKmh, stepsFootPerS, stepsNonePerS, stepsRunPerS, stepsMinS, minMovingS, bikeNoStepsMinKmh, spikeKmh, spikeLegM, spikeLegMinKmh, spikeReturn, stepsUnknownPenalty, stepsSpanS, ActivityGuess.RULES).hashCode()
}

/** What the guess looks at for one trip. Nothing here is a coordinate. */
class TripEvidence(
    val p50Kmh: Double,
    val p95Kmh: Double,
    val movingS: Long,
    /** Share (0..1) of the moving time whose stored movement state was "vehicle"; null if unknown. */
    val vehicleShare: Double?,
    /** Steps per second of moving time; null when the phone has no usable step data for this trip. */
    val stepRate: Double?,
    val hasGap: Boolean,
)

class Guess(val mode: String, val confidence: Double)

/**
 * D6-1: walk, run, bike or vehicle for one trip, with a confidence (0 to 1). Pure, unit-tested.
 *
 * The speed percentiles decide first; they work without steps. The step rate is EXTRA evidence, used only when the
 * phone has step data: steps at a foot pace say walk or run, no steps at a bike pace say bike (or vehicle). The stored
 * movement state (share of "vehicle") breaks ties in a traffic jam. Never claims more than known: "vehicle" stays one
 * class, and a trip that is only a few seconds long, or has a gap, gets a lower confidence. A train, a bus or a tram
 * are all "vehicle" here; the owner can say which.
 */
object ActivityGuess {

    /** Raised when the RULES below change (not only the settings): it is part of the fingerprint, so stored guesses are made again. */
    const val RULES = 3 // 3: R4, a bike the phone saw as a vehicle, right next to a vehicle trip

    private fun r2(v: Double) = Math.round(v * 100) / 100.0

    fun guess(e: TripEvidence, p: GuessParams): Guess {
        val steps = e.stepRate
        val noSteps = steps != null && steps < p.stepsNonePerS
        val onFoot = steps != null && steps >= p.stepsFootPerS && e.p50Kmh <= p.footMaxKmh && e.p95Kmh < p.vehicleFastKmh
        val vehicleState = (e.vehicleShare ?: 0.0) >= 0.5
        var mode: String
        var c: Double
        when {
            onFoot -> {
                val runPace = e.p50Kmh > p.walkMaxKmh || (steps!! >= p.stepsRunPerS && e.p50Kmh >= p.walkMaxKmh - 1.0)
                if (runPace) {
                    mode = "run"
                    c = if (e.p50Kmh > p.walkMaxKmh && steps!! >= p.stepsRunPerS) 0.85 else 0.7
                } else {
                    mode = "walk"
                    c = if (steps!! < p.stepsRunPerS) 0.9 else 0.7
                }
            }
            e.p95Kmh >= p.vehicleFastKmh || e.p50Kmh >= p.bikeMaxKmh -> {
                mode = "vehicle"
                c = if (noSteps || vehicleState) 0.9 else 0.8
            }
            e.p50Kmh < p.walkMaxKmh -> when {
                noSteps && vehicleState -> { mode = "vehicle"; c = 0.75 } // a crawl in a traffic jam
                noSteps -> if (e.p50Kmh >= p.bikeNoStepsMinKmh) { mode = "bike"; c = 0.55 } else { mode = "walk"; c = 0.4 } // F4: 8 km/h, was 4.5: a brisk walk is not a bike
                vehicleState -> { mode = "vehicle"; c = 0.6 }
                else -> { mode = "walk"; c = if (e.p50Kmh < 2.0) 0.6 else 0.8 }
            }
            noSteps -> { mode = "bike"; c = bikeConfidence(e.p50Kmh, p).coerceAtLeast(0.7) } // moving, but not on foot
            // OF-A4: no step data, but the phone itself saw a vehicle for most of the time: a slow ride (traffic, a village), not a run.
            // Only in the run band: from runMaxKmh on a bike is seen as a "vehicle" too, so the state proves nothing there.
            vehicleState && e.p50Kmh < p.runMaxKmh -> { mode = "vehicle"; c = 0.6 }
            e.p50Kmh < p.runMaxKmh -> { mode = "run"; c = 0.45 } // a fast foot pace, or a slow bike: speed alone cannot tell
            else -> { mode = "bike"; c = bikeConfidence(e.p50Kmh, p) }
        }
        if (steps == null && mode != "vehicle") c -= p.stepsUnknownPenalty // F4: no step data: less sure
        if (e.hasGap) c -= 0.1
        if (e.movingS < p.minMovingS) c = Math.min(c, 0.4)
        return Guess(mode, r2(c.coerceIn(0.05, 0.95)))
    }

    /**
     * OF-A4: a "run" guessed from the speed alone (no step data) that touches a vehicle trip, without a stay or more than [tolMs]
     * between them, is the slow end of that ride: people do not run straight out of a moving car. The owner's correction of the
     * neighbour counts; a trip the owner corrected is left alone (its guess is only a guess behind the correction).
     *
     * R4, the owner's rule (2026-12-30): a bike ride within [tolMs] (5 minutes) before or after a car trip does not stay a bike, it becomes a
     * "vehicle": a car in town has the speeds of a bike. The state of the phone cannot tell the two apart (a bike is seen as a vehicle too),
     * so a real bike ride right next to a car trip changes as well; this is wanted, and the owner's correction of the trip wins. Zero steps
     * are no objection (a bike has none either). It stays a bike with real steps, when the phone saw a vehicle for less than half of the
     * time, with a stay between the two, or next to a walk.
     */
    fun nextToVehicle(trips: List<Trip>, stays: List<Stay>, tolMs: Long, stepsNonePerS: Double = GuessParams().stepsNonePerS): List<Trip> {
        val s = trips.sortedBy { it.start }
        fun touches(a: Trip, b: Trip) = b.start - a.end in 0..tolMs && stays.none { it.start < b.start && it.end > a.end }
        return s.mapIndexed { i, t ->
            val weak = (t.modeGuess == "run" && t.stepRate == null) ||
                (t.modeGuess == "bike" && (t.vehicleShare ?: 0.0) >= 0.5 && (t.stepRate ?: 0.0) < stepsNonePerS)
            if (t.gapOnly || t.modeUser != null || !weak) return@mapIndexed t
            val before = s.getOrNull(i - 1)?.takeIf { !it.gapOnly && it.mode == "vehicle" && touches(it, t) }
            val after = s.getOrNull(i + 1)?.takeIf { !it.gapOnly && it.mode == "vehicle" && touches(t, it) }
            if (before == null && after == null) t else t.withGuess("vehicle", 0.5, t.guessFp ?: 0)
        }
    }

    /** About 0.55 at the foot-bike border, 0.8 at 14 to 20 km/h, falling to 0.5 where the bike meets the car. */
    private fun bikeConfidence(p50: Double, p: GuessParams): Double = when {
        p50 < 14.0 -> 0.55
        p50 <= 20.0 -> 0.8
        p50 >= p.bikeMaxKmh -> 0.5
        else -> 0.8 - 0.3 * (p50 - 20.0) / (p.bikeMaxKmh - 20.0).coerceAtLeast(1.0)
    }

    /** Evidence rebuilt from a STORED trip (no trace needed): a trip built before D6 only knows its old mode. */
    fun evidenceOf(t: Trip): TripEvidence = TripEvidence(
        t.p50Kmh, t.p95Kmh, t.movingS,
        t.vehicleShare ?: when (t.modeGuess) { "vehicle" -> 1.0; "walk" -> 0.0; else -> null },
        t.stepRate, t.partial,
    )

    /** The same trip with a fresh guess (the correction `mode_user` is kept). */
    fun reguess(t: Trip, p: GuessParams): Trip {
        if (t.gapOnly) return t
        val g = guess(evidenceOf(t), p)
        return t.withGuess(g.mode, g.confidence, p.fingerprint())
    }
}
