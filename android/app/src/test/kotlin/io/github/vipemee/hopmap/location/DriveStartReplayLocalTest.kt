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
import java.time.LocalDateTime
import java.time.ZoneOffset

/**
 * DS7, LOCAL ONLY: skipped unless HOPMAP_REPLAY_BETA points to one or more app exports, separated by ";" (private data, never committed).
 * Replays the raw trace through the state machine with the rules before and after DS1 to DS4, and the filtered trace through the parking
 * rule. Prints COUNTS, TIMES (UTC+1), speeds and distances only: never a coordinate.
 *
 * Approximations: a cycle is a raw fix that carries steps, or one that is not of the continuous GNSS and not just after a cycle (that is an
 * extra fix); an extra fix is the next raw GPS fix 5 to 40 s later, when there is one; the accelerometer is assumed "moving"; no satellites.
 * An earlier "vehicle" would also have opened the continuous GNSS: those points do not exist here.
 */
class DriveStartReplayLocalTest {

    private class Row(val t: Long, val lat: Double, val lon: Double, val acc: Float, val provider: String, val speed: Float?, val rejected: Boolean, val steps: Long?, val continuous: Boolean)
    private class Change(val t: Long, val from: MovementState, val to: MovementState, val why: String)
    private class Replay(val changes: List<Change>, val extra: Int, val missing: List<Long>)

    private fun rows(root: JSONObject): List<Row> {
        val a = root.getJSONArray("traceRaw")
        return (0 until a.length()).map { a.getJSONObject(it) }.filter { !it.isNull("geometry") && !it.getJSONObject("properties").optBoolean("provisional", false) }.map { o ->
            val p = o.getJSONObject("properties")
            val c = o.getJSONObject("geometry").getJSONArray("coordinates")
            Row(Instant.parse(p.getString("timestamp")).toEpochMilli(), c.getDouble(1), c.getDouble(0), p.optDouble("accuracy_m", 999.0).toFloat(), p.optString("provider", ""),
                if (p.has("speed_mps")) p.getDouble("speed_mps").toFloat() else null, p.has("rejected"), if (p.has("steps")) p.getLong("steps") else null, p.optString("src") == "own_continuous")
        }.sortedBy { it.t }
    }

    /** Time of a step reading to the age of the last step at that moment, from the log. */
    private fun stepAges(root: JSONObject): List<Pair<Long, Long>> =
        Regex("(?m)^(\\d{4}-\\d\\d-\\d\\d) (\\d\\d:\\d\\d:\\d\\d) StepCounter: steps read: .*?event_age=([0-9.]+)s").findAll(root.optString("diagnosticLog")).map {
            LocalDateTime.parse(it.groupValues[1] + "T" + it.groupValues[2]).toInstant(ZoneOffset.ofHours(1)).toEpochMilli() to (it.groupValues[3].toDouble() * 1000).toLong()
        }.toList()

    private val ip = ImpliedSpeed.Params(maxAccM = 30f, windowSize = 6, gapMs = 120_000L, gapMaxSpanMs = 10_800_000L, maxSpeedMps = 100f, minPairs = 3)

    private fun replay(rows: List<Row>, ages: List<Pair<Long, Long>>, gate: VehicleGate): Replay {
        val m = MovementStateMachine(state = MovementState.STOPPED)
        var win = emptyList<ImpliedSpeed.Good>()
        var last: Row? = null
        var stepsAt = 0L
        var extra = 0
        val missing = ArrayList<Long>()
        val out = ArrayList<Change>()
        val cycles = ArrayList<Int>()
        for ((i, r) in rows.withIndex()) if (r.steps != null || (!r.continuous && (cycles.isEmpty() || r.t - rows[cycles.last()].t > 40_000L))) cycles += i
        fun feed(r: Row, probation: Boolean) {
            val la = last
            val usable = r.provider == "gps" && !r.rejected
            var ev = ImpliedSpeed.Evidence()
            if (usable && ImpliedSpeed.isGood(r.acc, ip)) { val (w, e) = ImpliedSpeed.observe(win, ImpliedSpeed.Good(r.lat, r.lon, r.t, r.acc), ip); win = w; ev = e }
            val d = if (la != null && r.t > la.t) PositionAcceptance.distanceM(PositionAcceptance.Fix(la.lat, la.lon, la.t, la.acc, true), PositionAcceptance.Fix(r.lat, r.lon, r.t, r.acc, true)).toFloat() else null
            val steps = if (probation) 0L.takeIf { stepsAt > 0L } else r.steps
            val dt = if (stepsAt > 0L) r.t - stepsAt else 0L
            if (steps != null || r.steps != null) stepsAt = r.t
            val prev = m.state
            m.evaluate(
                moving = true, speedMps = r.speed, speedAgeMs = 0L, nowMs = r.t, vehicleSpeedMps = 4f, walkingSpeedMps = 0.5f, speedMaxAgeMs = 300_000L,
                upgradeConfirmMs = 60_000L, downgradeAfterMs = 300_000L, stepsDelta = steps, vehicleHoldMs = 900_000L, impliedSpeedMps = ev.speedMps, impliedPairs = ev.pairs,
                gapSpeedMps = ev.gapSpeedMps, impliedMinPairs = 3, speedAccM = r.acc, speedProvider = r.provider, impliedSpanMs = ev.spanMs, gate = gate,
                stepsPerS = if (steps != null && dt > 0) steps * 1000f / dt else null, stepsDtMs = if (steps != null) dt else 0L,
                displacementM = d, displacementAccSumM = la?.let { it.acc + r.acc }, displacementDtMs = la?.let { r.t - it.t } ?: 0L, probation = probation,
                stepAgeMs = if (steps == null) null else ages.firstOrNull { it.first - r.t in -3_000L..15_000L }?.second,
            )
            if (!r.rejected && r.acc <= 100f) last = r
            if (m.state != prev) out.add(Change(r.t, prev, m.state, m.lastDecision?.describe() ?: ""))
        }
        for (i in cycles) {
            if (rows[i].t <= (last?.t ?: 0L)) continue // already used as an extra fix
            feed(rows[i], false)
            var at = i
            var n = 0
            while (m.probationWanted && n < gate.probationMax) {
                val nx = (at + 1 until rows.size).firstOrNull { rows[it].t - rows[at].t in 5_000L..40_000L && rows[it].provider == "gps" && !rows[it].rejected }
                if (nx == null) { missing += rows[at].t; break }
                extra++; n++; at = nx
                feed(rows[nx], true)
            }
        }
        return Replay(out, extra, missing)
    }

