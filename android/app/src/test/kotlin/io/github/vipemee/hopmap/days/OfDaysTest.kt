package io.github.vipemee.hopmap.days

import io.github.vipemee.hopmap.phases.PhaseLabeler
import io.github.vipemee.hopmap.trace.TraceActivities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/** Owner feedback of 2026-12-26 (OF): the dated cases as synthetic traces (invented coordinates and times). */
class OfDaysTest {
    private val utc: ZoneId = ZoneId.of("UTC")
    private val p = DayParams()
    private val tol = p.stayMinS * 1000
    private val date = "2026-12-10"
    private val now = java.time.Instant.parse("2027-01-01T00:00:00Z").toEpochMilli()

    private fun build(f: List<Fix>, previous: Map<String, DaySummary> = emptyMap()) =
        DayBuilder.build(f, p, utc, PlaceTable(emptyList(), p.stayRadiusM), now, emptyMap(), previous)[date]!!

    private fun trip(id: Long, start: Long, end: Long, mode: String, gaps: List<Gap> = emptyList(), p50: Double = 6.0) =
        Trip(id, start, end, mode, 0.8, null, 1000, 600, 6.0, 4.0, p50, 8.0, listOf(6 to 600L), null, gaps)

    // --- 25/12: two adjacent walks ---

    private fun walkWithOneStoppedPoint(): Sim {
        val s = Sim("2026-12-10T15:00:00Z")
        s.still(30)
        s.move(6, 4.0, "walking", 60, 1.2)
        // one check about three minutes later, 200 m farther, labelled "stopped" and flagged as late; the next one 210 s and 230 m later
        s.gap(3, "service_overdue", 200.0); s.add("stopped", 260)
        s.t += 210_000L; s.lat += 230.0 / 111_320.0; s.add("walking", 280)
        s.move(12, 4.0, "walking", 60, 1.2)
        s.still(40)
        return s
    }

    @Test fun `25-12 one late point labelled stopped inside a walk does not cut it in two`() {
        val view = build(walkWithOneStoppedPoint().fixes).merged(tol)
        assertEquals(listOf("walk"), view.trips.map { it.mode })
        assertEquals(2, view.stays.size) // before and after
    }

    @Test fun `a check that ran late is no reason to split, a real hole is`() {
        fun two(g: Gap) = TripMerge.merge(listOf(trip(1, 0, 1_000_000, "walk"), trip(2, 1_000_000, 2_000_000, "walk", listOf(g))), emptyList(), tol).size
        for (r in listOf("service_overdue", "alarm_late", "timer_late")) assertEquals(r, 1, two(Gap(1_000_000, 1_190_000, r, null)))
        assertEquals(2, two(Gap(1_000_000, 1_190_000, "no_fix", null)))
        assertEquals(2, two(Gap(1_000_000, 1_000_000 + tol + 1, "alarm_late", null))) // late by more than a pause
    }

    @Test fun `a real pause still keeps two walks apart`() {
        assertEquals(2, build(walkPauseWalk().fixes).merged(tol).trips.size)
    }

    // --- 22/12: runs that were vehicle rides ---

    private fun ev(p50: Double, p95: Double, share: Double, rate: Double?) = TripEvidence(p50, p95, 900, share, rate, false)

    @Test fun `22-12 a slow ride that the phone saw as a vehicle is not a run`() {
        assertEquals("vehicle", ActivityGuess.guess(ev(8.7, 28.0, 1.0, null), GuessParams()).mode)
        assertEquals("run", ActivityGuess.guess(ev(9.5, 13.0, 0.0, null), GuessParams()).mode) // the speed alone still says run
        assertEquals("run", ActivityGuess.guess(ev(9.5, 13.0, 0.0, 2.6), GuessParams()).mode)
        assertEquals("bike", ActivityGuess.guess(ev(16.0, 24.0, 1.0, null), GuessParams()).mode) // a bike also reaches the "vehicle" state
    }

