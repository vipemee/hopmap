package io.github.vipemee.hopmap.days

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/** D6-5: consecutive trips of the same effective activity are shown as one (synthetic data only). */
class TripMergeTest {
    init { io.github.vipemee.hopmap.i18n.TestStrings.install() }

    private val utc: ZoneId = ZoneId.of("UTC")
    private val p = DayParams()
    private val tol = p.stayMinS * 1000

    private fun build(f: List<Fix>) = DayBuilder.build(f, p, utc, PlaceTable(emptyList(), p.stayRadiusM),
        java.time.Instant.parse("2027-01-01T00:00:00Z").toEpochMilli(), emptyMap(), emptyMap())

    /** still, walk, vehicle, walk, still. */
    private fun wvw(): Pair<Sim, DaySummary> {
        val s = Sim("2026-12-10T08:00:00Z")
        s.still(30); s.move(10, 5.0, "walking"); s.move(20, 50.0, "vehicle"); s.move(10, 5.0, "walking"); s.still(30)
        return s to build(s.fixes)["2026-12-10"]!!
    }

    private fun trip(id: Long, start: Long, end: Long, mode: String, gaps: List<Gap> = emptyList(), user: String? = null) =
        Trip(id, start, end, mode, 0.8, user, 1000, 600, 6.0, 4.0, 6.0, 8.0, listOf(6 to 600L), null, gaps)

    @Test
    fun `walk vehicle walk, the middle corrected to walk, is one walk trip`() {
        val (_, day) = wvw()
        assertEquals(listOf("walk", "vehicle", "walk"), day.trips.map { it.modeGuess })
        assertEquals(3, day.trips.size) // nothing merged before the correction
        val fixed = DayBuilder.withTripMode(day, day.trips[1].id, "walk", tol)
        assertEquals(3, fixed.trips.size) // the stored trips stay (non-destructive)
        val view = fixed.merged(tol)
        assertEquals(1, view.trips.size)
        val m = view.trips[0]
        assertEquals(3, m.parts)
        assertEquals(day.trips.map { it.id }, m.partIds)
        assertEquals(day.trips.first().start, m.start)
        assertEquals(day.trips.last().end, m.end)
        assertEquals(day.trips.sumOf { it.distanceM }, m.distanceM)
        assertEquals(day.trips.sumOf { it.movingS }, m.movingS)
        assertEquals("walk", m.mode)
        assertEquals(1, fixed.byMode["walk"]!!.trips) // one trip in the statistics
        assertNull(fixed.byMode["vehicle"])
        assertEquals(day.totals.distanceM, fixed.totals.distanceM)
    }

    @Test
    fun `merged histogram and percentiles come from the merged data`() {
        val (_, day) = wvw()
        val m = TripMerge.combine(day.trips)
        val sum = HashMap<Int, Long>()
        day.trips.forEach { Hist.merge(sum, it.hist) }
        assertEquals(Hist.sorted(sum), m.hist)
        assertEquals(Hist.percentile(m.hist, 0.5), m.p50Kmh, 0.1)
        assertEquals(Hist.percentile(m.hist, 0.95), m.p95Kmh, 0.1)
        assertEquals(Hist.percentile(m.hist, 0.05), m.p5Kmh, 0.1)
        val mean = day.trips.sumOf { it.distanceM }.toDouble() / day.trips.sumOf { it.movingS } * 3.6
        assertEquals(mean, m.meanKmh, 0.1)
    }

    @Test
    fun `statistics and GPX of a merged trip equal those of the same trip recorded as one`() {
        // Same walk at the same speed, once as three pieces labelled walking, once as one piece.
        val a = Sim("2026-12-10T08:00:00Z"); a.still(30); a.move(10, 5.0, "walking"); a.move(20, 5.0, "walking"); a.move(10, 5.0, "walking"); a.still(30)
        val b = Sim("2026-12-10T08:00:00Z"); b.still(30); b.move(40, 5.0, "walking"); b.still(30)
        val one = build(b.fixes)["2026-12-10"]!!
        // Force three stored trips by cutting the same walk into parts of the same mode (as after a correction).
        val whole = one.trips.single()
        val cut = listOf(
            trip(whole.id, whole.start, whole.start + 600_000, "walk"),
            trip(whole.id + 1, whole.start + 600_000, whole.start + 1_800_000, "walk"),
            trip(whole.id + 2, whole.start + 1_800_000, whole.end, "walk"),
        )
        val merged = TripMerge.merge(cut, one.stays, tol)
        assertEquals(1, merged.size)
        assertEquals(whole.start, merged[0].start); assertEquals(whole.end, merged[0].end)
        // GPX: the track of a trip is the filtered fixes between its start and end, so it is the same one track.
        val ptsMerged = b.fixes.filter { it.t in merged[0].start..merged[0].end }
        val ptsOne = b.fixes.filter { it.t in whole.start..whole.end }
        assertEquals(ptsOne.size, ptsMerged.size)
        assertEquals(1, GpxWriter.segments(ptsMerged, p.hardGapS).size)
        // The three-piece recording gives the same single trip as well.
        assertEquals(1, build(a.fixes)["2026-12-10"]!!.trips.size)
    }

