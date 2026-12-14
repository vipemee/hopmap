package io.github.vipemee.hopmap.location

import io.github.vipemee.hopmap.days.Fix
import io.github.vipemee.hopmap.days.FixParser
import io.github.vipemee.hopmap.days.ParkingParams
import io.github.vipemee.hopmap.days.ParkingRule
import io.github.vipemee.hopmap.days.ParkingTrigger
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.ZoneOffset

/**
 * PRIORITY 0c, LOCAL ONLY: skipped unless HOPMAP_REPLAY_BETA points to an app export (private data, never committed, never copied).
 * Replays the RAW trace through the movement state machine with the beta32 rules and with the MV rules, and the FILTERED trace through the
 * parking rule, and prints COUNTS, TIMES (local, UTC+1) and speeds only: never a coordinate.
 *
 * Approximations (said in the report): every non-provisional raw fix is one cycle; the accelerometer is assumed "moving"; the step counter
 * is assumed absent (steps unknown, so the bike threshold stays 4 m/s) in "steps=null" and 0 steps in "steps=0"; the probation extra fix is
 * the next raw GPS fix 5 to 40 s later when there is one; the continuous-GNSS fixes of the real service are in the raw trace as ordinary
 * rows, which the real service does not feed to the machine (it only drains them into the trace), so the replay sees a few more cycles.
 */
class MvReplayLocalTest {

    private class Row(val t: Long, val lat: Double, val lon: Double, val acc: Float, val provider: String, val speed: Float?, val rejected: Boolean, val prov: Boolean)