    @Test fun `22-12 a guessed run that touches a ride is the end of that ride`() {
        val ride = trip(1, 0, 1_000_000, "vehicle", p50 = 40.0)
        val run = trip(2, 1_000_000, 2_000_000, "run", p50 = 9.5)
        assertEquals(listOf("vehicle", "vehicle"), ActivityGuess.nextToVehicle(listOf(ride, run), emptyList(), tol).map { it.modeGuess })
        // a stay between them, or a pause longer than the limit: it stays a run
        assertEquals("run", ActivityGuess.nextToVehicle(listOf(ride, trip(2, 1_600_000, 2_000_000, "run")), emptyList(), tol)[1].modeGuess)
        assertEquals("run", ActivityGuess.nextToVehicle(listOf(ride, trip(2, 1_100_000, 2_000_000, "run")), listOf(Stay(1_000_000, 1_100_000, 1, emptyList())), tol)[1].modeGuess)
        // a weak bike guess: only when the phone saw a vehicle during it
        fun bike(share: Double, conf: Double) = Trip(2, 1_000_000, 2_000_000, "bike", conf, null, 1000, 600, 12.0, 8.0, 13.8, 26.0, listOf(13 to 600L), null, emptyList(), vehicleShare = share)
        assertEquals("vehicle", ActivityGuess.nextToVehicle(listOf(ride, bike(1.0, 0.5)), emptyList(), tol)[1].modeGuess)
        assertEquals("bike", ActivityGuess.nextToVehicle(listOf(ride, bike(0.0, 0.5)), emptyList(), tol)[1].modeGuess)
        assertEquals("bike", ActivityGuess.nextToVehicle(listOf(ride, bike(1.0, 0.75)), emptyList(), tol)[1].modeGuess)
        // steps were counted: the phone knows better
        val counted = Trip(2, 1_000_000, 2_000_000, "run", 0.85, null, 1000, 600, 9.0, 8.0, 9.5, 11.0, listOf(9 to 600L), 1500, emptyList(), stepRate = 2.5)
        assertEquals("run", ActivityGuess.nextToVehicle(listOf(ride, counted), emptyList(), tol)[1].modeGuess)
    }

    @Test fun `a stored day is guessed again with the new rules and keeps the owner's correction`() {
        val old = Trip(1, 0, 1_000_000, "run", 0.3, null, 3000, 900, 9.0, 5.0, 8.7, 28.0, listOf(9 to 900L), null, emptyList(), vehicleShare = 1.0, guessFp = 1)
        val fixed = Trip(5_000_000, 5_000_000, 6_000_000, "vehicle", 0.6, "bike", 3000, 900, 12.0, 5.0, 12.0, 20.0, listOf(12 to 900L), null, emptyList(), vehicleShare = 1.0, guessFp = 1)
        val d = DaySummary(date, 0, 1, 0L, true, false, null, Totals(1800, 0, 0, 6000), emptyMap(), emptyList(), listOf(old, fixed))
        val n = DayBuilder.reguessed(d, GuessParams())!!
        assertEquals(listOf("vehicle", "bike"), n.trips.map { it.mode })
    }

    // --- OF-C10: remove a place ---

    private fun walkPauseWalk(): Sim {
        val s = Sim("2026-12-10T15:00:00Z")
        s.still(30); s.move(10, 4.0, "walking"); s.still(10); s.move(10, 4.0, "walking"); s.still(30)
        return s
    }

