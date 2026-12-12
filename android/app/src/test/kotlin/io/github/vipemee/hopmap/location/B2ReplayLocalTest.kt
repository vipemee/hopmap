package io.github.vipemee.hopmap.location

import io.github.vipemee.hopmap.days.Fix
import io.github.vipemee.hopmap.days.FixParser
import io.github.vipemee.hopmap.days.ParkingParams
import io.github.vipemee.hopmap.days.ParkingRule
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.ZoneOffset

/**
 * B2-5, LOCAL ONLY (skipped unless HOPMAP_REPLAY_DEV and/or HOPMAP_REPLAY_BETA point to an app export, private data, never committed).
 * Replays the RAW trace of an export through the movement state machine twice (the rule as it was, the rule with the B2 gates)
 * and prints COUNTS, TIMES and speeds only, never a coordinate.
 *
 * Approximations (say so in the report): each non-provisional raw fix is taken as one cycle; the speed is the `speed_mps` stored with the fix
 * (present for gps and about half of the fused fixes); the accelerometer flag is assumed "moving" and the step counter absent; a fix is a
 * "good fix" for the implied speed when it is gps, accurate to 30 m and not marked rejected in the raw trace; the continuous-GNSS fixes of
 * the real service are not fed to the machine in production but cannot be told apart here, so a replay sees a few more cycles in vehicle state.
 */
class B2ReplayLocalTest {

    private class Row(val t: Long, val lat: Double, val lon: Double, val acc: Float, val provider: String, val speed: Float?, val rejected: Boolean, val prov: Boolean, val json: String)

