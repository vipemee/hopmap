package io.github.vipemee.hopmap.days

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import javax.xml.parsers.DocumentBuilderFactory

/** D1, D2, D4 on synthetic days: invented coordinates in an arbitrary place, never real data. */
class DaysTest {

    private val utc: ZoneId = ZoneId.of("UTC")
    private val p = DayParams()
    private val mPerDegLat = 111_320.0

    private fun build(f: List<Fix>, zone: ZoneId = utc, now: Long = java.time.Instant.parse("2027-01-01T00:00:00Z").toEpochMilli(),
                      only: Set<String>? = null, previous: Map<String, DaySummary> = emptyMap(), steps: Map<String, Long> = emptyMap(),
                      places: PlaceTable = PlaceTable(emptyList(), p.stayRadiusM)) =
        DayBuilder.build(f, p, zone, places, now, steps, previous, only)

    @Test
    fun `home, commute by vehicle, walk, work, back home`() {
        val s = Sim("2026-12-10T00:00:00Z")
        s.still(7 * 60 + 30)            // night at home until about 07:30
        s.move(3, 4.5, "walking")       // walk to the car
        s.move(25, 48.0, "vehicle")     // drive
        s.move(4, 4.5, "walking")       // walk to the office
        s.still(8 * 60)                 // work
        s.move(5, 4.5, "walking")
        s.move(25, 48.0, "vehicle")
        s.still(60)                     // home again
        val day = build(s.fixes)["2026-12-10"]!!
        assertEquals(3, day.stays.size) // night, work, evening (the sim always drives north, so three different places)
        assertEquals(listOf(1, 2, 3), day.stays.map { it.place })
        assertEquals(listOf("walk", "vehicle", "walk", "walk", "vehicle"), day.trips.map { it.modeGuess })
        val drive = day.trips[1]
        assertEquals(25 * 60.0, drive.movingS.toDouble(), 30.0)
        assertTrue("distance ${drive.distanceM}", Math.abs(drive.distanceM - 20_000) < 200)
        assertEquals(48.0, drive.meanKmh, 1.0)
        assertTrue(drive.p5Kmh <= drive.p50Kmh && drive.p50Kmh <= drive.p95Kmh)
        assertFalse(day.atLeast)
        assertEquals(0L, day.totals.gapS)
        assertEquals(day.trips.sumOf { it.distanceM }, day.totals.distanceM)
        assertTrue(day.byMode.containsKey("vehicle") && day.byMode.containsKey("walk"))
        assertEquals(2, day.byMode["vehicle"]!!.trips)
        // Stays and trips tile the time: a stay ends where the next trip starts.
        assertEquals(day.stays[0].end, day.trips[0].start)
        assertEquals(day.trips[1].end, day.trips[2].start)
    }

    @Test
    fun `a short stop in traffic is a pause, not a stay`() {
        val s = Sim("2026-12-10T08:00:00Z")
        s.still(30)
        s.move(10, 40.0, "vehicle")
        s.still(2, 1)                    // red light for 2 minutes
        s.move(10, 40.0, "vehicle")
        s.still(30)
        val day = build(s.fixes)["2026-12-10"]!!
        assertEquals(1, day.trips.size)
        assertEquals(2, day.stays.size)
    }

    @Test
    fun `a few metres of walking right after a gap is not a trip`() {
        val s = Sim("2026-12-10T08:00:00Z")
        s.still(30)
        s.gap(40, "no_fix", metres = 2.0)
        s.add("walking")
        s.t += 300_000L
        s.still(30)
        val day = build(s.fixes)["2026-12-10"]!!
        for (t in day.trips) assertTrue("a trip of ${t.distanceM} m", t.gapOnly || t.distanceM >= p.tripMinDistM)
        assertEquals("no trip", DayText.dayDetail(day))
    }

    @Test
    fun `GPS drift while still is noise, not a trip`() {
        val s = Sim("2026-12-10T08:00:00Z")
        s.still(30)
        s.move(1, 1.0, "walking", 10) // 6 fixes, about 17 m
        s.still(30)
        val day = build(s.fixes)["2026-12-10"]!!
        assertEquals(0, day.trips.size)
        assertEquals(1, day.stays.size)
    }

