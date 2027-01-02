package io.github.vipemee.hopmap.sync

import io.github.vipemee.hopmap.days.DayBuilder
import io.github.vipemee.hopmap.days.DayParams
import io.github.vipemee.hopmap.days.DaySummary
import io.github.vipemee.hopmap.days.ParkingRecord
import io.github.vipemee.hopmap.days.PlaceTable
import io.github.vipemee.hopmap.days.Sim
import io.github.vipemee.hopmap.mls.SealedKey
import io.github.vipemee.hopmap.util.UsageStats
import io.github.vipemee.hopmap.webdav.DavCredentials
import io.github.vipemee.hopmap.webdav.WebDavClient
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

/** FX-D: the optional upload of day summaries and parking (docs/DAYS.md section 9) against the in-memory WebDAV. Synthetic data only. */
class DaysUploadTest {

    private val creds = DavCredentials.Account("user", "secret")
    private val pass = "P".repeat(43)
    private val p = DayParams()
    private val utc: ZoneId = ZoneId.of("UTC")
    private val t0 = Instant.parse("2026-12-12T12:00:00Z").toEpochMilli()
    private val hour = 3_600_000L
    private val on = DaysUpload.Settings(daysEnabled = true, parkingEnabled = false, minIntervalMs = hour)
    private val off = DaysUpload.Settings(daysEnabled = false, parkingEnabled = false, minIntervalMs = hour)

    /** Days of December (and optionally November) with a walk and a drive, built by the real builder. */
    private fun days(vararg dates: String, now: Long = t0): List<DaySummary> {
        val out = ArrayList<DaySummary>()
        for (d in dates) {
            val s = Sim("${d}T07:00:00Z")
            s.still(20); s.move(5, 4.5, "walking"); s.move(15, 40.0, "vehicle"); s.still(20)
            out += DayBuilder.build(s.fixes, p, utc, PlaceTable(emptyList(), p.stayRadiusM), now, mapOf(d to 4200L), emptyMap(), setOf(d)).getValue(d)
        }
        return out
    }

    private fun parking(at: Long = t0 - 1000, manual: Boolean = false) = ParkingRecord(at, 12.345678, -45.678901, 8.0, at - 600_000L, manual)

    private fun run(f: FakeDav, s: DaysUpload.Settings, d: List<DaySummary>, pk: ParkingRecord?, st: DaysUpload.State, now: Long, pw: String? = pass, version: Int = 1) =
        DaysUpload.sync(WebDavClient(f.client()), creds, f.base, pw?.let { ViewerSeal(it, "m", version) { ++gen } }, s, d, pk, st, now)

    private var gen = 0L

    /** Successful PUTs (the first write of a month first meets a 409 for the missing days/ folder). */
    private fun puts(f: FakeDav) = f.requests.count { it.startsWith("PUT ") && (it.endsWith("201") || it.endsWith("204")) }

    private fun open(f: FakeDav, rel: String): JSONObject =
        JSONObject(String(SealedKey.unseal(f.files.getValue(f.path(rel)), pass), Charsets.UTF_8))

    @Test fun `a change of seal writes every file again at once, then nothing more until something changes`() {
        val f = FakeDav()
        val both = DaysUpload.Settings(daysEnabled = true, parkingEnabled = true, minIntervalMs = hour)
        val d = days("2026-12-10", "2026-11-30")
        val r1 = run(f, both, d, parking(), DaysUpload.State(), t0)
        assertTrue(!DaysUpload.sealOutdated(r1.state, 1, true, true) && DaysUpload.sealOutdated(r1.state, 2, true, true))
        assertTrue("a switch that is off has no file to renew", !DaysUpload.sealOutdated(r1.state, 2, false, false))
        val r2 = run(f, both, d, parking(), DaysUpload.State.fromJson(r1.state.toJson()), t0 + 1000, version = 2) // inside the interval
        assertEquals(listOf("days/2026-11.sealed", "days/2026-12.sealed", "parking.sealed"), r2.written)
        assertEquals(listOf(1L, 2L, 3L), r2.written.map { SealedKey.openV2(f.files.getValue(f.path(it)), pass, it, "m").first })
        assertTrue(!DaysUpload.sealOutdated(r2.state, 2, true, true))
        assertEquals(emptyList<String>(), run(f, both, d, parking(), DaysUpload.State.fromJson(r2.state.toJson()), t0 + 2 * hour, version = 2).written)
    }

