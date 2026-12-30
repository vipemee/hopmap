package io.github.vipemee.hopmap.phases

import io.github.vipemee.hopmap.days.DayParams
import io.github.vipemee.hopmap.days.Sim
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** PH-1 and PH-5 on synthetic traces (invented coordinates). */
class PhaseLabelerTest {

    private val p = DayParams()

    private fun commute(): Sim {
        val s = Sim("2026-12-10T07:00:00Z")
        s.still(30)
        s.move(3, 4.5, "walking")
        s.move(25, 48.0, "vehicle")
        s.still(60)
        return s
    }

    @Test fun `rest then walk then drive then rest, one phase each, id = first point`() {
        val s = commute()
        val r = PhaseLabeler.label(s.fixes, p)
        assertEquals(listOf("rest", "walk", "vehicle", "rest"), r.phases.map { it.activity })
        for (ph in r.phases) assertEquals(ph.start, ph.phaseId)
        // Every point carries the phase it sits in, and the id is the timestamp of that phase's first point.
        for ((i, l) in r.labels.withIndex()) {
            val ph = r.phases.first { it.phaseId == l.phaseId }
            assertTrue(s.fixes[i].t in ph.start..ph.end)
            assertEquals(ph.activity, l.activity)
        }
        assertEquals(4, r.labels.map { it.phaseId }.distinct().size)
    }

    @Test fun `the last phase is live, the others are refined, complete-until is the last start`() {
        val s = commute()
        val r = PhaseLabeler.label(s.fixes, p)
        assertFalse(r.phases.last().refined)
        assertTrue(r.phases.dropLast(1).all { it.refined })
        assertEquals(r.phases.last().start, r.completeUntilTs)
        assertTrue(r.labels.last().refined.not())
        assertTrue(r.labels.first().refined)
    }

    @Test fun `an isolated wrong point takes its neighbours' activity`() {
        val s = Sim("2026-12-10T07:00:00Z")
        s.still(10)
        s.move(10, 4.5, "walking")
        s.add("vehicle")               // one stray vehicle word in the middle of a walk
        s.move(10, 4.5, "walking")
        s.still(30)
        val r = PhaseLabeler.label(s.fixes, p)
        val strayIdx = s.fixes.indexOfFirst { it.movement == "vehicle" }
        assertEquals("walk", r.labels[strayIdx].activity)
        assertEquals(r.labels[strayIdx - 1].phaseId, r.labels[strayIdx].phaseId)
        assertEquals(r.labels[strayIdx + 1].phaseId, r.labels[strayIdx].phaseId)
        assertTrue(r.labels[strayIdx].refined)
    }

    @Test fun `the owner's correction wins and is stated as user_activity`() {
        val s = commute()
        val first = PhaseLabeler.label(s.fixes, p)
        val drive = first.phases.first { it.activity == "vehicle" }
        val r = PhaseLabeler.label(s.fixes, p, userModes = mapOf(drive.start to "train"))
        val ph = r.phases.first { it.phaseId == drive.phaseId }
        assertEquals("vehicle", ph.userActivity)
        assertTrue(ph.refined)
        // A correction to "other" reads as unknown and still wins over the algorithm.
        val r2 = PhaseLabeler.label(s.fixes, p, userModes = mapOf(drive.start to "other"))
        assertEquals("unknown", r2.phases.first { it.phaseId == drive.phaseId }.userActivity)
        assertEquals("unknown", r2.labels[s.fixes.indexOfFirst { it.t == drive.start + 60_000L }].activity)
    }

    @Test fun `a stay after a drive that a parking record ended is parking`() {
        val s = commute()
        val first = PhaseLabeler.label(s.fixes, p)
        val drive = first.phases.first { it.activity == "vehicle" }
        val r = PhaseLabeler.label(s.fixes, p, parkingTripStarts = setOf(drive.start))
        assertEquals(listOf("rest", "walk", "vehicle", "parking"), r.phases.map { it.activity })
    }

    @Test fun `D2, a drive that the owner corrected to a bike is not followed by a parking`() {
        val s = commute()
        val drive = PhaseLabeler.label(s.fixes, p).phases.first { it.activity == "vehicle" }
        val r = PhaseLabeler.label(s.fixes, p, parkingTripStarts = setOf(drive.start), userModes = mapOf(drive.start to "bike"))
        assertEquals(listOf("rest", "walk", "vehicle", "rest"), r.phases.map { it.activity })
        assertEquals("bike", r.phases[2].userActivity)
    }

    @Test fun `a short GPS gap inside a drive keeps one phase`() {
        val s = Sim("2026-12-10T07:00:00Z")
        s.still(10)
        s.move(10, 90.0, "vehicle")
        s.gap(5, "no_fix", 7_000.0, "vehicle")
        s.move(10, 90.0, "vehicle")
        s.still(30)
        val r = PhaseLabeler.label(s.fixes, p)
        assertEquals(1, r.phases.count { it.activity == "vehicle" })
    }

    @Test fun `ids are stable across re-runs and a phase that goes on keeps its id`() {
        val s = commute()
        val a = PhaseLabeler.label(s.fixes, p)
        val b = PhaseLabeler.label(s.fixes, p)
        assertEquals(a.labels, b.labels)
        // The window of the next upload starts inside the last rest: it keeps the id of the previous upload's phase.
        val tail = s.fixes.takeLast(5)
        val cursor = PhaseLabeler.Cursor(a.phases.last().phaseId, "rest", s.fixes[s.fixes.size - 6].t)
        val c = PhaseLabeler.label(tail, p, cursor = cursor)
        assertTrue(c.labels.all { it.phaseId == a.phases.last().phaseId })
        // A different activity does not inherit.
        val d = PhaseLabeler.label(tail, p, cursor = PhaseLabeler.Cursor(1L, "walk", s.fixes[s.fixes.size - 6].t))
        assertTrue(d.labels.all { it.phaseId != 1L })
    }

    @Test fun `vocabulary mapping`() {
        assertEquals("vehicle", Phases.fromMode("train"))
        assertEquals("vehicle", Phases.fromMode("other_vehicle"))
        assertEquals("unknown", Phases.fromMode("other"))
        assertEquals("unknown", Phases.fromMode(null))
        assertEquals("unknown", Phases.clean("hovercraft"))
        assertEquals("bike", Phases.clean("bike"))
    }

    @Test fun `empty trace gives nothing`() {
        val r = PhaseLabeler.label(emptyList(), p)
        assertTrue(r.labels.isEmpty() && r.phases.isEmpty())
    }
}