    @Test
    fun `an overnight stay belongs to the day it starts in and carries over midnight in the timeline`() {
        val s = Sim("2026-12-10T20:00:00Z")
        s.still(60)
        s.move(15, 40.0, "vehicle")
        s.still(10 * 60) // arrives at 21:15 and stays until about 07:15
        val all = build(s.fixes)
        val d1 = all["2026-12-10"]!!
        val d2 = all["2026-12-11"]
        assertEquals(2, d1.stays.size)
        assertTrue(d1.stays[1].end > java.time.Instant.parse("2026-12-11T00:00:00Z").toEpochMilli()) // kept whole
        assertTrue(d2 == null || d2.stays.isEmpty()) // nothing starts on the 11th
        val rows = DayTimeline.rows(
            build(s.fixes + Sim("2026-12-11T08:00:00Z", s.lat, s.lon).also { it.move(10, 40.0, "vehicle") }.fixes)["2026-12-11"]!!,
            d1, utc, emptyMap(),
        )
        assertEquals(TimelineRow.Kind.STAY, rows[0].kind)
        assertTrue(rows[0].right.startsWith("00:00 - "))
        // The first row is cut at midnight in the display only: the stored stay is untouched.
        assertTrue(d1.stays[1].end - d1.stays[1].start > 9 * 3_600_000L)
    }

    @Test
    fun `a day with only two points`() {
        val a = Sim("2026-12-10T10:00:00Z")
        a.add("stopped"); a.t += 10 * 60_000L; a.add("stopped")
        val day = build(a.fixes)["2026-12-10"]!!
        assertEquals(1, day.stays.size)
        assertEquals(0, day.trips.size)
        assertEquals(600L, day.totals.stillS)
        val b = Sim("2026-12-10T10:00:00Z")
        b.t += 3 * 60_000L; b.lat += 1000 / 111_320.0; b.add("vehicle")
        val one = build(b.fixes)["2026-12-10"]
        assertTrue(one == null || one.trips.isEmpty()) // a single fix cannot make a trip
        val c = Sim("2026-12-10T10:00:00Z")
        c.add("vehicle"); c.t += 3 * 60_000L; c.lat += 1000 / 111_320.0; c.add("vehicle")
        val trip = build(c.fixes)["2026-12-10"]!!.trips.single()
        assertEquals(1000.0, trip.distanceM.toDouble(), 5.0)
        assertEquals(180L, trip.movingS)
        assertEquals(20.0, trip.meanKmh, 0.2)
    }

    @Test
    fun `a gap with a reason between two places is a gap-only trip and marks the day at least`() {
        val s = Sim("2026-12-10T08:00:00Z")
        s.still(60)
        s.gap(120, "process_restarted", metres = 30_000.0, movement = "vehicle")
        s.still(60)
        val day = build(s.fixes)["2026-12-10"]!!
        assertEquals(2, day.stays.size)
        val g = day.trips.single()
        assertTrue(g.gapOnly)
        assertEquals("process_restarted", g.gaps[0].reason)
        assertEquals("vehicle", g.gaps[0].movement)
        assertEquals("vehicle", g.modeGuess)
        assertEquals(0L, g.distanceM) // the straight line across a gap is never counted
        assertTrue(day.atLeast)
        assertEquals(g.gaps[0].durationS, day.totals.gapS)
        assertEquals(0L, day.totals.distanceM)
        assertTrue(day.byMode.isEmpty())
        val rows = DayTimeline.rows(day, null, utc, emptyMap())
        val gapRow = rows.single { it.kind == TimelineRow.Kind.GAP }
        assertTrue(gapRow.left.startsWith("Not recorded 09:"))
        assertEquals("the app was restarted", gapRow.right)
    }

