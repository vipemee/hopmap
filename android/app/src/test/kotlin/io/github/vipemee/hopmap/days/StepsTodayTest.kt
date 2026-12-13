package io.github.vipemee.hopmap.days

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/** U4-3: today's total across midnight and a reboot, and when the chip is hidden. */
class StepsTodayTest {
    private val zone = ZoneId.of("Europe/Paris")
    private fun ms(h: Int, m: Int = 0) = ZonedDateTime.of(2026, 12, 12, h, m, 0, 0, zone).toInstant().toEpochMilli()

    @Test fun `stored plus live delta`() {
        assertEquals(4210L, StepsToday.total(4000, 10_000, ms(9), 10_210, ms(10), zone))
    }

    @Test fun `reboot restarts the counter, the live part is the counter itself`() {
        assertEquals(4050L, StepsToday.total(4000, 10_000, ms(9), 50, ms(10), zone))
    }

    @Test fun `a last stored read from before midnight adds no live part`() {
        val yesterday = ms(23, 50) - 24 * 3600_000L
        assertEquals(120L, StepsToday.total(120, 10_000, yesterday, 10_900, ms(0, 5), zone))
    }

    @Test fun `no baseline means no live part`() {
        assertEquals(300L, StepsToday.total(300, -1, 0, 99_999, ms(10), zone))
    }

    @Test fun `zero or unknown is hidden, never 0 steps`() {
        assertNull(StepsToday.total(0, -1, 0, 5, ms(10), zone))
        assertNull(StepsToday.total(0, 100, ms(9), 100, ms(10), zone))
        assertFalse(StepsToday.shown(true, true, null))
        assertFalse(StepsToday.shown(false, true, 500))   // permission missing
        assertFalse(StepsToday.shown(true, false, 500))   // switched off in Settings
        assertTrue(StepsToday.shown(true, true, 500))
    }
}
