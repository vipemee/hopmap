package io.github.vipemee.hopmap.days

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

/** UI-A1 (a plain "Vehicle" in the correction list) and UI-A2 (no "?", bold only when the user set the activity). Synthetic trips. */
class Ui1Test {
    init { io.github.vipemee.hopmap.i18n.TestStrings.install() }


    private val utc = ZoneOffset.UTC
    private val p = DayParams()
    private val now = java.time.Instant.parse("2026-12-11T12:00:00Z").toEpochMilli()

    private fun day(s: Sim): DaySummary =
        DayBuilder.build(s.fixes, p, utc, PlaceTable(emptyList(), p.stayRadiusM), now, emptyMap(), emptyMap())["2026-12-10"]!!

    private fun driveDay(): DaySummary {
        val s = Sim("2026-12-10T08:00:00Z")
        s.still(10); s.move(20, 40.0, "vehicle"); s.still(10)
        return day(s)
    }

    @Test
    fun `the correction list offers one Vehicle, between Bike and Train`() {
        val m = ActivityStyle.pickerModes
        assertTrue("vehicle" in m)
        assertEquals(m.indexOf("bike") + 1, m.indexOf("vehicle"))
        assertEquals(m.indexOf("vehicle") + 1, m.indexOf("train"))
        assertEquals("Vehicle", DayText.modeLabel("vehicle"))
        assertTrue("car and other vehicle are Vehicle", "car" !in m && "other_vehicle" !in m)
    }

    @Test
    fun `choosing Vehicle on a guessed vehicle trip validates it without a sub-type`() {
        val d = driveDay()
        val t = d.trips.first { !it.gapOnly }
        assertEquals("vehicle", t.mode)
        assertEquals(null, t.modeUser)
        assertFalse(DayText.tripBold(t))
        val v = DayBuilder.withTripMode(d, t.id, "vehicle")
        val tv = v.trips.first { it.id == t.id }
        assertEquals("vehicle", tv.modeUser)
        assertEquals("vehicle", tv.mode)
        assertTrue(DayText.tripBold(tv))
        assertTrue(v.byMode.containsKey("vehicle") && !v.byMode.containsKey("car"))
        assertEquals(d.totals.distanceM, v.totals.distanceM)
    }

    @Test
    fun `no question mark anywhere, guessed or not`() {
        val d = driveDay()
        val t = d.trips.first { !it.gapOnly }
        assertEquals("Vehicle", DayText.tripLabel(t))
        assertEquals("Bus", DayText.tripLabel(DayBuilder.withTripMode(d, t.id, "bus").trips.first { it.id == t.id }))
        assertFalse(DayText.tripLabel(t).contains("?"))
        val rows = DayTimeline.rows(d, null, utc, emptyMap()) // the day timeline rows
        assertTrue(rows.none { it.left.contains("?") })
    }

    @Test
    fun `bold only when the user changed it, a changed trip is bold, back to the guess is normal again`() {
        val d = driveDay()
        val t = d.trips.first { !it.gapOnly }
        val c = DayBuilder.withTripMode(d, t.id, "bus")
        assertTrue(DayText.tripBold(c.trips.first { it.id == t.id }))
        val back = DayBuilder.withTripMode(c, t.id, null)
        assertFalse(DayText.tripBold(back.trips.first { it.id == t.id }))
    }

    @Test
    fun `a stats row is bold only when every trip of it was set by the user`() {
        val guessed = ModeStats("vehicle", 600, 3000, 2, 2, 0.0, 0.0, 0.0, 0.0)
        val mixed = ModeStats("vehicle", 600, 3000, 2, 1, 0.0, 0.0, 0.0, 0.0)
        val user = ModeStats("car", 600, 3000, 2, 0, 0.0, 0.0, 0.0, 0.0)
        assertFalse(DayText.statsBold(guessed))
        assertFalse(DayText.statsBold(mixed))
        assertTrue(DayText.statsBold(user))
        assertEquals("Vehicle", DayText.statsLabel(guessed))
    }
}