    @Test
    fun `a gap inside a stay at the same place stays inside the stay`() {
        val s = Sim("2026-12-10T22:00:00Z")
        s.still(60)
        s.gap(300, "alarm_late", metres = 20.0)
        s.still(60)
        val day = build(s.fixes)["2026-12-10"]!!
        assertEquals(1, day.stays.size)
        assertEquals(1, day.stays[0].gaps.size)
        assertEquals(0, day.trips.size)
        val gs = day.stays[0].gaps[0].durationS
        assertEquals(gs, day.totals.gapS)
        assertEquals(day.stays[0].end / 1000 - day.stays[0].start / 1000 - gs, day.totals.stillS)
        assertTrue(day.atLeast)
    }

    @Test
    fun `a gap inside a trip makes it partial and no distance is counted across it`() {
        val s = Sim("2026-12-10T08:00:00Z")
        s.still(30)
        s.move(10, 60.0, "vehicle")
        s.gap(10, "no_fix", metres = 10_000.0)
        s.add("vehicle")
        s.move(10, 60.0, "vehicle")
        s.still(30)
        val day = build(s.fixes)["2026-12-10"]!!
        val t = day.trips.single()
        assertTrue(t.partial)
        assertEquals(1, t.gaps.size)
        assertEquals("no_fix", t.gaps[0].reason)
        assertTrue("distance ${t.distanceM}", t.distanceM in 19_500L..20_500L) // 20 min at 60 km/h, not 30 km
        assertTrue(day.atLeast)
        assertEquals(600L, day.totals.gapS)
    }

    @Test
    fun `a silence without a reason longer than the setting is a gap with reason unknown`() {
        val s = Sim("2026-12-10T08:00:00Z")
        s.still(30)
        s.t += 5 * 3_600_000L
        s.still(30)
        val day = build(s.fixes)["2026-12-10"]!!
        assertEquals("unknown", day.stays.single().gaps.single().reason)
    }

    @Test
    fun `the mode changes from walk to vehicle to walk, a brief change is absorbed`() {
        val s = Sim("2026-12-10T08:00:00Z")
        s.still(30)
        s.move(10, 5.0, "walking")
        s.move(20, 50.0, "vehicle")
        s.move(1, 5.0, "walking") // under the minimum mode duration: absorbed
        s.move(10, 50.0, "vehicle")
        s.move(10, 5.0, "walking")
        s.still(30)
        val day = build(s.fixes)["2026-12-10"]!!
        assertEquals(listOf("walk", "vehicle", "walk"), day.trips.map { it.modeGuess })
    }

    @Test
    fun `places are shared by close stays and never reused, names stay out of the summary`() {
        val t = PlaceTable(emptyList(), 150.0)
        assertEquals(1, t.resolve(10.0, -30.0, 100))
        assertEquals(1, t.resolve(10.0005, -30.0, 101)) // 55 m away
        assertEquals(2, t.resolve(10.01, -30.0, 101)) // 1.1 km away
        assertEquals(3, t.resolve(10.5, -30.0, 101))
        assertEquals(2, t.resolve(10.0101, -30.0, 102))
        val changed = t.changed().associateBy { it.id }
        assertEquals(101L, changed[1]!!.lastDay)
        assertEquals(102L, changed[2]!!.lastDay)
        val json = build(Sim("2026-12-10T08:00:00Z").also { it.still(30) }.fixes)["2026-12-10"]!!.toJson().toString()
        assertFalse(json.contains("lat") || json.contains("lon") || json.contains("coordinates")) // no coordinates in a summary
    }

