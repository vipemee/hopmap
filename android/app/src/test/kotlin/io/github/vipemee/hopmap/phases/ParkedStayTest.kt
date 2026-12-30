package io.github.vipemee.hopmap.phases

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** D2 of docs/AUDIT-RECORDING.md: the day view and the labels of the points say "parking" by the same rule. */
class ParkedStayTest {
    private fun rule() = ParkedStay(setOf(100L))

    @Test fun `the stay after the drive of a parking record is the parking`() {
        val r = rule(); r.trip(100L, "vehicle", false)
        assertTrue(r.stay())
        assertFalse(r.stay()) // only the first one
    }

    @Test fun `a drive that the owner corrected to a bike parked no car`() {
        val r = rule(); r.trip(100L, "bike", false)
        assertFalse(r.stay())
    }

    @Test fun `a hole without any point between the drive and the stay changes nothing`() {
        val r = rule(); r.trip(100L, "vehicle", false); r.trip(200L, "unknown", true)
        assertTrue(r.stay())
    }

    @Test fun `another drive, or another trip since, is not that parking`() {
        val r = rule(); r.trip(200L, "vehicle", false)
        assertFalse(r.stay())
        r.trip(100L, "vehicle", false); r.trip(300L, "walk", false)
        assertFalse(r.stay())
    }
}
