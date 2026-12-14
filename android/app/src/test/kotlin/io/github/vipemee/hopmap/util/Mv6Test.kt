package io.github.vipemee.hopmap.util

import io.github.vipemee.hopmap.location.GnssProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** MV6: logging that explains a day afterwards. Pure parts only; no coordinates anywhere. */
class Mv6Test {

    @Test
    fun `a repeated line is shown once per window and the next one says how many were left out`() {
        var now = 1_000_000L
        val t = LogThrottle { now }
        assertEquals("", t.pass("a", 300_000L))
        now += 60_000; assertNull(t.pass("a", 300_000L))
        now += 60_000; assertNull(t.pass("a", 300_000L))
        assertEquals("", t.pass("b", 300_000L)) // another key is independent
        now += 200_000
        assertEquals(" (+2 similar not shown)", t.pass("a", 300_000L))
        now += 10_000; assertNull(t.pass("a", 300_000L))
    }

    @Test
    fun `window 0 turns the throttle off`() {
        val t = LogThrottle { 5L }
        assertEquals("", t.pass("a", 0L)); assertEquals("", t.pass("a", 0L))
    }

    @Test
    fun `the cycle ring line has buckets and no coordinates`() {
        val l = CycleRing.format(1_797_000_000_000L, "gps", 12.4f, "ACCEPT", "vehicle")
        assertTrue(l, l.contains("gps acc=<=20 verdict=accept state=vehicle"))
        assertTrue(CycleRing.format(0L, "fused", 250f, "REJECT_COARSE", "walking").contains("acc=<=1000 verdict=coarse"))
        assertTrue(CycleRing.format(0L, null, null, "no_fix", "stopped").contains("none acc=none verdict=no_fix"))
        assertFalse(l.contains("lat") || l.contains("lon"))
        assertEquals("<=10", CycleRing.bucket(3f)); assertEquals(">1000", CycleRing.bucket(5000f))
    }

    @Test
    fun `the ring keeps only the last lines`() {
        val text = (1..10).joinToString("\n") { "l$it" } + "\n"
        assertEquals("l8\nl9\nl10", CycleRing.trim(text, 3))
        assertEquals("", CycleRing.trim(text, 0))
        assertEquals(10, CycleRing.trim(text, 50).lines().size)
        // a day of 3-minute cycles is 480 lines, about 25 KB: the default of 1500 lines stays under 100 KB
        assertTrue(CycleRing.format(0L, "gps", 5f, "ACCEPT", "vehicle").length < 70)
    }

    @Test
    fun `battery and gnss texts`() {
        assertEquals("battery=87% plugged=usb", BatteryInfo.format(BatteryInfo.Info(87, "usb")))
        assertEquals("battery=? plugged=unknown", BatteryInfo.format(BatteryInfo.Info(null, "unknown")))
        assertEquals("satellites used=3 seen=11 first_fix=12.3 s", GnssProbe.format(3, 11, 12_345))
        assertEquals("satellites used=- seen=- first_fix=-", GnssProbe.format(-1, -1, -1))
    }

    @Test
    fun `the hourly line carries the extra text and the hist counters`() {
        var now = 1_000L
        val lines = ArrayList<String>()
        val s = UsageStats({ now }, { lines += it }, 3_600_000L)
        s.extra = { "battery=50% plugged=no" }
        s.histBatch(2)
        now += 3_600_000L
        s.flush()
        assertTrue(lines[0], lines[0].contains("battery=50% plugged=no"))
        assertTrue(lines[0], lines[0].contains("hist_batches=1 hist_names_taken=2"))
    }
}