    @Test
    fun `mode_user survives a rebuild, rev increases, a day becomes final after the delay`() {
        val s = Sim("2026-12-10T08:00:00Z")
        s.still(30); s.move(10, 40.0, "vehicle"); s.still(30)
        val now1 = java.time.Instant.parse("2026-12-10T20:00:00Z").toEpochMilli()
        val first = build(s.fixes, now = now1)["2026-12-10"]!!
        assertFalse(first.final)
        assertEquals(1, first.rev)
        val fixed = DaySummary(first.date, first.tzOffsetMin, first.rev, first.builtAt, first.final, first.atLeast, first.steps, first.totals,
            first.byMode, first.stays, listOf(first.trips[0].withModeUser("train")), false)
        val now2 = java.time.Instant.parse("2026-12-12T01:00:00Z").toEpochMilli()
        val second = build(s.fixes, now = now2, previous = mapOf("2026-12-10" to fixed))["2026-12-10"]!!
        assertEquals("train", second.trips[0].modeUser)
        assertEquals("vehicle", second.trips[0].modeGuess) // the original guess is kept
        assertEquals("train", second.trips[0].mode)
        assertEquals(2, second.rev)
        assertTrue(second.final)
        assertNotNull(second.byMode["train"])
    }

    @Test
    fun `an empty requested day is marked empty and steps are attached`() {
        val s = Sim("2026-12-10T08:00:00Z")
        s.still(30)
        val r = build(s.fixes, only = setOf("2026-12-10", "2026-12-09"), steps = mapOf("2026-12-10" to 4321L))
        assertTrue(r["2026-12-09"]!!.empty)
        assertEquals(4321L, r["2026-12-10"]!!.steps)
        assertNull(r["2026-12-09"]!!.steps)
    }

    @Test
    fun `a daylight saving day lasts 23 hours and the offset follows`() {
        val paris = ZoneId.of("Europe/Paris")
        val s = Sim("2026-03-28T23:30:00Z") // 00:30 local on the 29th, the day the clocks go forward
        s.still(30)
        val day = build(s.fixes, zone = paris, now = java.time.Instant.parse("2026-03-29T10:00:00Z").toEpochMilli())["2026-03-29"]!!
        assertEquals(120, day.tzOffsetMin) // at noon the offset is already +2
        val start = DayBuilder.dayStartMs(LocalDate.parse("2026-03-29"), paris)
        val end = DayBuilder.dayStartMs(LocalDate.parse("2026-03-30"), paris)
        assertEquals(23 * 3_600_000L, end - start)
    }

    @Test
    fun `summary JSON round trip, unknown version ignored, unknown mode shown as Other`() {
        val s = Sim("2026-12-10T08:00:00Z")
        s.still(30); s.move(10, 40.0, "vehicle"); s.gap(5, "location_off"); s.add("vehicle"); s.still(30)
        val d = build(s.fixes)["2026-12-10"]!!
        val back = DaySummary.fromJson(JSONObject(d.toJson().toString()))!!
        assertEquals(d.trips.size, back.trips.size)
        assertEquals(d.trips[0].hist, back.trips[0].hist)
        assertEquals(d.totals.distanceM, back.totals.distanceM)
        assertEquals(d.atLeast, back.atLeast)
        assertNull(DaySummary.fromJson(JSONObject(d.toJson().put("v", 2).toString())))
        assertEquals("Other", DayText.modeLabel("hoverboard"))
        assertEquals("reason unknown", DayText.gapReason("something_new"))
        assertTrue(d.toJson().toString().contains("\"p95_kmh\""))
        assertFalse(d.toJson().toString().contains("max")) // no maximum speed anywhere
    }

    // ---------------------------------------------------------------- D2 steps

    private fun ms(iso: String) = java.time.Instant.parse(iso).toEpochMilli()

    @Test
    fun `steps normal read, first read, reboot, never negative`() {
        val z = utc
        assertTrue(StepLedger.add(-1, 0, 5000, ms("2026-12-10T10:00:00Z"), z).perDate.isEmpty()) // first read: baseline only
        val r = StepLedger.add(1000, ms("2026-12-10T10:00:00Z"), 1250, ms("2026-12-10T10:10:00Z"), z)
        assertEquals(mapOf("2026-12-10" to 250L), r.perDate)
        assertFalse(r.reboot)
        val reboot = StepLedger.add(90_000, ms("2026-12-10T10:00:00Z"), 40, ms("2026-12-10T10:10:00Z"), z)
        assertTrue(reboot.reboot)
        assertEquals(mapOf("2026-12-10" to 40L), reboot.perDate) // the steps since boot, not 40 - 90000
        assertTrue(reboot.perDate.values.all { it >= 0 })
        assertTrue(StepLedger.add(500, ms("2026-12-10T10:00:00Z"), 500, ms("2026-12-10T10:10:00Z"), z).perDate.isEmpty()) // no new steps
        // Reading again after a reboot continues from the new baseline: nothing is counted twice.
        assertEquals(mapOf("2026-12-10" to 10L), StepLedger.add(40, ms("2026-12-10T10:10:00Z"), 50, ms("2026-12-10T10:20:00Z"), z).perDate)
    }

