package io.github.vipemee.hopmap.location

import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.ZoneOffset

/**
 * VE5, LOCAL ONLY: skipped unless HOPMAP_REPLAY_BETA points to an app export (private data, never committed). Replays the raw trace
 * through the state machine without and with the step exit and prints COUNTS, TIMES (UTC+1) and speeds only: never a coordinate.
 *
 * Approximations: a cycle is a raw point that carries a step value, or a point that is not of the continuous GNSS; the time of a cycle is
 * the time of its fix; the accelerometer is assumed "moving"; no probation fix and no satellite count.
 */
class StepsExitReplayLocalTest {

    private class Row(val t: Long, val lat: Double, val lon: Double, val acc: Float, val provider: String, val speed: Float?, val rejected: Boolean, val steps: Long?, val cycle: Boolean)
    private class Change(val t: Long, val from: MovementState, val to: MovementState, val why: String, val walk: VehicleWalk?)

    private fun rows(root: JSONObject): List<Row> {
        val a = root.getJSONArray("traceRaw")
        return (0 until a.length()).map { a.getJSONObject(it) }.filter { !it.isNull("geometry") }.map { o ->
            val p = o.getJSONObject("properties")
            val c = o.getJSONObject("geometry").getJSONArray("coordinates")
            Row(Instant.parse(p.getString("timestamp")).toEpochMilli(), c.getDouble(1), c.getDouble(0), p.optDouble("accuracy_m", 999.0).toFloat(), p.optString("provider", ""),
                if (p.has("speed_mps")) p.getDouble("speed_mps").toFloat() else null, p.has("rejected"), if (p.has("steps")) p.getLong("steps") else null,
                (p.has("steps") || p.optString("src") != "own_continuous") && !p.optBoolean("provisional", false))
        }.sortedBy { it.t }
    }

    private val ip = ImpliedSpeed.Params(maxAccM = 30f, windowSize = 6, gapMs = 120_000L, gapMaxSpanMs = 10_800_000L, maxSpeedMps = 100f, minPairs = 3)

    private fun replay(rows: List<Row>, gate: VehicleGate): List<Change> {
        val m = MovementStateMachine(state = MovementState.WALKING)
        var win = emptyList<ImpliedSpeed.Good>()
        val out = ArrayList<Change>()
        var stepsAt = 0L
        for (r in rows.filter { it.cycle }) {
            var ev = ImpliedSpeed.Evidence()
            if (r.provider == "gps" && !r.rejected && ImpliedSpeed.isGood(r.acc, ip)) { val (w, e) = ImpliedSpeed.observe(win, ImpliedSpeed.Good(r.lat, r.lon, r.t, r.acc), ip); win = w; ev = e }
            val dt = if (r.steps != null && stepsAt > 0L) r.t - stepsAt else 0L
            if (r.steps != null) stepsAt = r.t
            val prev = m.state
            m.evaluate(
                moving = true, speedMps = r.speed, speedAgeMs = 0L, nowMs = r.t, vehicleSpeedMps = 4f, walkingSpeedMps = 0.5f, speedMaxAgeMs = 300_000L,
                upgradeConfirmMs = 60_000L, downgradeAfterMs = 300_000L, stepsDelta = r.steps, vehicleHoldMs = 900_000L, impliedSpeedMps = ev.speedMps, impliedPairs = ev.pairs,
                gapSpeedMps = ev.gapSpeedMps, impliedMinPairs = 3, speedAccM = r.acc, speedProvider = r.provider, impliedSpanMs = ev.spanMs, gate = gate,
                stepsPerS = if (r.steps != null && dt > 0) r.steps * 1000f / dt else null, stepsDtMs = dt,
            )
            if (m.state != prev) out.add(Change(r.t, prev, m.state, m.lastDecision?.describe() ?: "", m.vehicleWalk))
        }
        return out
    }

    private fun hhmm(t: Long) = Instant.ofEpochMilli(t).atOffset(ZoneOffset.ofHours(1)).let { "${it.monthValue}-${it.dayOfMonth} ${it.toLocalTime().withNano(0)}" }

    @Test fun replayBeta() {
        val path = System.getenv("HOPMAP_REPLAY_BETA")
        assumeTrue("HOPMAP_REPLAY_BETA not set", !path.isNullOrEmpty() && File(path).isFile)
        val r = rows(JSONObject(File(path!!).readText(Charsets.UTF_8)))
        fun rides(c: List<Change>) = c.withIndex().filter { it.value.to == MovementState.VEHICLE }.map { (i, s) -> s to c.getOrNull(i + 1) }
        val old = rides(replay(r, VehicleGate(stepsExitPerS = 0f)))
        val new = rides(replay(r, VehicleGate()))
        println("VE rows=${r.size} cycles=${r.count { it.cycle }} with steps=${r.count { it.steps != null }}; rides without steps exit=${old.size}, with=${new.size}")
        for ((s, e) in old) {
            val n = new.firstOrNull { it.first.t == s.t }
            println("VE old ${hhmm(s.t)} -> ${e?.let { hhmm(it.t) + " " + it.to.label } ?: "-"} | new ${n?.second?.let { hhmm(it.t) + " " + it.to.label } ?: "-"}${if (n?.second?.t != e?.t) " CHANGED" else ""}")
        }
        for ((s, _) in new) if (old.none { it.first.t == s.t }) println("VE ride only in the new replay: ${hhmm(s.t)}")
        for ((_, e) in new) {
            if (e == null || !e.why.contains("(steps)") && e.walk == null) continue
            val fast = r.firstOrNull { it.t - e.t in 0..300_000L && it.provider == "gps" && it.acc <= 30f && (it.speed ?: 0f) >= 4f }
            println("VE exit ${hhmm(e.t)} walk from ${e.walk?.let { hhmm(it.fromMs) }} fast again within 5 min: ${fast?.let { "${hhmm(it.t)} ${it.speed}" } ?: "no"} | ${e.why}")
        }
    }
}
