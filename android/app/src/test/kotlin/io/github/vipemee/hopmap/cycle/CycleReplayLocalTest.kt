package io.github.vipemee.hopmap.cycle

import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.group.HopMapOnMemory
import io.github.vipemee.hopmap.store.TraceStore
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset

/**
 * Turns an app export into checks for [CycleRig]. A check is a raw fix that is neither of the continuous GPS nor provisional; the positions
 * without steps that follow it within 40 s are its extra fixes, taken only when the app asks for them. The accelerometer and the age of the
 * last step come from the log of the export (UTC+1).
 */
object RecordedDay {
    private class Row(val s: Shot, val steps: Long?)

    fun beats(path: String): List<Beat> {
        val root = JSONObject(File(path).readText(Charsets.UTF_8))
        val log = root.optString("diagnosticLog")
        fun at(m: MatchResult) = LocalDateTime.parse(m.groupValues[1] + "T" + m.groupValues[2]).toInstant(ZoneOffset.ofHours(1)).toEpochMilli()
        val ages = Regex("(?m)^(\\d{4}-\\d\\d-\\d\\d) (\\d\\d:\\d\\d:\\d\\d) StepCounter: steps read: .*?event_age=([0-9.]+)s").findAll(log)
            .map { at(it) to (it.groupValues[3].toDouble() * 1000).toLong() }.toList()
        val motion = Regex("(?m)^(\\d{4}-\\d\\d-\\d\\d) (\\d\\d:\\d\\d:\\d\\d) .*movement eval .* moving=(true|false)").findAll(log)
            .map { at(it) to (it.groupValues[3] == "true") }.toList()
        val a = root.getJSONArray("traceRaw")
        val rows = (0 until a.length()).map { a.getJSONObject(it) }
            .filter { !it.isNull("geometry") && !it.getJSONObject("properties").optBoolean("provisional", false) }.map { o ->
                val p = o.getJSONObject("properties")
                val c = o.getJSONObject("geometry").getJSONArray("coordinates")
                Row(
                    Shot(
                        Instant.parse(p.getString("timestamp")).toEpochMilli(), c.getDouble(1), c.getDouble(0), if (p.has("accuracy_m")) p.getDouble("accuracy_m").toFloat() else null,
                        p.optString("provider").ifEmpty { "network" }, if (p.has("speed_mps")) p.getDouble("speed_mps").toFloat() else null, cont = p.optString("src") == "own_continuous",
                    ),
                    if (p.has("steps")) p.getLong("steps") else null,
                )
            }.distinctBy { listOf(it.s.t, it.s.provider, it.s.cont) }.sortedBy { it.s.t }
        val out = ArrayList<Beat>()
        var stream = ArrayList<Shot>()
        var i = 0
        while (i < rows.size) {
            val r = rows[i++]
            if (r.s.cont && r.steps == null) { stream.add(r.s); continue }
            val shots = arrayListOf(r.s)
            while (i < rows.size && rows[i].steps == null && rows[i].s.t - shots.last().t <= 40_000L) {
                val x = rows[i++].s
                if (x.cont) stream.add(x)
                if (shots.size < 3 && x.t - shots.last().t >= 5_000L && x.provider == "gps") shots.add(x)
                else if (!x.cont) { i--; break }
            }
            out += Beat(
                r.s.t, shots, motion.lastOrNull { it.first <= r.s.t + 20_000L }?.second ?: true, r.steps,
                ages.firstOrNull { it.first - r.s.t in -3_000L..15_000L }?.second, stream.filter { it.t < r.s.t },
            )
            stream = ArrayList(stream.filter { it.t >= r.s.t })
        }
        return out
    }
}

/**
 * OC1, LOCAL ONLY: skipped unless HOPMAP_REPLAY_BETA points to one or more app exports, separated by ";" (private data, never committed).
 * Every check of the export goes through the real recording service, then through the real sync alarm. HOPMAP_REPLAY_OUT is the folder for the
 * results: one line per check with its time (UTC), the state and the verdict. Never a coordinate. Run it on two versions and compare the files.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34], application = HopMapOnMemory::class, instrumentedPackages = [
        "io.github.vipemee.hopmap.location", "io.github.vipemee.hopmap.sync", "io.github.vipemee.hopmap.auth", "io.github.vipemee.hopmap.trace",
        "io.github.vipemee.hopmap.days", "io.github.vipemee.hopmap.store", "io.github.vipemee.hopmap.util", "io.github.vipemee.hopmap.phases",
    ],
    shadows = [FakeFixes::class, FakeSteps::class, FakeMotion::class, FakeMotionSample::class],
)
class CycleReplayLocalTest {
    @Test fun service() = replay(CycleRig.By.SERVICE)

    @Test fun alarm() = replay(CycleRig.By.ALARM)

    private fun replay(by: CycleRig.By) {
        val path = System.getenv("HOPMAP_REPLAY_BETA").orEmpty().split(";").filter { it.isNotEmpty() && File(it).isFile }
        assumeTrue("HOPMAP_REPLAY_BETA not set", path.isNotEmpty())
        val out = File(System.getenv("HOPMAP_REPLAY_OUT") ?: "build/replay").apply { mkdirs() }
        val from = System.getenv("HOPMAP_REPLAY_FROM")?.takeIf { it.isNotEmpty() }?.let { Instant.parse(it).toEpochMilli() } ?: 0L
        val to = System.getenv("HOPMAP_REPLAY_TO")?.takeIf { it.isNotEmpty() }?.let { Instant.parse(it).toEpochMilli() } ?: Long.MAX_VALUE
        for (p in path) {
            val rig = CycleRig(by)
            File(out, "${File(p).nameWithoutExtension}-${by.name.lowercase()}.txt").printWriter().use { w ->
                for (b in RecordedDay.beats(p).filter { it.t in from..to }) w.println("${Instant.ofEpochMilli(b.t).toString().take(19)} ${rig.beat(b)}")
                val stored = rig.rows(TraceStore.KIND_FILTERED, 0L, Long.MAX_VALUE).map { it.getJSONObject("properties") }
                w.println("filtered points ${stored.size} ${stored.groupingBy { it.optString("movement") }.eachCount().toSortedMap()}")
                w.println("parkings ${SecureStore.parkingStore(rig.app).loadParking().size}")
                for (e in stored) w.println("point ${e.optString("timestamp").take(19)} ${e.optString("movement")}")
            }
            rig.close()
        }
    }
}
