package io.github.vipemee.hopmap.days

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/** OD-3 (owner decision 2026-12-13): no "Not recorded" row on any day; the gap flags stay in the stored data. */
class TodayTimelineTest {
    private val utc: ZoneId = ZoneId.of("UTC")
    private val p = DayParams()

    @Test
    fun `no day lists a not-recorded row, the gap stays in the stored summary`() {
        val s = Sim("2026-12-10T08:00:00Z")
        s.still(30); s.move(10, 5.0, "walking"); s.gap(30, "no_fix"); s.move(10, 5.0, "walking"); s.still(30)
        val day = DayBuilder.build(s.fixes, p, utc, PlaceTable(emptyList(), p.stayRadiusM),
            java.time.Instant.parse("2027-01-01T00:00:00Z").toEpochMilli(), emptyMap(), emptyMap())["2026-12-10"]!!
        val stored = (day.stays.flatMap { it.gaps } + day.trips.flatMap { it.gaps })
        assertTrue("the gap flag is still stored", stored.isNotEmpty())
        assertTrue(day.totals.gapS > 0L)
        val rows = DayTimeline.rows(day, null, utc, emptyMap())
        assertTrue(rows.isNotEmpty())
        assertTrue(rows.any { it.kind == TimelineRow.Kind.TRIP })
        for (r in rows) {
            assertFalse(r.left, r.left.contains("Not recorded", ignoreCase = true))
            assertFalse(r.right, r.right.contains("Not recorded", ignoreCase = true))
        }
    }
}