    @Test fun `one sealed file per month at days slash yyyy-mm, a full snapshot with seq 1`() {
        val f = FakeDav()
        val r = run(f, on, days("2026-12-10", "2026-12-11", "2026-11-30"), null, DaysUpload.State(), t0)
        assertEquals(listOf("days/2026-11.sealed", "days/2026-12.sealed"), r.written)
        assertEquals(setOf(f.path("days/2026-11.sealed"), f.path("days/2026-12.sealed")), f.files.keys)
        assertTrue("the days/ folder was created with MKCOL", f.folders.contains(f.path("days")))
        val dec = open(f, "days/2026-12.sealed")
        assertEquals(1, dec.getInt("v")); assertEquals("hopmap-days", dec.getString("kind")); assertEquals("2026-12", dec.getString("month")); assertEquals(1L, dec.getLong("seq"))
        assertTrue(dec.getString("exportedAt").matches(Regex("\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\dZ")))
        val ds = dec.getJSONArray("days")
        assertEquals(2, ds.length()) // every day of the month
        assertEquals("2026-12-10", ds.getJSONObject(0).getString("date"))
        assertEquals(1, open(f, "days/2026-11.sealed").getJSONArray("days").length())
        // The per-trip hist and the phone-only fields stay home; the per-mode hist stays.
        val day = ds.getJSONObject(0)
        for (i in 0 until day.getJSONArray("trips").length()) {
            val t = day.getJSONArray("trips").getJSONObject(i)
            assertFalse(t.has("hist")); assertFalse(t.has("guess_fp"))
        }
        assertFalse(day.has("empty"))
        assertTrue(day.getJSONObject("byMode").getJSONObject("vehicle").has("hist"))
        assertEquals(4200L, day.getLong("steps"))
    }

    @Test fun `the sealed file opens only with the viewer passphrase`() {
        val f = FakeDav()
        run(f, on, days("2026-12-10"), null, DaysUpload.State(), t0)
        val bytes = f.files.getValue(f.path("days/2026-12.sealed"))
        assertEquals("FNDMKEY1", String(bytes.copyOfRange(0, 8)))
        assertNotNull(open(f, "days/2026-12.sealed"))
        try { SealedKey.unseal(bytes, "Q".repeat(43)); org.junit.Assert.fail("wrong passphrase must fail") } catch (e: Exception) { }
        assertFalse("not readable as plain JSON", String(bytes, Charsets.ISO_8859_1).contains("hopmap-days"))
    }

    @Test fun `no coordinates in the days files`() {
        val f = FakeDav()
        run(f, on, days("2026-12-10", "2026-12-11"), null, DaysUpload.State(), t0)
        val text = open(f, "days/2026-12.sealed").toString()
        for (w in listOf("\"lat\"", "\"lon\"", "coordinates", "latitude", "longitude", "\"name\"", "address")) assertFalse("found $w", text.contains(w))
        // The synthetic trace sits at 10.0 / -30.0: no coordinate of it appears as a number either.
        assertFalse(text.contains("10.0003")); assertFalse(Regex("-30\\.0\\d").containsMatchIn(text))
    }

    @Test fun `not uploaded when both switches are off`() {
        val f = FakeDav()
        val r = run(f, off, days("2026-12-10"), parking(), DaysUpload.State(), t0)
        assertTrue(f.files.isEmpty())
        assertEquals(0, f.count("PUT")); assertEquals(0, f.count("DELETE")); assertEquals(0, f.count("MKCOL"))
        assertTrue(r.written.isEmpty() && r.deleted.isEmpty())
    }

    @Test fun `not uploaded when the phone is not paired, nothing is sealed without the passphrase`() {
        val f = FakeDav()
        run(f, DaysUpload.Settings(true, true, hour), days("2026-12-10"), parking(), DaysUpload.State(), t0, pw = null)
        assertEquals(0, f.count("PUT"))
    }

