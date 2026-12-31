package io.github.vipemee.hopmap.days

import io.github.vipemee.hopmap.days.Direction.Turn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** GT: the straight direction to a target, on synthetic coordinates. */
class DirectionTest {
    private val lat0 = 45.0
    private val lon0 = 5.0
    private fun north(m: Double) = ReturnPath.P(lat0 + m / 111_195.0, lon0)
    private fun at(target: ReturnPath.P, was: Boolean = false, acc: Double = 5.0) = Direction.of(lat0, lon0, acc, target, was, 15.0, 30.0)

    @Test fun `distance and bearing to the target alone`() {
        val s = at(north(500.0))
        assertEquals(500.0, s.distanceM, 1.0)
        assertEquals(0.0, s.bearingDeg, 0.01)
        assertFalse(s.arrived)
        assertEquals(180.0, at(north(-500.0)).bearingDeg, 0.01)
    }

    @Test fun `arrival waits for the radius or the accuracy, and is not final`() {
        assertFalse(at(north(20.0)).arrived)
        assertTrue(at(north(14.0)).arrived)
        assertTrue("an imprecise position cannot tell better", at(north(20.0), acc = 25.0).arrived)
        assertTrue("no flicker at the edge", at(north(20.0), was = true).arrived)
        assertFalse("the target moved away", at(north(40.0), was = true).arrived)
        assertTrue(at(north(40.0), was = true, acc = 50.0).arrived)
    }

    @Test fun `turns in eight words`() {
        val words = mapOf(
            0.0 to Turn.AHEAD, 22.0 to Turn.AHEAD, -22.0 to Turn.AHEAD, 45.0 to Turn.AHEAD_RIGHT, 90.0 to Turn.RIGHT, 135.0 to Turn.BEHIND_RIGHT,
            180.0 to Turn.BEHIND, -179.0 to Turn.BEHIND, -135.0 to Turn.BEHIND_LEFT, -90.0 to Turn.LEFT, -45.0 to Turn.AHEAD_LEFT,
        )
        for ((angle, word) in words) assertEquals("$angle", word, Direction.turn(angle))
    }

    @Test fun `spoken distances are round`() {
        assertEquals(listOf(10L, 40L, 100L, 350L, 1000L, 2300L), listOf(2.0, 43.0, 98.0, 344.0, 990.0, 2345.0).map { Direction.spokenM(it) })
    }

    @Test fun `speech says what changed, and not too often`() {
        val p = SpokenPace(10_000L)
        assertEquals("a", p.next("a", 1_000L))
        assertNull(p.next("a", 60_000L))
        assertEquals("b", p.next("b", 61_000L))
        assertNull(p.next("c", 65_000L))
        assertEquals("there", p.next("there", 66_000L, urgent = true))
        assertNull(p.next("there", 90_000L, urgent = true))
        assertEquals("the direction is back", "c", p.next("c", 91_000L))
        assertNull(p.next("d", 92_000L))
    }
}
