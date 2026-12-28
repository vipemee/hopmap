package io.github.vipemee.hopmap.days

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/** D6-1, D6-2, D6-3 on synthetic trips (invented coordinates). */
class ActivityGuessTest {
    init { io.github.vipemee.hopmap.i18n.TestStrings.install() }


    private val utc: ZoneId = ZoneId.of("UTC")
    private val p = DayParams()
    private val now = java.time.Instant.parse("2027-01-01T00:00:00Z").toEpochMilli()

    private fun day(s: Sim, previous: Map<String, DaySummary> = emptyMap(), params: DayParams = p): DaySummary =
        DayBuilder.build(s.fixes, params, utc, PlaceTable(emptyList(), params.stayRadiusM), now, emptyMap(), previous)["2026-12-10"]!!

    /** One trip: 10 minutes still, the move, 10 minutes still. */
    private fun oneTrip(minutes: Int, kmh: Double, state: String, stepsPerS: Double? = null): Trip {
        val s = Sim("2026-12-10T08:00:00Z")
        s.still(10)
        s.move(minutes, kmh, state, stepsPerS = stepsPerS)
        s.still(10)
        val d = day(s)
        assertEquals("one trip expected", 1, d.trips.filter { !it.gapOnly }.size)
        return d.trips.first { !it.gapOnly }
    }

    @Test
    fun `walk at 1_4 m per s, with steps and without`() {
        val a = oneTrip(15, 1.4 * 3.6, "walking", stepsPerS = 1.8)
        assertEquals("walk", a.modeGuess); assertTrue("conf ${a.confidence}", a.confidence!! >= 0.85)
        assertNotNull(a.stepRate); assertTrue(a.steps!! > 1000)
        val b = oneTrip(15, 1.4 * 3.6, "walking") // no step data at all (permission not granted): the speed decides alone
        assertEquals("walk", b.modeGuess); assertTrue(b.confidence!! >= 0.7)
        assertNull(b.stepRate); assertNull(b.steps)
    }

    @Test
    fun `jog at 9 km per h is a run with steps, a hedged run without`() {
        val a = oneTrip(20, 9.0, "walking", stepsPerS = 2.7)
        assertEquals("run", a.modeGuess); assertTrue(a.confidence!! >= 0.8)
        val b = oneTrip(20, 9.0, "walking")
        assertEquals("run", b.modeGuess); assertTrue("never claims more than known: ${b.confidence}", b.confidence!! <= 0.5)
    }

    @Test
    fun `bike at 5 m per s without steps`() {
        val a = oneTrip(25, 18.0, "vehicle") // the phone gives no steps at all
        assertEquals("bike", a.modeGuess); assertTrue("conf ${a.confidence}", a.confidence!! >= 0.7)
        val b = oneTrip(25, 18.0, "vehicle", stepsPerS = 0.0) // it does, and counts none
        assertEquals("bike", b.modeGuess); assertTrue(b.confidence!! >= 0.7)
    }

    @Test
    fun `a car with a traffic jam stays one vehicle`() {
        val s = Sim("2026-12-10T08:00:00Z")
        s.still(10)
        s.move(8, 50.0, "vehicle")
        s.move(6, 4.0, "vehicle")  // crawling in a jam: the stored state stays vehicle (slow downgrade)
        s.move(2, 0.4, "vehicle")  // standing: not a sample
        s.move(8, 45.0, "vehicle")
        s.still(10)
        val trips = day(s).trips.filter { !it.gapOnly }
        assertEquals(1, trips.size)
        assertEquals("vehicle", trips[0].modeGuess)
        assertTrue(trips[0].p5Kmh < 6.0 && trips[0].p95Kmh > 40.0)
        // a jam only (no fast part): the state and the missing steps still say vehicle
        val j = oneTrip(15, 5.0, "vehicle", stepsPerS = 0.0)
        assertEquals("vehicle", j.modeGuess)
    }

    @Test
    fun `a train with a GPS gap is one vehicle trip with a flagged gap and a lower confidence`() {
        val s = Sim("2026-12-10T08:00:00Z")
        s.still(10)
        s.move(10, 85.0, "vehicle")
        s.gap(12, "no_fix", metres = 17_000.0, movement = "vehicle") // tunnel: the next fix is 17 km farther
        s.move(10, 85.0, "vehicle")
        s.still(10)
        val d = day(s)
        val trips = d.trips.filter { !it.gapOnly }
        assertEquals(1, trips.size)
        val t = trips[0]
        assertEquals("vehicle", t.modeGuess)
        assertEquals(1, t.gaps.size)
        assertEquals("vehicle", t.gaps[0].movement)
        assertTrue("less sure than a trip without a gap: ${t.confidence}", t.confidence!! <= 0.85)
        assertTrue(d.atLeast)
        // only the continuous parts count as distance (about 28 km, never the 17 km across the gap)
        assertTrue("distance ${t.distanceM}", t.distanceM in 25_000..30_000)
    }

    @Test
    fun `a slow bike and a fast walk are told apart by the steps`() {
        val bike = oneTrip(20, 9.0, "walking", stepsPerS = 0.0)    // 9 km/h, no steps: a bike
        val walk = oneTrip(20, 6.0, "walking", stepsPerS = 2.0)    // 6 km/h, 2 steps per second: a fast walk
        assertEquals("bike", bike.modeGuess)
        assertEquals("walk", walk.modeGuess)
        // Without steps the walk is still a walk (below the walking limit) and the slow bike is not claimed
        assertEquals("walk", oneTrip(20, 6.0, "walking").modeGuess)
        assertTrue(oneTrip(20, 9.0, "walking").confidence!! <= 0.5)
    }

