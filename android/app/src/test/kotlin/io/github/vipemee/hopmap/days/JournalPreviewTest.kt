package io.github.vipemee.hopmap.days

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

class JournalPreviewTest {
    init { io.github.vipemee.hopmap.i18n.TestStrings.install() }

    private val today = LocalDate.of(2026, 12, 12)
    private fun day(date: String, movingS: Long, m: Long, steps: Long? = null) = DaySummary(
        date, 0, 1, 0L, true, false, steps, Totals(movingS, 0, 0, m), emptyMap(), emptyList(), emptyList(),
    )

    @Test fun `days line has today's distance and steps`() {
        assertEquals("Today: 3.2 km, 4,210 steps", JournalPreview.days(listOf(day("2026-12-12", 600, 3200, 4210)), today))
        assertEquals("Today: 4,210 steps", JournalPreview.days(listOf(day("2026-12-12", 0, 0, 4210)), today))
        assertEquals("Today: nothing recorded yet", JournalPreview.days(listOf(day("2026-12-11", 600, 3200)), today))
    }

    @Test fun `stats line covers seven days including today`() {
        val d = listOf(day("2026-12-12", 3600, 1000), day("2026-12-06", 3600, 1000), day("2026-12-05", 99999, 1000))
        assertEquals("Last 7 days: 2 h in transit", JournalPreview.stats(d, today))
        assertEquals("Last 7 days: no trip", JournalPreview.stats(emptyList(), today))
    }
}