    @Test fun `removed when turned off, folder included`() {
        val f = FakeDav()
        val on2 = DaysUpload.Settings(daysEnabled = true, parkingEnabled = true, minIntervalMs = hour)
        val r1 = run(f, on2, days("2026-12-10", "2026-11-30"), parking(), DaysUpload.State(), t0)
        assertEquals(3, f.files.size)
        val r2 = run(f, off, days("2026-12-10", "2026-11-30"), parking(), r1.state, t0 + 10 * 60_000L)
        assertTrue(f.files.isEmpty())
        assertFalse(f.folders.contains(f.path("days")))
        assertEquals(setOf("days/2026-11.sealed", "days/2026-12.sealed", "parking.sealed"), r2.deleted.toSet())
        assertFalse(r2.state.hasRemote)
        // And nothing more happens afterwards.
        val n = f.requests.size
        run(f, off, days("2026-12-10"), null, r2.state, t0 + 20 * 60_000L)
        assertEquals(n, f.requests.size)
    }

    @Test fun `a failed removal is remembered and retried at the next slot`() {
        val f = FakeDav()
        val r1 = run(f, on, days("2026-12-10"), null, DaysUpload.State(), t0)
        // Not paired and no network for the delete: simulate by a client that fails every DELETE.
        val broken = WebDavClient(okhttp3.OkHttpClient.Builder().addInterceptor { throw java.io.IOException("offline") }.build())
        val r2 = DaysUpload.sync(broken, creds, f.base, null, off, emptyList(), null, r1.state, t0 + 1000)
        assertTrue(r2.state.hasRemote); assertEquals(1, r2.failures)
        val r3 = run(f, off, emptyList(), null, r2.state, t0 + 2000, pw = null)
        assertFalse(r3.state.hasRemote); assertTrue(f.files.isEmpty())
    }

    @Test fun `only when changed, a rebuild with the same content costs nothing`() {
        val f = FakeDav()
        val d1 = days("2026-12-10", "2026-12-11")
        val r1 = run(f, on, d1, null, DaysUpload.State(), t0)
        val before = puts(f)
        // The same days rebuilt later: rev and builtAt differ, the content does not.
        val d2 = days("2026-12-10", "2026-12-11", now = t0 + 5 * hour).map { DaySummaryCopy.bumped(it) }
        val r2 = run(f, on, d2, null, r1.state, t0 + 3 * hour)
        assertEquals(before, puts(f)); assertTrue(r2.written.isEmpty()); assertFalse(r2.deferred)
        assertEquals(1L, open(f, "days/2026-12.sealed").getLong("seq"))
    }

    @Test fun `a changed day rewrites the month with seq plus one`() {
        val f = FakeDav()
        val d1 = days("2026-12-10", "2026-12-11")
        val r1 = run(f, on, d1, null, DaysUpload.State(), t0)
        // The owner corrects the activity of a trip of the 10th.
        val day = d1[0]
        val trip = day.trips.first { it.mode == "vehicle" }
        val corrected = DayBuilder.withTripMode(day, trip.id, "train")
        val r2 = run(f, on, listOf(corrected, d1[1]), null, r1.state, t0 + 2 * hour)
        assertEquals(listOf("days/2026-12.sealed"), r2.written)
        val env = open(f, "days/2026-12.sealed")
        assertEquals(2L, env.getLong("seq"))
        assertEquals(2, env.getJSONArray("days").length())
        assertTrue(env.toString().contains("\"mode_user\":\"train\""))
        assertEquals("one successful PUT per write, plain overwrite", 2, puts(f))
    }

    @Test fun `rate limit, at most one write per interval, then the change goes out`() {
        val f = FakeDav()
        val d1 = days("2026-12-10")
        val r1 = run(f, on, d1, null, DaysUpload.State(), t0)
        val changed = listOf(DayBuilder.withTripMode(d1[0], d1[0].trips.first { it.mode == "vehicle" }.id, "bus"))
        val r2 = run(f, on, changed, null, r1.state, t0 + 59 * 60_000L)
        assertTrue(r2.deferred); assertTrue(r2.written.isEmpty())
        assertEquals(1, puts(f))
        assertEquals(r1.state.lastWriteMs, r2.state.lastWriteMs)
        val r3 = run(f, on, changed, null, r2.state, t0 + 60 * 60_000L)
        assertFalse(r3.deferred); assertEquals(1, r3.written.size)
        assertEquals(2, puts(f))
        assertEquals(2L, open(f, "days/2026-12.sealed").getLong("seq"))
    }

    @Test fun `a month whose days were all purged is deleted`() {
        val f = FakeDav()
        val r1 = run(f, on, days("2026-12-10", "2026-11-30"), null, DaysUpload.State(), t0)
        val r2 = run(f, on, days("2026-12-10"), null, r1.state, t0 + 2 * hour)
        assertEquals(listOf("days/2026-11.sealed"), r2.deleted)
        assertNull(f.files[f.path("days/2026-11.sealed")])
        assertNotNull(f.files[f.path("days/2026-12.sealed")])
    }