    @Test
    fun `a stay between the trips keeps them apart`() {
        val s = Sim("2026-12-10T08:00:00Z")
        s.still(30); s.move(10, 5.0, "walking"); s.move(20, 50.0, "vehicle"); s.still(20); s.move(10, 5.0, "walking"); s.still(30)
        val day = build(s.fixes)["2026-12-10"]!!
        assertEquals(3, day.trips.size)
        val fixed = DayBuilder.withTripMode(day, day.trips[1].id, "walk", tol)
        val view = fixed.merged(tol)
        assertEquals(2, view.trips.size) // walk+walk merged, the third one is behind a stay
        assertEquals(listOf(2, 1), view.trips.map { it.parts })
        assertEquals(2, fixed.byMode["walk"]!!.trips)
    }

    @Test
    fun `a flagged gap between the trips keeps them apart`() {
        val g = Gap(1_000_000L, 1_060_000L, "location_off", null)
        val a = trip(1, 0, 1_060_000L, "walk", gaps = listOf(g)) // the gap ends exactly where the next trip starts
        val b = trip(2, 1_060_000L, 2_000_000L, "walk")
        assertEquals(2, TripMerge.merge(listOf(a, b), emptyList(), tol).size)
        val c = trip(3, 0, 1_000_000L, "walk")
        val d = trip(4, 1_000_000L, 2_000_000L, "walk", gaps = listOf(Gap(1_000_000L, 1_100_000L, "no_fix", null)))
        assertEquals(2, TripMerge.merge(listOf(c, d), emptyList(), tol).size)
        // A gap-only trip between two walks separates them.
        val gapOnly = Trip(9, 1_000_000L, 1_000_000L, "unknown", null, null, 0, 0, 0.0, 0.0, 0.0, 0.0, emptyList(), null, listOf(Gap(1_000_000L, 1_100_000L, "no_fix", null)))
        assertEquals(3, TripMerge.merge(listOf(trip(1, 0, 1_000_000L, "walk"), gapOnly, trip(2, 1_100_000L, 2_000_000L, "walk")), emptyList(), tol).size)
        // A gap INSIDE a part stays in the merged trip.
        val inside = trip(5, 0, 1_000_000L, "walk", gaps = listOf(Gap(100_000L, 200_000L, "no_fix", null)))
        val merged = TripMerge.merge(listOf(inside, trip(6, 1_000_000L, 2_000_000L, "walk")), emptyList(), tol).single()
        assertEquals(1, merged.gaps.size)
        assertTrue(merged.partial)
    }

    @Test
    fun `a silence longer than the pause tolerance keeps them apart, a shorter one does not`() {
        val a = trip(1, 0, 1_000_000L, "walk")
        assertEquals(1, TripMerge.merge(listOf(a, trip(2, 1_000_000L + tol, 2_000_000L, "walk")), emptyList(), tol).size)
        assertEquals(2, TripMerge.merge(listOf(a, trip(2, 1_000_000L + tol + 1, 2_000_000L, "walk")), emptyList(), tol).size)
    }

    @Test
    fun `a trip is never merged across midnight`() {
        val s = Sim("2026-12-10T23:00:00Z")
        s.still(10); s.move(40, 5.0, "walking"); s.move(30, 50.0, "vehicle"); s.move(30, 5.0, "walking"); s.still(30)
        val days = build(s.fixes)
        val d10 = days["2026-12-10"]!!
        val d11 = days["2026-12-11"]!!
        assertEquals(listOf("walk", "vehicle"), d10.trips.map { it.modeGuess })
        assertEquals(listOf("walk"), d11.trips.map { it.modeGuess }) // starts after midnight: another day
        val v10 = DayBuilder.withTripMode(d10, d10.trips[1].id, "walk", tol).merged(tol)
        assertEquals(1, v10.trips.size) // inside its own day the two walks join...
        assertEquals(1, d11.merged(tol).trips.size) // ...but the one of the next day is a trip of its own
        assertEquals(v10.trips[0].end, d11.trips[0].start) // although they touch
    }

