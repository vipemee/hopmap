package io.github.vipemee.hopmap.days

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

/**
 * FX-C: a phone that sits still indoors for days. The F2 rule keeps its repeated network fixes out of the filtered trace
 * (stale repeat), so the days after the last accepted point have NO filtered point, only rejected raw ones. Those days must
 * still be listed as "Place 1 all day": one stay, no trip.
 */
class StillDaysTest {
    init { io.github.vipemee.hopmap.i18n.TestStrings.install() }

    private val zone: ZoneId = ZoneId.of("Europe/Paris")
    private val p = DayParams()
    private fun ms(iso: String) = Instant.parse(iso).toEpochMilli()

    /** A repeated network fix of the same place every [everyMin] minutes between the two instants. */
    private fun staleFixes(fromIso: String, toIso: String, everyMin: Int = 10, reason: String = "stale_repeat", movement: String = "stopped", lat: Double = 10.0): List<Fix> {
        val out = ArrayList<Fix>()
        var t = ms(fromIso)
        while (t <= ms(toIso)) { out.add(Fix(t, lat, -30.0, 12.0, null, movement, null, null, null, reason)); t += everyMin * 60_000L }
        return out
    }

    private fun filteredArrival(): List<Fix> {
        val s = Sim("2026-12-08T17:00:00Z")
        s.still(30)
        return s.fixes
    }

    @Test fun `still days with only rejected raw fixes are listed as one stay, no trip`() {
        val filtered = filteredArrival()
        val raw = staleFixes("2026-12-08T18:00:00Z", "2026-12-12T13:50:00Z")
        val all = StillEvidence.merge(filtered, raw, p.stayRadiusM)
        val now = ms("2026-12-12T14:00:00Z")
        val only = setOf("2026-12-08", "2026-12-09", "2026-12-10", "2026-12-11", "2026-12-12")
        val built = DayBuilder.build(all, p, zone, PlaceTable(emptyList(), p.stayRadiusM), now, emptyMap(), emptyMap(), only)
        for (d in only.sorted()) {
            val day = built[d]!!
            assertFalse("$d is empty", day.empty)
            assertEquals("$d stays", 1, day.stays.size)
            assertEquals("$d trips", 0, day.trips.size)
            assertEquals(1, day.stays[0].place)
            assertEquals("no trip", DayText.dayDetail(day))
        }
        // The days after the first are the continuation of the stay, cut at local midnight.
        assertFalse(built["2026-12-08"]!!.stays[0].cont)
        val mid = built["2026-12-10"]!!.stays[0]
        assertTrue(mid.cont)
        assertEquals(ms("2026-12-09T23:00:00Z"), mid.start)
        assertEquals(ms("2026-12-10T23:00:00Z"), mid.end)
        assertEquals(ms("2026-12-12T13:50:00Z"), built["2026-12-12"]!!.stays[0].end) // today: up to the last evidence
        assertEquals(24 * 3600L - 0, built["2026-12-10"]!!.totals.stillS)
        // The timeline shows ONE row for the day, not the previous stay tail plus the continuation.
        val rows = DayTimeline.rows(built["2026-12-10"]!!, built["2026-12-09"], zone, emptyMap())
        assertEquals(1, rows.size)
        assertEquals("Place 1", rows[0].left)
        // The continuation survives a JSON round trip.
        val back = DaySummary.fromJson(built["2026-12-10"]!!.toJson())!!
        assertTrue(back.stays[0].cont)
    }

    @Test fun `without the evidence those days have no stay (what the dev phone showed)`() {
        val now = ms("2026-12-12T14:00:00Z")
        val only = setOf("2026-12-08", "2026-12-09", "2026-12-12")
        val built = DayBuilder.build(filteredArrival(), p, zone, PlaceTable(emptyList(), p.stayRadiusM), now, emptyMap(), emptyMap(), only)
        assertTrue(built["2026-12-09"]!!.empty)
        assertTrue(built["2026-12-12"]!!.empty)
    }

    @Test fun `an empty marker is never written at a revision below the retry revision`() {
        val built = DayBuilder.build(emptyList(), p, zone, PlaceTable(emptyList(), p.stayRadiusM), ms("2026-12-12T14:00:00Z"), emptyMap(), emptyMap(), setOf("2026-12-11"))
        assertTrue(built["2026-12-11"]!!.empty)
        assertTrue(built["2026-12-11"]!!.rev >= DayBuilder.EMPTY_REV)
    }

    @Test fun `only same-place fixes rejected while stopped count`() {
        val filtered = filteredArrival()
        val near = staleFixes("2026-12-08T19:00:00Z", "2026-12-08T19:20:00Z")
        val far = staleFixes("2026-12-08T20:00:00Z", "2026-12-08T20:20:00Z", lat = 10.1) // a stale cache of another place
        val moving = staleFixes("2026-12-08T21:00:00Z", "2026-12-08T21:20:00Z", movement = "walking")
        val coarse = staleFixes("2026-12-08T22:00:00Z", "2026-12-08T22:20:00Z", reason = "coarse")
        val none = staleFixes("2026-12-08T22:30:00Z", "2026-12-08T22:50:00Z", reason = "")
        val all = StillEvidence.merge(filtered, (near + far + moving + coarse + none).sortedBy { it.t }, p.stayRadiusM)
        assertEquals(filtered.size + near.size, all.size)
        assertTrue(all.zipWithNext().all { it.first.t <= it.second.t })
        assertTrue(all.filter { it.t >= ms("2026-12-08T19:00:00Z") }.all { it.lat == 10.0 })
        assertNotNull(all.firstOrNull { it.t == near[0].t })
        assertNull(all.firstOrNull { it.t == far[0].t })
    }

    @Test fun `a gap flag stamped on a rejected fix is kept`() {
        val filtered = filteredArrival()
        val g = Fix(ms("2026-12-08T23:00:00Z"), 10.0, -30.0, 12.0, null, "stopped", "alarm_late", null, null, "stale_repeat")
        val all = StillEvidence.merge(filtered, listOf(g), p.stayRadiusM)
        assertEquals("alarm_late", all.last().gapReason)
        assertNull(all.last().rejected)
    }
}