    private fun rows(root: JSONObject): List<Row> {
        val a = root.getJSONArray("traceRaw")
        val out = ArrayList<Row>()
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            if (o.isNull("geometry")) continue
            val p = o.getJSONObject("properties")
            val c = o.getJSONObject("geometry").getJSONArray("coordinates")
            out.add(Row(Instant.parse(p.getString("timestamp")).toEpochMilli(), c.getDouble(1), c.getDouble(0), p.optDouble("accuracy_m", 999.0).toFloat(),
                p.optString("provider", ""), if (p.has("speed_mps")) p.getDouble("speed_mps").toFloat() else null, p.has("rejected"), p.optBoolean("provisional", false)))
        }
        return out.sortedBy { it.t }
    }

    private class Replay(val changes: List<Pair<Long, MovementState>>, val log: List<String>, val probations: Int) {
        fun stateAt(t: Long, start: MovementState): MovementState = changes.lastOrNull { it.first <= t }?.second ?: start
    }

    private val ip = ImpliedSpeed.Params(maxAccM = 30f, windowSize = 6, gapMs = 120_000L, gapMaxSpanMs = 10_800_000L, maxSpeedMps = 100f, minPairs = 3)

    private fun replay(rows: List<Row>, gate: VehicleGate, stepsPerS: Float?, downgradeMs: Long = 300_000L): Replay {
        val m = MovementStateMachine(state = MovementState.WALKING)
        var win = emptyList<ImpliedSpeed.Good>()
        var lastAcc: Row? = null
        val changes = ArrayList<Pair<Long, MovementState>>()
        val log = ArrayList<String>()
        var probations = 0
        val live = rows.filter { !it.prov }
        var idx = 0
        while (idx < live.size) {
            val r = live[idx]
            var ev = ImpliedSpeed.Evidence()
            if (r.provider == "gps" && !r.rejected && ImpliedSpeed.isGood(r.acc, ip)) {
                val (w, e) = ImpliedSpeed.observe(win, ImpliedSpeed.Good(r.lat, r.lon, r.t, r.acc), ip)
                win = w; ev = e
            }
            val prev = m.state
            val la = lastAcc
            val d = if (la != null && r.t > la.t) PositionAcceptance.distanceM(PositionAcceptance.Fix(la.lat, la.lon, la.t, la.acc, true), PositionAcceptance.Fix(r.lat, r.lon, r.t, r.acc, true)) else null
            fun go(x: Row, e: ImpliedSpeed.Evidence, disp: Double?, probation: Boolean) = m.evaluate(
                moving = true, speedMps = x.speed, speedAgeMs = 0L, nowMs = x.t, vehicleSpeedMps = 4f, walkingSpeedMps = 0.5f,
                speedMaxAgeMs = 300_000L, upgradeConfirmMs = 60_000L, downgradeAfterMs = downgradeMs, stepsDelta = null, vehicleHoldMs = 900_000L,
                impliedSpeedMps = e.speedMps, impliedPairs = e.pairs, gapSpeedMps = e.gapSpeedMps, impliedMinPairs = 3,
                speedAccM = x.acc, speedProvider = x.provider, impliedSpanMs = e.spanMs, gate = gate, stepsPerS = stepsPerS,
                displacementM = disp?.toFloat(), displacementAccSumM = if (la != null) la.acc + x.acc else null, displacementDtMs = if (la != null) x.t - la.t else 0L, probation = probation,
            )
            go(r, ev, d, false)
            if (m.probationWanted) {
                val nx = live.drop(idx + 1).firstOrNull { it.t - r.t in 5_000L..40_000L && it.provider == "gps" && !it.rejected }
                if (nx != null) {
                    probations++
                    var e2 = ImpliedSpeed.Evidence()
                    if (ImpliedSpeed.isGood(nx.acc, ip)) { val (w, e) = ImpliedSpeed.observe(win, ImpliedSpeed.Good(nx.lat, nx.lon, nx.t, nx.acc), ip); win = w; e2 = e }
                    go(nx, e2, PositionAcceptance.distanceM(PositionAcceptance.Fix(r.lat, r.lon, r.t, r.acc, true), PositionAcceptance.Fix(nx.lat, nx.lon, nx.t, nx.acc, true)), true)
                } else {
                    log.add("${hhmm(r.t)} probation ASKED by a credible reading (${r.speed} m/s, ${r.acc} m): no extra fix exists in the raw trace to replay (on the phone it is taken 12 s later)")
                }
            }
            if (r.provider == "gps" && !r.rejected) lastAcc = r
            if (m.state != prev) {
                changes.add(r.t to m.state)
                log.add("${hhmm(r.t)} ${prev.label}->${m.state.label} | ${m.lastDecision?.describe()}")
            }
            idx++
        }
        return Replay(changes, log, probations)
    }

    private fun hhmm(t: Long) = Instant.ofEpochMilli(t).atOffset(ZoneOffset.ofHours(1)).let { "${it.monthValue}-${it.dayOfMonth} ${it.toLocalTime().withNano(0)}" }
    private fun utc(s: String) = Instant.parse(s).toEpochMilli()

    private val oldGate = VehicleGate(probation = false, bikeSpeedMps = 0f, farMaxAccM = 0f, fastDowngradeMs = 0L, freezePending = false)

    /** Parking records the rule gives over the filtered trace, labelled with the replayed states; the detection runs like the app (trigger or old single call). */
    private fun parking(root: JSONObject, rep: Replay, p: ParkingParams, newTrigger: Boolean, raws: List<Row>): List<Long> {
        val a = root.getJSONArray("traceFiltered")
        val fixes = ArrayList<Fix>()
        for (i in 0 until a.length()) {
            val f = FixParser.parse(a.getJSONObject(i).toString()) ?: continue
            fixes.add(Fix(f.t, f.lat, f.lon, f.acc, f.ele, rep.stateAt(f.t, MovementState.WALKING).label, f.gapReason, f.gapMovement, f.steps, null))
        }
        fixes.sortBy { it.t }
        val found = ArrayList<Long>()
        fun runAt(nowMs: Long) {
            val window = fixes.filter { it.t in (nowMs - p.lookbackMin * 60_000L)..nowMs }
            val rec = ParkingRule.find(window, p)
            if (rec != null && found.none { it == rec.at }) found.add(rec.at)
        }
        if (!newTrigger) {
            for ((t, s) in rep.changes) if (s == MovementState.WALKING) runAt(t)
            return found
        }
        var st = ParkingTrigger.State()
        var prev = MovementState.WALKING
        for (r in raws.filter { !it.prov }) {
            val now = rep.stateAt(r.t, MovementState.WALKING)
            val accepted = !r.rejected
            val d = ParkingTrigger.decide(st, prev.label, now.label, accepted, r.t, p)
            st = d.state
            if (d.run) {
                val before = found.size
                runAt(r.t)
                if (found.size > before) st = ParkingTrigger.recorded()
            }
            prev = now
        }
        return found
    }

    @Test
    fun replayBeta() {
        val path = System.getenv("HOPMAP_REPLAY_BETA")
        assumeTrue("HOPMAP_REPLAY_BETA not set", !path.isNullOrEmpty() && File(path).isFile)
        val root = JSONObject(File(path!!).readText(Charsets.UTF_8))
        val r = rows(root)
        println("MV replay rows=${r.size}")
        val from = utc("2026-12-14T06:00:00Z"); val to = utc("2026-12-14T19:30:00Z")
        val day = r.filter { it.t in from..to }
        println("MV rows of the day=${day.size}, gps=${day.count { it.provider == "gps" }}, gps with speed>=2.5 and acc<=15: ${day.count { it.provider == "gps" && (it.speed ?: 0f) >= 2.5f && it.acc <= 15f }}")
        val variants = listOf(
            Triple("beta32 rules", oldGate, null as Float?),
            Triple("MV rules, steps unknown", VehicleGate(), null as Float?),
            Triple("MV rules, steps=0 (bike)", VehicleGate(), 0f),
        )
        val reps = ArrayList<Replay>()
        for ((name, gate, steps) in variants) {
            val rep = replay(day, gate, steps)
            reps.add(rep)
            println("MV $name: state changes=${rep.changes.size}, probation extra fixes=${rep.probations}")
            rep.log.forEach { println("MV   $it") }
        }
        // vehicle minutes inside the owner's windows (local 07:40-07:55 bike, 08:10-08:31 ride, 12:28-12:32 vehicle, 18:30-18:48 ride) and after the ends
        val wins = listOf("06:40" to "06:55", "07:10" to "07:31", "11:28" to "11:32", "17:30" to "17:48")
        for ((i, rep) in reps.withIndex()) {
            fun vehMin(a: Long, b: Long): Long { var ms = 0L; var t = a; while (t < b) { if (rep.stateAt(t, MovementState.WALKING) == MovementState.VEHICLE) ms += 10_000L; t += 10_000L }; return ms / 1000L }
            val per = wins.map { (a, b) -> "${vehMin(utc("2026-12-14T${a}:00Z"), utc("2026-12-14T${b}:00Z"))}s of ${(utc("2026-12-14T${b}:00Z") - utc("2026-12-14T${a}:00Z")) / 1000}s" }
            val tail1 = vehMin(utc("2026-12-14T07:31:00Z"), utc("2026-12-14T08:10:00Z")) // after the 08:31 ride end
            val tail2 = vehMin(utc("2026-12-14T17:48:00Z"), utc("2026-12-14T18:30:00Z"))
            println("MV variant ${variants[i].first}: vehicle seconds in the windows $per; vehicle seconds in the 39 min after the 08:31 end=$tail1, in the 42 min after the 18:47 end=$tail2")
        }
        // parking
        val allRaw = rows(root)
        val pOld = ParkingParams(walkNearS = 0, denseGapS = 0, stoppedConfirmS = 0)
        val repsAll = listOf(replay(allRaw, oldGate, null), replay(allRaw, VehicleGate(), null))
        val oldRecs = parking(root, repsAll[0], pOld, false, allRaw)
        val newRecs = parking(root, repsAll[1], ParkingParams(), true, allRaw)
        val oldRulesNewMachine = parking(root, repsAll[1], pOld, false, allRaw)
        println("MV parking, beta32 machine and rule: ${oldRecs.size} record(s) at ${oldRecs.map { hhmm(it) }}")
        println("MV parking, MV machine and beta32 rule: ${oldRulesNewMachine.size} at ${oldRulesNewMachine.map { hhmm(it) }}")
        println("MV parking, MV machine and MV rule: ${newRecs.size} at ${newRecs.map { hhmm(it) }}")
        // F5 gap reasons on the filtered points of a ride: how many are flagged although the neighbours are < 120 s apart
        val a = root.getJSONArray("traceFiltered")
        var flagged = 0; var soft = 0; var denseSoft = 0
        val ts = (0 until a.length()).map { a.getJSONObject(it) }.mapNotNull { FixParser.parse(it.toString()) }.sortedBy { it.t }
        for ((i, f) in ts.withIndex()) {
            val gr = f.gapReason ?: continue
            flagged++
            if (gr in setOf("timer_late", "service_overdue", "alarm_late")) { soft++; if (i > 0 && (f.t - ts[i - 1].t) / 1000 <= 120) denseSoft++ }
        }
        println("MV gap flags on the filtered trace: $flagged flagged, $soft are timer/alarm kinds, $denseSoft of those follow a stored point at most 120 s earlier")
    }
}
