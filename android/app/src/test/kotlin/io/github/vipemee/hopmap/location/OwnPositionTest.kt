package io.github.vipemee.hopmap.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** FB2: an upload sends the newest point of this phone, never an older one than before. */
class OwnPositionTest {
    private class F(val t: Long, val acc: Float, val gps: Boolean = true)

    private fun newest(after: Long, vararg f: F) = OwnPosition.newestGood(f.toList(), after, 20f, { it.t }, { it.acc }, { it.gps })?.t

    private fun point(ts: String, replaced: String? = null) =
        """{"geometry":{"type":"Point","coordinates":[2.0,1.0]},"properties":{"timestamp":"$ts"${replaced?.let { ",\"replaced_timestamp\":\"$it\"" } ?: ""}}}"""

    @Test fun `the newest precise GPS point waiting for the next cycle is taken`() {
        assertEquals(3_000L, newest(1_000L, F(2_000L, 5f), F(3_000L, 6f), F(4_000L, 80f), F(5_000L, 5f, gps = false)))
    }

    @Test fun `nothing later than the last position gives nothing`() {
        assertEquals(null, newest(3_000L, F(2_000L, 5f), F(3_000L, 6f)))
        assertEquals(null, newest(0L))
    }

    @Test fun `the last position only moves forward`() {
        val a = point("2026-01-01T10:00:00.000Z")
        val b = point("2026-01-01T10:00:10.000Z")
        assertTrue(OwnPosition.isNewer(null, a))
        assertTrue(OwnPosition.isNewer(a, b))
        assertFalse(OwnPosition.isNewer(b, a))
        assertFalse(OwnPosition.isNewer(a, a))
        // A kept point counts from the measurement that confirmed it.
        assertFalse(OwnPosition.isNewer(point("2026-01-01T10:00:00.000Z", "2026-01-01T10:00:20.000Z"), b))
        assertFalse(OwnPosition.isNewer(a, "no json"))
    }
}
