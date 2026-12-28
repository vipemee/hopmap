package io.github.vipemee.hopmap.days
import io.github.vipemee.hopmap.util.Geo

import org.json.JSONObject

/**
 * D5: the parking record of docs/DAYS.md section 5. One of the very few places where a coordinate is stored apart
 * from the trace. It lives inside the trace retention and is deleted by "Delete all my trace".
 */
class ParkingRecord(
    /** When the car came to rest (epoch ms); for a manual mark, the moment of the mark. */
    val at: Long,
    val lat: Double,
    val lon: Double,
    /** Accuracy of the fix (m); 0.0 for a manual mark (the owner chose the place). */
    val accM: Double,
    /** Start of the drive that ended here (epoch ms); 0 for a manual mark. */
    val tripStart: Long,
    val manual: Boolean,
) {
    fun toJson(): String = JSONObject().put("v", 1).put("kind", "parking").put("at", at)
        .put("lat", lat).put("lon", lon).put("accM", accM).put("tripStart", tripStart).put("manual", manual).toString()

    companion object {
        /** Null for an unknown version or unreadable text (a reader MUST ignore a record with v above 1). */
        fun fromJson(s: String): ParkingRecord? = try {
            val o = JSONObject(s)
            if (o.optInt("v", 1) > 1 || o.optString("kind", "parking") != "parking") null
            else ParkingRecord(o.getLong("at"), o.getDouble("lat"), o.getDouble("lon"), o.optDouble("accM", 0.0),
                o.optLong("tripStart", 0L), o.optBoolean("manual", false))
        } catch (e: Exception) { null }
    }
}

/**
 * D5-1: every reference value of the detection. They are SETTINGS (AGENTS.md rule):
 * [io.github.vipemee.hopmap.auth.SecureStore.loadParkingParams] reads them; these are only the defaults.
 */
class ParkingParams(
    /**
     * Walking must be seen within this time after the car came to rest (s). The movement state needs about
     * 5 minutes to leave "vehicle", so the default is 10 minutes; a longer wait is a stop, not a parking.
     */
    val walkWithinS: Long = 600,
    /** A drive shorter than this is not a trip by car (s). */
    val minDriveS: Long = 120,
    /** A drive shorter than this is not a trip by car (m). */
    val minDriveM: Double = 300.0,
    /** The car is at rest when the speed between two fixes is below this (km/h). */
    val restKmh: Double = 5.0,
    /** A silence longer than this between the drive and the walk means "not recorded": no parking (s). */
    val hardGapS: Long = 10_800,
    /** Only a fix at least this accurate gives the position (m): the F2 "good fix" setting. */
    val goodAccM: Double = 20.0,
    /** How many records are kept (the latest ones). */
    val keep: Int = 1,
    /** How far back the detection reads the filtered trace when walking starts (minutes). */
    val lookbackMin: Long = 120,
    /**
     * B2-4: a drive is real only when the MEDIAN of its speeds while moving (the speeds above [restKmh]) is at least
     * this (km/h): a state label that said "vehicle" for a walk (about 3 to 5 km/h) is not a drive. 0 = no check.
     */
    val minMedianKmh: Double = 10.0,
    /** MV3: when the walk starts within [nearM] of the rest point, it may follow the rest by this long (s): people sit in the car, make a call. */
    val walkNearS: Long = 3600,
    /** MV3: the distance (m) from the rest point to the walking point below which [walkNearS] applies instead of [walkWithinS]. */
    val nearM: Double = 150.0,
    /**
     * MV3: a F5 gap reason of the kind "the timer or the alarm ran late" (timer_late, service_overdue, alarm_late) is no gap between the drive and the walk
     * when the FILTERED points around it are at most this far apart (s). The filtered trace is thinned in a vehicle, so this is wider than the 120 s that
     * the service itself uses on the raw fixes to decide whether a cycle left a hole.
     */
    val denseGapS: Long = 600,
    /** MV3: a "stopped" point at least this long after the rest time (s) also ends the drive, without a walk; 0 = only a walk does. */
    val stoppedConfirmS: Long = 180,
    /** VE4: a point still labelled "vehicle" that counted this many steps, at a speed up to [footMaxKmh], belongs to the walk after the parking; 0 = off. */
    val walkSteps: Long = 15,
    val footMaxKmh: Double = 9.0,
    /** DS5: a drive that starts within this distance (m) of the parked place takes the car away; 0 = the parking is never removed. */
    val leaveM: Double = 100.0,
    /** DS5: how many times the trace is read after the phone went away from the parked place. */
    val leaveChecks: Int = 3,
    /** DS6: a stretch between two points at least this long (m), at [minMedianKmh] or more and with few steps, is a drive whatever the label; 0 = labels only. */
    val driveLegM: Double = 100.0,
    /** DS5, DS6: "few steps": fewer than this per 100 m (a walk or a run makes 80 to 140). */
    val driveStepsPer100m: Double = 30.0,
)