    @Test
    fun `a very short trip never gets a high confidence`() {
        val s = Sim("2026-12-10T08:00:00Z")
        s.still(10)
        s.move(1, 18.0, "vehicle", stepsPerS = 0.0)
        s.still(10)
        val short = day(s).trips.firstOrNull { !it.gapOnly }
        if (short != null) assertTrue("conf ${short.confidence}", short.confidence!! <= 0.4)
    }

    @Test
    fun `thresholds are settings and a different setting changes the guess`() {
        val strict = DayParams(guess = GuessParams(walkMaxKmh = 4.0))
        val s = Sim("2026-12-10T08:00:00Z")
        s.still(10); s.move(15, 5.0, "walking"); s.still(10)
        assertEquals("walk", day(s).trips.first { !it.gapOnly }.modeGuess)
        assertEquals("run", day(s, params = strict).trips.first { !it.gapOnly }.modeGuess)
        assertTrue(GuessParams().fingerprint() != GuessParams(walkMaxKmh = 4.0).fingerprint())
    }

    @Test
    fun `a stored trip is re-guessed from its own evidence, without the trace, keeping the owner's choice`() {
        val old = Trip(1, 0, 600_000, "vehicle", null, "car", 3000, 600, 18.0, 17.0, 18.0, 19.0, listOf(18 to 600L), null, emptyList())
        val g = ActivityGuess.reguess(old, GuessParams())
        assertEquals("bike", g.modeGuess)           // 18 km/h, a vehicle state, no steps: a bike, as the new rule says
        assertEquals("car", g.modeUser)             // the correction stays
        assertEquals(GuessParams().fingerprint(), g.guessFp)
        assertNotNull(g.confidence)
        val back = Trip.fromJson(JSONObject(g.toJson().toString()))
        assertEquals("vehicle", back.mode); assertEquals("car", back.modeUser); assertEquals("bike", back.modeGuess)
        // a day built before D6 is re-guessed once; a second pass changes nothing
        val d = DaySummary("2026-12-10", 0, 1, 0, true, false, null, Totals(600, 0, 0, 3000), mapOf("car" to ModeTotals(600, 3000, 1, listOf(18 to 600L))), emptyList(), listOf(old))
        val n = DayBuilder.reguessed(d, GuessParams())!!
        assertTrue(n.final); assertEquals(2, n.rev); assertEquals(3000L, n.totals.distanceM)
        assertNull(DayBuilder.reguessed(n, GuessParams()))
        assertNotNull(DayBuilder.reguessed(n, GuessParams(bikeMaxKmh = 12.0)))
    }

    @Test
    fun `the owner's activity replaces the guess in every total and survives rebuilds`() {
        val s = Sim("2026-12-10T08:00:00Z")
        s.still(10); s.move(20, 18.0, "vehicle"); s.still(10); s.move(10, 4.5, "walking"); s.still(10)
        val first = day(s)
        val bike = first.trips.first { it.modeGuess == "bike" }
        val changed = DayBuilder.withTripMode(first, bike.id, "car")
        assertEquals("vehicle", changed.trips.first { it.id == bike.id }.mode) // FB6: an old "car" is a vehicle
        assertEquals("bike", changed.trips.first { it.id == bike.id }.modeGuess) // the original guess is kept
        assertTrue(changed.byMode.containsKey("vehicle")); assertTrue(!changed.byMode.containsKey("bike"))
        assertEquals(first.totals.distanceM, changed.totals.distanceM)
        assertEquals(first.rev + 1, changed.rev)
        // rebuild with later points added (today still grows): same trip start, the choice stays
        s.move(5, 4.5, "walking"); s.still(5)
        val rebuilt = day(s, previous = mapOf(changed.date to changed))
        assertEquals("car", rebuilt.trips.first { it.id == bike.id }.modeUser)
        assertTrue(rebuilt.byMode.containsKey("vehicle"))
        // back to the guess
        assertNull(DayBuilder.withTripMode(rebuilt, bike.id, null).trips.first { it.id == bike.id }.modeUser)
        // UI-A2: never a question mark; the label is bold once the user chose it
        assertTrue(DayText.tripBold(rebuilt.trips.first { it.id == bike.id })); assertTrue(!DayText.tripBold(first.trips.first { it.id == bike.id }))
        assertEquals("Vehicle", DayText.tripLabel(rebuilt.trips.first { it.id == bike.id }))
        assertEquals("Bike", DayText.tripLabel(first.trips.first { it.id == bike.id }))
    }

    @Test
    fun `a correction follows a trip whose start moved or that was split`() {
        val prev = Trip(1000, 1000, 5000, "bike", 0.8, "train", 1, 1, 1.0, 1.0, 1.0, 1.0, emptyList(), null, emptyList())
        fun fresh(id: Long, start: Long, end: Long) = Trip(id, start, end, "bike", 0.8, null, 1, 1, 1.0, 1.0, 1.0, 1.0, emptyList(), null, emptyList())
        val claimed = HashSet<Long>()
        assertEquals("train", DayBuilder.correctionFor(fresh(1200, 1200, 5000), listOf(prev), claimed)) // start moved
        assertNull(DayBuilder.correctionFor(fresh(1300, 1300, 5000), listOf(prev), claimed))            // already used once
        assertNull(DayBuilder.correctionFor(fresh(9000, 9000, 12000), listOf(prev), HashSet()))          // a different trip
        assertEquals("train", DayBuilder.correctionFor(fresh(1000, 1000, 2500), listOf(prev), HashSet())) // split: the first part keeps it
    }
}