    private fun hhmm(t: Long) = Instant.ofEpochMilli(t).atOffset(ZoneOffset.ofHours(1)).let { "${it.monthValue}-${it.dayOfMonth} ${it.toLocalTime().withNano(0)}" }

    private fun rides(r: Replay): List<Pair<Change, Change?>> = r.changes.withIndex().filter { it.value.to == MovementState.VEHICLE }.map { (i, s) -> s to r.changes.getOrNull(i + 1) }

    @Test fun replayExports() {
        val paths = System.getenv("HOPMAP_REPLAY_BETA").orEmpty().split(";").filter { it.isNotEmpty() && File(it).isFile }
        assumeTrue("HOPMAP_REPLAY_BETA not set", paths.isNotEmpty())
        var from = 0L // the exports overlap: each moment is replayed once, from the oldest export that has it
        for (path in paths) {
            val root = JSONObject(File(path).readText(Charsets.UTF_8))
            val all = rows(root).filter { it.t > from }
            if (all.isEmpty()) continue
            println("DS === ${hhmm(all.first().t)} to ${hhmm(all.last().t)}: ${all.size} raw fixes")
            from = all.last().t
            val ages = stepAges(root)
            val old = replay(all, ages, VehicleGate(probationMax = 1, twoChecksNow = false, stepStaleMs = 0L, noStepsMps = 0f))
            val new = replay(all, ages, VehicleGate())
            println("DS extra fixes: before ${old.extra} (+${old.missing.size} not in the trace), after ${new.extra} (+${new.missing.size} not in the trace)")
            println("DS asked, no such fix in the trace, new only: ${new.missing.filter { it !in old.missing }.map { hhmm(it) }}")
            val a = rides(old); val b = rides(new)
            println("DS rides: before ${a.size}, after ${b.size}")
            fun end(p: Pair<Change, Change?>) = p.second?.t ?: Long.MAX_VALUE
            for (r in b) {
                val was = a.firstOrNull { it.first.t <= end(r) && r.first.t <= end(it) }
                val line = "${hhmm(r.first.t)} -> ${r.second?.let { hhmm(it.t) } ?: "-"}"
                val inside = all.filter { it.t in r.first.t..end(r) && it.provider == "gps" && !it.rejected }
                val top = inside.mapNotNull { it.speed }.maxOrNull()
                if (was == null) println("DS NEW RIDE $line top ${top} m/s, steps ${inside.sumOf { it.steps ?: 0L }} | ${r.first.why}")
                else if (was.first.t != r.first.t || was.second?.t != r.second?.t) println("DS changed $line | before ${hhmm(was.first.t)} -> ${was.second?.let { hhmm(it.t) } ?: "-"} | ${r.first.why}")
            }
            for (r in a) if (b.none { it.first.t <= end(r) && r.first.t <= end(it) }) println("DS LOST RIDE ${hhmm(r.first.t)}")
            parking(root, all.first().t)
        }
    }

    /** What the parking rule finds as the filtered trace grows, with the labels the phone stored; and when the parked car is seen to leave. */
    private fun parking(root: JSONObject, from: Long) {
        val a = root.getJSONArray("traceFiltered")
        val fixes = (0 until a.length()).mapNotNull { FixParser.parse(a.getJSONObject(it).toString()) }.sortedBy { it.t }
        for ((name, p) in listOf("labels only" to ParkingParams(driveLegM = 0.0), "new" to ParkingParams())) {
            var lastAt = 0L
            for ((i, f) in fixes.withIndex()) {
                if (f.t < from || f.movement == "vehicle") continue
                val win = fixes.subList(0, i + 1).filter { it.t >= f.t - p.lookbackMin * 60_000L }
                val rec = ParkingRule.find(win, p) ?: continue
                if (rec.at <= lastAt) continue
                lastAt = rec.at
                val seen = (i until fixes.size).firstOrNull { ParkingRule.leftAt(rec, fixes.subList(0, it + 1).filter { x -> x.t >= fixes[it].t - p.lookbackMin * 60_000L }, p) != null }
                val left = seen?.let { ParkingRule.leftAt(rec, fixes.subList(0, it + 1), p) }
                println("DS parking ($name) at ${hhmm(rec.at)}, found ${hhmm(f.t)}, car left ${left?.let { hhmm(it) } ?: "-"}, seen ${seen?.let { hhmm(fixes[it].t) } ?: "-"}")
            }
        }
    }
}