object ParkingRule {

    /**
     * Looks in [trace] (the FILTERED trace, oldest first) for the latest drive that ended in a parking and returns
     * the record, or null. Pure and unit-tested; it reads no GPS and costs nothing at run time.
     *
     * 1. The drive is the run of consecutive "vehicle" points that ends at the last "vehicle" point L followed by
     *    a "walking" point W. No gap (F5 reason, or a silence over [ParkingParams.hardGapS]) may lie between L and W
     *    (a train that went underground, a phone that was off: nothing proves where the walk began), and none inside
     *    the run (the run starts after the last gap).
     * 2. The drive is real: at least [ParkingParams.minDriveS] and [ParkingParams.minDriveM] along its points, and its
     *    median speed while moving at least [ParkingParams.minMedianKmh] (B2-4: a walk labelled "vehicle" is no drive).
     * 3. The car came to REST at the first point of the trailing stretch of the run whose speeds between points are
     *    all below [ParkingParams.restKmh] (labels lag: "vehicle" is still stored for minutes after the stop).
     *    VE4: a faster stretch at foot speed is walked back over too, when points with steps prove the walk.
     *    A stop in traffic is a stop that the drive resumes from: then the run goes on and L is later.
     * 4. Walking must follow within [ParkingParams.walkWithinS] of the rest time; otherwise it was a stop, not a
     *    parking.
     * 5. The position is a good fix (accuracy at most [ParkingParams.goodAccM]) among the points from the rest point
     *    to L, the earliest first; none = no record (the owner can mark by hand).
     */
    fun find(trace: List<Fix>, p: ParkingParams): ParkingRecord? {
        val fixes = relabelDrives(trace, p)
        val n = fixes.size
        if (n < 2) return null
        // MV3: a late timer or alarm is no gap when the stored fixes around it are dense (the continuous GNSS filled the cycle).
        fun gapBefore(i: Int): Boolean {
            if (i <= 0) return false
            val dtS = (fixes[i].t - fixes[i - 1].t) / 1000
            if (dtS > p.hardGapS) return true
            return hardGap(fixes[i - 1], fixes[i], p)
        }
        // W: the last walking point that follows a vehicle point; L: the vehicle point before it.
        var w = -1
        var l = -1
        var i = n - 1
        var vehicleAfter = false // MV3: a still stop that the drive resumed from is no end of drive
        while (i >= 1 && l < 0) {
            if (fixes[i].movement == "walking" || (p.stoppedConfirmS > 0 && !vehicleAfter && fixes[i].movement == "stopped")) {
                var j = i - 1
                while (j >= 0 && fixes[j].movement != "vehicle" && fixes[j].movement != "walking") j-- // stopped points between
                if (j >= 0 && fixes[j].movement == "vehicle") { w = i; l = j }
            }
            if (fixes[i].movement == "vehicle") vehicleAfter = true
            i--
        }
        if (l < 0 || w < 0) return null
        // The run of vehicle points that ends at L, without crossing a gap.
        var start = l
        while (start > 0 && !gapBefore(start) && fixes[start - 1].movement == "vehicle") start--
        // Real drive.
        var dist = 0.0
        for (k in start + 1..l) dist += Geo.distanceM(fixes[k - 1].lat, fixes[k - 1].lon, fixes[k].lat, fixes[k].lon)
        if ((fixes[l].t - fixes[start].t) / 1000 < p.minDriveS || dist < p.minDriveM) return null
        // Rest point.
        fun kmhInto(k: Int): Double {
            val dt = (fixes[k].t - fixes[k - 1].t) / 1000.0
            return if (dt > 0) Geo.distanceM(fixes[k - 1].lat, fixes[k - 1].lon, fixes[k].lat, fixes[k].lon) / dt * 3.6 else 0.0
        }
        fun walkBack(from: Int): Int { var r = from; while (r > start && kmhInto(r) < p.restKmh) r--; return r }
        var rest = walkBack(l)
        // VE4: the points of a thinned ride rarely carry steps. A stretch at foot speed counts as the walk only as far back as a point
        // with steps; without any (a jam, steps unknown) the rest point stays where it was.
        if (p.walkSteps > 0) {
            var q = rest
            while (q > start) {
                val v = kmhInto(q)
                val st = fixes[q].steps
                if (v >= p.footMaxKmh || (v >= p.restKmh && st != null && st < p.walkSteps)) break
                q--
                if (st != null && st >= p.walkSteps) rest = walkBack(q)
            }
        }
        // B2-4: the drive moved at vehicle level, not at a walking pace behind a wrong label.
        if (p.minMedianKmh > 0.0) {
            val moving = ArrayList<Double>()
            for (k in start + 1..rest) { // not the walk after it
                val dt = (fixes[k].t - fixes[k - 1].t) / 1000.0
                if (dt <= 0) continue
                val kmh = Geo.distanceM(fixes[k - 1].lat, fixes[k - 1].lon, fixes[k].lat, fixes[k].lon) / dt * 3.6
                if (kmh >= p.restKmh) moving.add(kmh)
            }
            moving.sort()
            if (moving.isEmpty() || moving[moving.size / 2] < p.minMedianKmh) return null
        }
        // MV3: the end of the drive is the first walking point after L, or the first stopped point that has lasted [stoppedConfirmS] since the rest.
        var end = -1
        var k = l + 1
        while (k < n) {
            val mv = fixes[k].movement
            if (mv == "walking") { end = k; break }
            if (mv == "stopped" && p.stoppedConfirmS > 0 && (fixes[k].t - fixes[rest].t) / 1000 >= p.stoppedConfirmS) { end = k; break }
            if (mv == "vehicle") break
            k++
        }
        if (end < 0) return null
        for (g in l + 1..end) if (gapBefore(g)) return null
        if (fixes[end].movement == "walking") {
            val near = Geo.distanceM(fixes[rest].lat, fixes[rest].lon, fixes[end].lat, fixes[end].lon) < p.nearM
            val within = if (near) maxOf(p.walkWithinS, p.walkNearS) else p.walkWithinS
            if ((fixes[end].t - fixes[rest].t) / 1000 > within) return null
        }
        for (k in rest..l) {
            val f = fixes[k]
            if (f.acc <= p.goodAccM) return ParkingRecord(fixes[rest].t, f.lat, f.lon, f.acc, fixes[start].t, false)
        }
        return null
    }