    @Test
    fun `undoing the correction splits the trips again`() {
        val (_, day) = wvw()
        val fixed = DayBuilder.withTripMode(day, day.trips[1].id, "walk", tol)
        assertEquals(1, fixed.merged(tol).trips.size)
        val undone = DayBuilder.withTripMode(fixed, day.trips[1].id, null, tol)
        assertEquals(3, undone.merged(tol).trips.size)
        assertEquals(1, undone.byMode["vehicle"]!!.trips)
        assertEquals(2, undone.byMode["walk"]!!.trips)
    }

    @Test
    fun `two corrections in a row, the second one applies to every part and survives a reload`() {
        val (_, day) = wvw()
        val fixed = DayBuilder.withTripMode(day, day.trips[1].id, "walk", tol)
        val mergedId = fixed.merged(tol).trips.single().id
        val bike = DayBuilder.withTripMode(fixed, mergedId, "bike", tol)
        assertTrue(bike.trips.all { it.modeUser == "bike" })
        assertEquals(1, bike.merged(tol).trips.single().parts - 2)
        assertEquals(1, bike.byMode["bike"]!!.trips)
        // Stored JSON holds the three parts; the view's JSON carries only the optional `parts` count and no partIds.
        val reloaded = DaySummary.fromJson(JSONObject(bike.toJson().toString()))!!
        assertEquals(3, reloaded.trips.size)
        val viewJson = bike.merged(tol).toJson().getJSONArray("trips").getJSONObject(0)
        assertEquals(3, viewJson.getInt("parts"))
        assertFalse(viewJson.has("part_ids") || viewJson.has("partIds"))
        assertFalse(day.toJson().getJSONArray("trips").getJSONObject(0).has("parts")) // a single trip has no `parts`
    }

    @Test
    fun `correcting a neighbour so that it differs splits again, and a rebuild keeps the corrections`() {
        val (s, day) = wvw()
        val fixed = DayBuilder.withTripMode(day, day.trips[1].id, "walk", tol)
        // The last stored part now differs (a correction carried over by a rebuild, not a tap on the merged trip).
        val neighbour = DaySummary(fixed.date, fixed.tzOffsetMin, fixed.rev, fixed.builtAt, fixed.final, fixed.atLeast, fixed.steps, fixed.totals,
            fixed.byMode, fixed.stays, fixed.trips.mapIndexed { i, t -> if (i == 2) t.withModeUser("bike") else t }, false)
        val view = neighbour.merged(tol)
        assertEquals(listOf("walk", "bike"), view.trips.map { it.mode })
        assertEquals(listOf(2, 1), view.trips.map { it.parts })
        // A rebuild of the day from the same points carries every part's correction over (keyed by start).
        val again = DayBuilder.build(s.fixes, p, utc, PlaceTable(emptyList(), p.stayRadiusM),
            java.time.Instant.parse("2027-01-01T00:00:00Z").toEpochMilli(), emptyMap(), mapOf("2026-12-10" to neighbour))["2026-12-10"]!!
        assertEquals(listOf("walk", "walk", "bike"), again.trips.map { it.mode })
        assertEquals(listOf(2, 1), again.merged(tol).trips.map { it.parts })
    }

    @Test
    fun `corrections are marked, not guessed, and the merged label uses the corrected activity`() {
        val (_, day) = wvw()
        val fixed = DayBuilder.withTripMode(day, day.trips[1].id, "walk", tol).merged(tol)
        val m = fixed.trips.single()
        assertEquals("walk", m.modeUser) // some part was corrected
        assertEquals("Walk", DayText.tripLabel(m))
        val untouched = TripMerge.merge(listOf(trip(1, 0, 1000, "walk"), trip(2, 1000, 2000, "walk")), emptyList(), tol).single()
        assertNull(untouched.modeUser) // two guesses that agree stay a guess
        assertEquals(2, untouched.parts)
    }
}