    private fun rows(root: JSONObject): List<Row> {
        val a = root.getJSONArray("traceRaw")
        val out = ArrayList<Row>()
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            if (o.isNull("geometry")) continue
            val p = o.getJSONObject("properties")
            val c = o.getJSONObject("geometry").getJSONArray("coordinates")
            out.add(Row(Instant.parse(p.getString("timestamp")).toEpochMilli(), c.getDouble(1), c.getDouble(0), p.optDouble("accuracy_m", 999.0).toFloat(),
                p.optString("provider", ""), if (p.has("speed_mps")) p.getDouble("speed_mps").toFloat() else null, p.has("rejected"), p.optBoolean("provisional", false), o.toString()))
        }
        return out.sortedBy { it.t }
    }

    private class Replay(val changes: List<Pair<Long, MovementState>>, val log: List<String>) {
        fun stateAt(t: Long, start: MovementState): MovementState = changes.lastOrNull { it.first <= t }?.second ?: start
    }

    private val ip = ImpliedSpeed.Params(maxAccM = 30f, windowSize = 6, gapMs = 120_000L, gapMaxSpanMs = 10_800_000L, maxSpeedMps = 40f, minPairs = 3)

    /**
     * The raw trace holds only the cycles that stored a fix. A cycle whose only fix was a coarse network fix, or none, stores nothing,
     * yet the machine saw it with "no speed". ASSUMPTION: while the trace is silent for more than 45 s, one such speedless cycle
     * happens every 30 s (the service runs 20-28 cycles an hour when moving, plus the continuous GNSS fixes).
     */
    private fun withSilentCycles(rows: List<Row>, fill: Boolean): List<Row> {
        if (!fill) return rows
        val out = ArrayList<Row>()
        for ((i, r) in rows.withIndex()) {
            if (i > 0) {
                val prev = rows[i - 1]
                var t = prev.t + 30_000L
                while (r.t - t > 15_000L && r.t - prev.t > 45_000L && t - prev.t < 1_800_000L) { out.add(Row(t, prev.lat, prev.lon, 500f, "network", null, false, false, "")); t += 30_000L }
            }
            out.add(r)
        }
        return out
    }

    private fun replay(rows0: List<Row>, start: MovementState, gate: VehicleGate?, vehicleMps: Float, fill: Boolean = true): Replay {
        val rows = withSilentCycles(rows0, fill)
        val m = MovementStateMachine(state = start)
        var win = emptyList<ImpliedSpeed.Good>()
        val changes = ArrayList<Pair<Long, MovementState>>()
        val log = ArrayList<String>()
        for (r in rows) {
            if (r.prov) continue
            var ev = ImpliedSpeed.Evidence()
            if (r.provider == "gps" && !r.rejected && ImpliedSpeed.isGood(r.acc, ip)) {
                val (w, e) = ImpliedSpeed.observe(win, ImpliedSpeed.Good(r.lat, r.lon, r.t, r.acc), ip)
                win = w; ev = e
            }
            val prev = m.state
            m.evaluate(
                moving = true, speedMps = r.speed, speedAgeMs = 0L, nowMs = r.t, vehicleSpeedMps = vehicleMps, walkingSpeedMps = 0.5f,
                speedMaxAgeMs = 300_000L, upgradeConfirmMs = 60_000L, downgradeAfterMs = 300_000L, stepsDelta = null, vehicleHoldMs = 900_000L,
                impliedSpeedMps = ev.speedMps, impliedPairs = ev.pairs, gapSpeedMps = ev.gapSpeedMps, impliedMinPairs = 3,
                speedAccM = r.acc, speedProvider = r.provider, impliedSpanMs = ev.spanMs, gate = gate,
            )
            if (m.state != prev) {
                changes.add(r.t to m.state)
                log.add("${hhmm(r.t)} ${prev.label}->${m.state.label} | ${m.lastDecision?.describe()}")
            }
        }
        return Replay(changes, log)
    }

    private fun hhmm(t: Long) = Instant.ofEpochMilli(t).atOffset(ZoneOffset.ofHours(1)).toLocalTime().withNano(0).toString()
    private fun utc(s: String) = Instant.parse(s).toEpochMilli()

    private fun vehicleMinutes(rep: Replay, start: MovementState, from: Long, to: Long): Long {
        var ms = 0L
        var t = from
        while (t < to) { if (rep.stateAt(t, start) == MovementState.VEHICLE) ms += 10_000L; t += 10_000L }
        return ms / 60_000L
    }

    private fun parkingCount(root: JSONObject, rep: Replay, start: MovementState, p: ParkingParams): Pair<Int, Int> {
        // The filtered fixes get the replayed movement label; the rule runs at each change to walking, like the app.
        val a = root.getJSONArray("traceFiltered")
        val fixes = ArrayList<Fix>()
        for (i in 0 until a.length()) {
            val f = FixParser.parse(a.getJSONObject(i).toString()) ?: continue
            val st = rep.stateAt(f.t, start).label
            fixes.add(Fix(f.t, f.lat, f.lon, f.acc, f.ele, st, f.gapReason, f.gapMovement, f.steps, null))
        }
        fixes.sortBy { it.t }
        var found = 0
        var calls = 0
        for ((t, s) in rep.changes) if (s == MovementState.WALKING) {
            calls++
            val window = fixes.filter { it.t in (t - p.lookbackMin * 60_000L)..(t + 60_000L) }
            if (ParkingRule.find(window, p) != null) found++
        }
        return found to calls
    }

    @Test
    fun replayDev() {
        val path = System.getenv("HOPMAP_REPLAY_DEV")
        assumeTrue("HOPMAP_REPLAY_DEV not set", !path.isNullOrEmpty() && File(path).isFile)
        val root = JSONObject(File(path!!).readText(Charsets.UTF_8))
        val r = rows(root)
        val from = utc("2026-12-12T14:30:00Z"); val to = utc("2026-12-12T16:40:00Z")
        val sub = r.filter { it.t in (from - 3_600_000L)..to }
        println("B2 DEV rows=${r.size} replayed=${sub.size}")
        val falseA = utc("2026-12-12T15:03:43Z") to utc("2026-12-12T15:35:15Z")
        val falseB = utc("2026-12-12T15:38:11Z") to utc("2026-12-12T16:15:51Z")
        val old = replay(sub, MovementState.WALKING, null, 3f)
        val oldP = ParkingParams(minMedianKmh = 0.0)
        println("B2 DEV old rule: changes=${old.changes.size}")
        old.log.forEach { println("B2   $it") }
        println("B2 DEV old: vehicle minutes in false period A=${vehicleMinutes(old, MovementState.WALKING, falseA.first, falseA.second)} of ${(falseA.second - falseA.first) / 60000}, B=${vehicleMinutes(old, MovementState.WALKING, falseB.first, falseB.second)} of ${(falseB.second - falseB.first) / 60000}; total vehicle minutes=${vehicleMinutes(old, MovementState.WALKING, from, to)}; parking records=${parkingCount(root, old, MovementState.WALKING, oldP)}")
        val gate = VehicleGate()
        val nw = replay(sub, MovementState.WALKING, gate, 4f)
        println("B2 DEV new rule: changes=${nw.changes.size}")
        nw.log.forEach { println("B2   $it") }
        println("B2 DEV new: vehicle minutes in false period A=${vehicleMinutes(nw, MovementState.WALKING, falseA.first, falseA.second)}, B=${vehicleMinutes(nw, MovementState.WALKING, falseB.first, falseB.second)}; total vehicle minutes=${vehicleMinutes(nw, MovementState.WALKING, from, to)}; parking (found, calls)=${parkingCount(root, nw, MovementState.WALKING, ParkingParams())}")
        // Only the parking rule changed: old machine, new parking rule.
        println("B2 DEV old machine + new parking rule: parking (found, calls)=${parkingCount(root, old, MovementState.WALKING, ParkingParams())}")
        // Speed facts (counts): qualifying hits.
        val hits = sub.filter { (it.speed ?: 0f) >= 3f }
        println("B2 DEV speed>=3 readings=${hits.size} (gps=${hits.count { it.provider == "gps" }}, fused=${hits.count { it.provider == "fused" }}, acc<=30: ${hits.count { it.acc <= 30f }}, gps and acc<=30: ${hits.count { it.provider == "gps" && it.acc <= 30f }})")
    }

    @Test
    fun replayBeta() {
        val path = System.getenv("HOPMAP_REPLAY_BETA")
        assumeTrue("HOPMAP_REPLAY_BETA not set", !path.isNullOrEmpty() && File(path).isFile)
        val root = JSONObject(File(path!!).readText(Charsets.UTF_8))
        val r = rows(root)
        println("B2 BETA rows=${r.size}, speed present=${r.count { it.speed != null }}, providers gps=${r.count { it.provider == "gps" }} fused=${r.count { it.provider == "fused" }} network=${r.count { it.provider == "network" }}")
        val windows = listOf("11:20" to "11:55", "12:01" to "12:11", "12:17" to "12:33").map { (a, b) -> utc("2026-12-12T${a}:00Z") to utc("2026-12-12T${b}:00Z") }
        val first = r.first().t
        val old = replay(r, MovementState.WALKING, null, 3f)
        val nw = replay(r, MovementState.WALKING, VehicleGate(), 4f)
        for ((name, rep) in listOf("old" to old, "new" to nw)) {
            println("B2 BETA $name: changes=${rep.changes.size}")
            rep.log.forEach { println("B2   $it") }
            val per = windows.map { w -> "${vehicleMinutes(rep, MovementState.WALKING, w.first, w.second)}/${(w.second - w.first) / 60000}" }
            val inside = windows.sumOf { w -> vehicleMinutes(rep, MovementState.WALKING, w.first, w.second) }
            val total = vehicleMinutes(rep, MovementState.WALKING, first, r.last().t)
            println("B2 BETA $name: vehicle minutes inside the real periods $per (sum $inside), total vehicle minutes $total, outside=${total - inside}")
        }
        // Speed evidence inside the real periods.
        for (w in windows) {
            val rs = r.filter { it.t in w.first..w.second && !it.prov }
            val sp = rs.mapNotNull { it.speed }.sorted()
            val good = rs.filter { it.provider == "gps" && it.acc <= 30f && (it.speed ?: 0f) >= 4f }
            println("B2 BETA window ${hhmm(w.first)}-${hhmm(w.second)}: fixes=${rs.size} with speed=${sp.size} median=${sp.getOrNull(sp.size / 2)} qualifying hits (gps, <=30 m, >=4 m/s)=${good.size}")
        }
    }
}