    private fun dist(a: Fix, b: Fix) = Geo.distanceM(a.lat, a.lon, b.lat, b.lon)

    /**
     * A gap reason that hides something. DS5: GPS that was lost and came back at the same place (a parked car, a garage) hides nothing: the
     * phone was recording all the time.
     */
    private fun hardGap(a: Fix, b: Fix, p: ParkingParams): Boolean {
        val r = b.gapReason ?: return false
        val dtS = (b.t - a.t) / 1000
        if (r in SOFT_GAPS && dtS <= p.denseGapS) return false
        return !(r == NO_FIX && dist(a, b) < p.nearM)
    }

    private fun kmh(a: Fix, b: Fix): Double { val dt = (b.t - a.t) / 1000.0; return if (dt > 0) dist(a, b) / dt * 3.6 else 0.0 }

    private fun fewSteps(steps: Long, m: Double, p: ParkingParams) = steps < p.driveStepsPer100m * m / 100.0

    /**
     * DS6: the label is the state the phone believed at that moment; a drive it saw late or never is still in the trace. The two ends of a
     * stretch of [ParkingParams.driveLegM] or more, covered at driving speed with known and few steps, are "vehicle", and so are the slower
     * points without steps next to it (the car pulls out, the car parks).
     */
    fun relabelDrives(fixes: List<Fix>, p: ParkingParams): List<Fix> {
        if (p.driveLegM <= 0.0 || fixes.size < 2) return fixes
        val drive = BooleanArray(fixes.size)
        fun open(i: Int) = (fixes[i].t - fixes[i - 1].t) / 1000 <= p.denseGapS && !hardGap(fixes[i - 1], fixes[i], p)
        for (i in 1 until fixes.size) {
            val st = fixes[i].steps ?: continue
            val d = dist(fixes[i - 1], fixes[i])
            if (open(i) && d >= p.driveLegM && d > fixes[i - 1].acc + fixes[i].acc && kmh(fixes[i - 1], fixes[i]) >= maxOf(p.minMedianKmh, p.restKmh) && fewSteps(st, d, p)) {
                drive[i - 1] = true; drive[i] = true
            }
        }
        if (drive.none { it }) return fixes
        fun slowDrive(i: Int): Boolean { // the stretch into i, at more than rest speed without steps
            val d = dist(fixes[i - 1], fixes[i])
            return open(i) && d > fixes[i - 1].acc + fixes[i].acc && kmh(fixes[i - 1], fixes[i]) >= p.restKmh && fewSteps(fixes[i].steps ?: 0L, d, p)
        }
        for (i in 1 until fixes.size) if (drive[i - 1] && !drive[i] && slowDrive(i)) drive[i] = true
        for (i in fixes.size - 1 downTo 1) if (drive[i] && !drive[i - 1] && slowDrive(i)) drive[i - 1] = true
        return fixes.mapIndexed { i, f ->
            if (!drive[i] || f.movement == "vehicle") f
            else Fix(f.t, f.lat, f.lon, f.acc, f.ele, "vehicle", f.gapReason, f.gapMovement, f.steps, f.rejected)
        }
    }