    @Test
    fun `steps read across midnight are split in proportion to the time`() {
        val r = StepLedger.add(1000, ms("2026-12-10T23:00:00Z"), 1400, ms("2026-12-11T01:00:00Z"), utc)
        assertEquals(400L, r.perDate.values.sum())
        assertEquals(200L, r.perDate["2026-12-10"])
        assertEquals(200L, r.perDate["2026-12-11"])
        val three = StepLedger.add(0, ms("2026-12-10T12:00:00Z"), 4800, ms("2026-12-12T12:00:00Z"), utc)
        assertEquals(4800L, three.perDate.values.sum())
        assertEquals(3, three.perDate.size)
    }

    @Test
    fun `no counter no steps, the day shows nothing`() {
        // No row in the step table = null in the summary, never 0 (the repository only passes days with a total above 0).
        val s = Sim("2026-12-10T08:00:00Z"); s.still(30)
        assertNull(build(s.fixes)["2026-12-10"]!!.steps)
    }

    // ---------------------------------------------------------------- statistics helpers, parser

    @Test
    fun `histogram percentiles and merge`() {
        val h = HashMap<Int, Long>()
        Hist.add(h, 4.5, 100); Hist.add(h, 5.5, 100); Hist.add(h, 300.0, 10)
        assertEquals(setOf(4, 5, 150), h.keys)
        val sorted = Hist.sorted(h)
        assertEquals(5.0, Hist.percentile(sorted, 0.5), 1.0)
        val merged = HashMap<Int, Long>()
        Hist.merge(merged, sorted); Hist.merge(merged, sorted)
        assertEquals(200L, merged[4])
        assertEquals(0.0, Hist.percentile(emptyList(), 0.5), 0.0)
    }

    @Test
    fun `FixParser reads compact and indented features, skips events`() {
        val compact = """{"type":"Feature","geometry":{"type":"Point","coordinates":[-30.5,10.25,120.0]},"properties":{"timestamp":"2026-12-10T08:00:00.000Z","accuracy_m":7.5,"movement":"vehicle","gap_reason":"no_fix","gap_movement":"walking"}}"""
        val f = FixParser.parse(compact)!!
        assertEquals(10.25, f.lat, 0.0); assertEquals(-30.5, f.lon, 0.0); assertEquals(120.0, f.ele!!, 0.0)
        assertEquals("vehicle", f.movement); assertEquals("no_fix", f.gapReason); assertEquals("walking", f.gapMovement)
        assertEquals(7.5, f.acc, 0.0)
        val indented = JSONObject(compact).toString(2)
        assertEquals("no_fix", FixParser.parse(indented)!!.gapReason)
        assertNull(FixParser.parse("""{"type":"Feature","geometry":null,"properties":{"timestamp":"2026-12-10T08:00:00.000Z","event":"wake"}}"""))
    }

    @Test
    fun `text helpers`() {
        assertEquals("850 m", DayText.distance(850)); assertEquals("12.3 km", DayText.distance(12_300))
        assertEquals("40 min", DayText.duration(2400)); assertEquals("2 h 10", DayText.duration(7800)); assertEquals("2 h", DayText.duration(7200))
        assertEquals("8,412 steps", DayText.steps(8412))
        val today = LocalDate.parse("2026-12-12")
        assertEquals("Today", DayText.dayTitle("2026-12-12", today)); assertEquals("Yesterday", DayText.dayTitle("2026-12-11", today))
        assertEquals("last 30 days", DayText.period(30))
    }
}