    @Test fun `the parking file has its own switch, is overwritten on change and deleted on Forget`() {
        val f = FakeDav()
        val parkOnly = DaysUpload.Settings(daysEnabled = false, parkingEnabled = true, minIntervalMs = hour)
        val r1 = run(f, parkOnly, days("2026-12-10"), parking(), DaysUpload.State(), t0)
        assertEquals(listOf("parking.sealed"), r1.written)
        assertEquals(setOf(f.path("parking.sealed")), f.files.keys) // the days switch is off: no days file
        val env = open(f, "parking.sealed")
        assertEquals("parking", env.getString("kind")); assertEquals(1L, env.getLong("seq"))
        assertEquals(12.345678, env.getDouble("lat"), 1e-9) // a coordinate: this is why it is a separate switch
        // Same record again: no request.
        val n = f.requests.size
        val r2 = run(f, parkOnly, emptyList(), parking(), r1.state, t0 + 5 * 60_000L)
        assertEquals(n, f.requests.size)
        // A new parking overwrites the file (no rate limit, seq + 1).
        val r3 = run(f, parkOnly, emptyList(), parking(at = t0 + 1000, manual = true), r2.state, t0 + 6 * 60_000L)
        assertEquals(2L, open(f, "parking.sealed").getLong("seq")); assertEquals(listOf("parking.sealed"), r3.written)
        // "Forget": the record is gone, the file goes.
        val r4 = run(f, parkOnly, emptyList(), null, r3.state, t0 + 7 * 60_000L)
        assertEquals(listOf("parking.sealed"), r4.deleted)
        assertTrue(f.files.isEmpty()); assertNull(r4.state.parkingSig)
    }

    @Test fun `the parking switch off means no parking file even with the days switch on`() {
        val f = FakeDav()
        run(f, on, days("2026-12-10"), parking(), DaysUpload.State(), t0)
        assertNull(f.files[f.path("parking.sealed")])
        assertNotNull(f.files[f.path("days/2026-12.sealed")])
    }

    @Test fun `removeAll deletes every remote file of the feature (unpair, delete my trace)`() {
        val f = FakeDav()
        val s = DaysUpload.Settings(true, true, hour)
        val r1 = run(f, s, days("2026-12-10", "2026-11-30"), parking(), DaysUpload.State(), t0)
        val st = DaysUpload.removeAll(WebDavClient(f.client()), creds, f.base, r1.state)
        assertTrue(f.files.isEmpty()); assertFalse(st.hasRemote)
    }

    @Test fun `the state survives a JSON round trip`() {
        val st = DaysUpload.State(5L, mapOf("2026-12" to (3L to "abc")), 2L, "1:false")
        val back = DaysUpload.State.fromJson(st.toJson())
        assertEquals(5L, back.lastWriteMs); assertEquals(3L to "abc", back.months["2026-12"]); assertEquals(2L, back.parkingSeq); assertEquals("1:false", back.parkingSig)
        assertFalse(DaysUpload.State.fromJson("garbage").hasRemote)
    }

    @Test fun `the requests are counted by kind in the usage statistics`() {
        assertEquals("PUT:days", UsageStats.httpKind("PUT", "/remote.php/dav/files/u/HopMap/solo/m/days/2026-12.sealed"))
        assertEquals("PUT:parking", UsageStats.httpKind("PUT", "/remote.php/dav/files/u/HopMap/solo/m/parking.sealed"))
        assertEquals("DELETE:parking", UsageStats.httpKind("DELETE", "/remote.php/dav/files/u/HopMap/solo/m/parking.sealed"))
        assertEquals("PUT:pos", UsageStats.httpKind("PUT", "/remote.php/dav/files/u/HopMap/solo/m/pos.bin"))
    }
}

/** Same content, new revision and build time: what a rebuild of an unchanged day produces. */
private object DaySummaryCopy {
    fun bumped(d: DaySummary): DaySummary =
        DaySummary(d.date, d.tzOffsetMin, d.rev + 3, d.builtAt + 999, d.final, d.atLeast, d.steps, d.totals, d.byMode, d.stays, d.trips, d.empty)
}