    /**
     * DS5: did the car parked at [rec] leave? True when, after the parking, the trace goes away from within [ParkingParams.leaveM] of it and
     * the first [ParkingParams.minDriveM] are a drive: most of that way at driving speed, few steps in all. A walk to a bus further away, or a
     * way that was not recorded, says nothing about the car. Returns the time it left, or null.
     *
     * The first stretch away from the car is special: at rest the phone measures every 15 minutes, so its duration is mostly waiting. When it
     * is slow it proves nothing by itself, and the drive must follow it; but it must not have been a walk (its steps, or when they are
     * unknown its length).
     */
    fun leftAt(rec: ParkingRecord, fixes: List<Fix>, p: ParkingParams): Long? {
        if (p.leaveM <= 0.0) return null
        fun near(f: Fix) = Geo.distanceM(rec.lat, rec.lon, f.lat, f.lon) <= p.leaveM + minOf(f.acc, p.leaveM / 2)
        var i = fixes.indexOfFirst { it.t >= rec.at }
        if (i < 0) return null
        while (i < fixes.size - 1) {
            if (!near(fixes[i]) || near(fixes[i + 1])) { i++; continue }
            var way = 0.0
            var fast = 0.0
            var steps = 0L
            val a = fixes[i]
            val b = fixes[i + 1]
            val first = dist(a, b)
            if ((b.t - a.t) / 1000 > p.hardGapS || hardGap(a, b, p)) { i++; continue }
            if (kmh(a, b) >= p.minMedianKmh) { way = first; fast = first; steps = b.steps ?: 0L }
            else if (first > p.leaveM && (if (b.steps != null) !fewSteps(b.steps, first, p) else first > 2 * p.minDriveM)) { i++; continue }
            var k = i + 2
            while (k < fixes.size && way < p.minDriveM) {
                if ((fixes[k].t - fixes[k - 1].t) / 1000 > p.denseGapS || hardGap(fixes[k - 1], fixes[k], p)) break
                val d = dist(fixes[k - 1], fixes[k])
                val st = fixes[k].steps ?: 0L
                if (st >= p.walkSteps && !fewSteps(st, d, p)) break // on foot: to a bus stop, not to the car
                way += d
                if (kmh(fixes[k - 1], fixes[k]) >= p.minMedianKmh) fast += d
                steps += st
                k++
            }
            if (way >= p.minDriveM && fast >= way / 2 && fewSteps(steps, way, p)) return fixes[i].t
            i++
        }
        return null
    }

    private const val NO_FIX = "no_gps_fix"
    private val SOFT_GAPS = setOf("timer_late", "service_overdue", "alarm_late")

    /** The record of a manual mark: the place the owner chose, the time of the mark. */
    /**
     * B2-4: the owner says the trip [tripStart]..[tripEnd] was not a drive ([mode] other than "vehicle"): the records the
     * detection made from that trip (never a manual mark) are wrong. Returns the `at` of each record to delete.
     */
    fun recordsToDropForCorrection(records: List<ParkingRecord>, tripStart: Long, tripEnd: Long, mode: String?): List<Long> {
        if (mode == null || ActivityStyle.canonical(mode) == "vehicle") return emptyList()
        return records.filter { !it.manual && (it.tripStart in tripStart..tripEnd || it.at in tripStart..tripEnd) }.map { it.at }
    }

    fun manual(lat: Double, lon: Double, nowMs: Long) = ParkingRecord(nowMs, lat, lon, 0.0, 0L, true)
}
