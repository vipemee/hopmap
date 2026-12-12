package io.github.vipemee.hopmap.days

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/** Owner request 2026-12-12: the timeline of TODAY lists no "Not recorded" row; other days keep them. */
class TodayTimelineTest {
    private val utc: ZoneId = ZoneId.of("UTC")
    private val p = DayParams()

    @Test
    fun `today has no not-recorded row, an older day keeps it`() {
        val s = Sim("2026-12-10T08:00:00Z")
        s.still(30); s.move(10, 5.0, "walking"); s.gap(30, "no_fix"); s.move(10, 5.0, "walking"); s.still(30)
        val day = DayBuilder.build(s.fixes, p, utc, PlaceTable(emptyList(), p.stayRadiusM),
            java.time.Instant.parse("2027-01-01T00:00:00Z").toEpochMilli(), emptyMap(), emptyMap())["2026-12-10"]!!
        val date = LocalDate.parse("2026-12-10")
        assertTrue(DayTimeline.rows(day, null, utc, emptyMap()).any { it.kind == TimelineRow.Kind.GAP })
        assertTrue(DayTimeline.rows(day, null, utc, emptyMap(), date.plusDays(1)).any { it.kind == TimelineRow.Kind.GAP }) // another day is today
        val today = DayTimeline.rows(day, null, utc, emptyMap(), date)
        assertEquals(0, today.count { it.kind == TimelineRow.Kind.GAP })
        assertTrue(today.any { it.kind == TimelineRow.Kind.TRIP })
    }
}
