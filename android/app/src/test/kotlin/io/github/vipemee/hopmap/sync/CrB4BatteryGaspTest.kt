package io.github.vipemee.hopmap.sync

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** CR-B4: the battery_low warning no longer stays for ever when BATTERY_OKAY was missed. */
class CrB4BatteryGaspTest {
    @Test fun `low battery ends when charging or back above the level`() {
        assertTrue(GaspPolicy.batteryRecovered("battery_low", 8, charging = true, okPct = 20))
        assertTrue(GaspPolicy.batteryRecovered("battery_low", 20, charging = false, okPct = 20))
        assertFalse(GaspPolicy.batteryRecovered("battery_low", 12, charging = false, okPct = 20))
    }

    @Test fun `other gasps are not touched by the battery`() {
        assertFalse(GaspPolicy.batteryRecovered("shutdown", 90, charging = true, okPct = 20))
        assertFalse(GaspPolicy.batteryRecovered(null, 90, charging = true, okPct = 20))
    }
}