    @Test fun `removing a place between two walks makes one walk, bringing it back makes two again`() {
        val day = build(walkPauseWalk().fixes)
        assertEquals(2, day.trips.size); assertEquals(3, day.stays.size)
        val pause = day.stays[1]
        assertTrue(TripMerge.removable(day.merged(tol), pause, tol))
        assertFalse(TripMerge.removable(day.merged(tol), day.stays[0], tol)) // nothing before it
        val gone = DayBuilder.withStayRemoved(day, pause.start, true, tol)
        val view = gone.merged(tol)
        assertEquals(1, view.trips.size); assertEquals(2, view.stays.size)
        assertEquals(listOf(pause.start), view.hiddenStays.map { it.start })
        assertEquals(1, gone.byMode["walk"]!!.trips)
        assertEquals(day.totals.distanceM, gone.totals.distanceM)
        assertEquals(2, gone.trips.size) // the stored trips are untouched
        val back = DayBuilder.withStayRemoved(gone, pause.start, false, tol).merged(tol)
        assertEquals(2, back.trips.size); assertEquals(3, back.stays.size)
    }

    @Test fun `a place between two different activities cannot be removed`() {
        val s = Sim("2026-12-10T15:00:00Z")
        s.still(30); s.move(10, 4.0, "walking"); s.still(10); s.move(10, 50.0, "vehicle"); s.still(30)
        val day = build(s.fixes).merged(tol)
        assertTrue(day.stays.none { TripMerge.removable(day, it, tol) })
    }

    @Test fun `a removal survives the storage and the rebuild of the day`() {
        val s = walkPauseWalk()
        val day = build(s.fixes)
        val gone = DaySummary.fromJson(DayBuilder.withStayRemoved(day, day.stays[1].start, true, tol).toJson())!!
        assertTrue(gone.stays[1].removed)
        s.still(20) // new points
        assertEquals(1, build(s.fixes, mapOf(date to gone)).merged(tol).trips.size)
        assertFalse(day.toJson().toString().contains("removed")) // nothing new is written for the others
    }

    @Test fun `a removed place joins the two phases sent to the computer`() {
        val f = walkPauseWalk().fixes
        val pause = build(f).stays[1]
        assertEquals(listOf("rest", "walk", "rest", "walk", "rest"), PhaseLabeler.label(f, p).phases.map { it.activity })
        assertEquals(listOf("rest", "walk", "rest"), PhaseLabeler.label(f, p, removedStays = listOf(pause.start..pause.end)).phases.map { it.activity })
    }

    @Test fun `the timeline offers the cross only where it does something`() {
        val rows = DayTimeline.rows(build(walkPauseWalk().fixes).merged(tol), null, utc, emptyMap(), tol)
        assertEquals(1, rows.count { it.removable != null })
        assertNotNull(rows.first { it.removable != null }.place)
    }

    // --- 24/12: a corrected trip gives its activity to all its points ---

    @Test fun `24-12 every point of a trip corrected to bike shows a bike`() {
        val s = Sim("2026-12-10T15:00:00Z")
        s.still(30); s.move(5, 14.0, "vehicle"); s.still(30)
        val day = build(s.fixes)
        val t = day.trips.single()
        val acts = TraceActivities.of(listOf(DayBuilder.withTripMode(day, t.id, "bike", tol).merged(tol)))
        for (f in s.fixes) if (f.t in t.start..t.end) assertEquals("bike", acts.at(f.t))
        assertEquals("stopped", acts.at(s.fixes.first().t))
        assertNull(acts.at(s.fixes.first().t - 1))
        assertNull(TraceActivities.NONE.at(t.start))
    }

    // --- OF-C2 ---

    @Test fun `no text of a day says at least any more`() {
        val t = trip(1, 0, 1_000_000, "walk", listOf(Gap(100, 400_000, "no_fix", null)))
        val d = DaySummary(date, 0, 1, 0L, true, true, null, Totals(2400, 0, 300, 4100), emptyMap(), emptyList(), listOf(t))
        val texts = listOf(DayText.dayDetail(d), DayText.tripNumbers(t), DayText.tripRight(t), DayText.statsTotals(ModeStats("walk", 900, 4100, 1, 1, 1.0, 1.0, 1.0, 1.0)))
        assertTrue(texts.toString(), texts.none { it.contains("at least") })
    }
}
