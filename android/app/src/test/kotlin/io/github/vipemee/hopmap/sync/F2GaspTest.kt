package io.github.vipemee.hopmap.sync

import io.github.vipemee.hopmap.sync.GaspPolicy.Boot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** F2: a shutdown gasp must not outlive the boot it was written in (138 status writes said last_gasp for 27 h after a restart). */
class F2GaspTest {
    private val boot5 = Boot(5, 1_000_000L)
    private val boot6 = Boot(6, 9_000_000L)

    @Test fun `a shutdown gasp is kept within the same boot`() {
        assertEquals("shutdown", GaspPolicy.effective("shutdown", boot5, boot5))
    }

    @Test fun `a shutdown gasp is dropped at the first status of a new boot`() {
        assertNull(GaspPolicy.effective("shutdown", boot5, boot6))
    }

    @Test fun `a stored gasp from before the boot was recorded is dropped (migration)`() {
        assertNull(GaspPolicy.effective("shutdown", null, boot6))
    }

    @Test fun `without a boot counter the boot time decides, with a tolerance`() {
        val a = Boot(-1, 1_000_000L)
        assertEquals("shutdown", GaspPolicy.effective("shutdown", a, Boot(-1, 1_060_000L)))
        assertNull(GaspPolicy.effective("shutdown", a, Boot(-1, 9_000_000L)))
    }

    @Test fun `battery_low is not tied to the boot`() {
        assertEquals("battery_low", GaspPolicy.effective("battery_low", boot5, boot6))
        assertNull(GaspPolicy.effective(null, boot5, boot6))
    }

    @Test fun `after the gasp is dropped the reason is none within one status`() {
        val gasp = GaspPolicy.effective("shutdown", boot5, boot6)
        val r = StatusReport.reasonOf(StatusReport.ReasonInput(lastGasp = gasp != null))
        assertEquals(StatusReport.NONE, r)
    }

    @Test fun `a dismissed warning stays hidden until the reason or its start changes`() {
        val key = GaspPolicy.dismissKey("battery_saver", 1000L)
        assertTrue(GaspPolicy.dismissed(key, "battery_saver", 1000L))
        assertFalse(GaspPolicy.dismissed(key, "battery_saver", 2000L))
        assertFalse(GaspPolicy.dismissed(key, "no_network", 1000L))
        assertFalse(GaspPolicy.dismissed(null, "battery_saver", 1000L))
    }
}
