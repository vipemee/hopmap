package io.github.vipemee.hopmap.phases

import io.github.vipemee.hopmap.days.DayBuilder
import io.github.vipemee.hopmap.days.DayParams
import io.github.vipemee.hopmap.days.PlaceTable
import io.github.vipemee.hopmap.days.Sim
import io.github.vipemee.hopmap.sync.DaysUpload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/** PH-4: the day's phase records are the day view's stays and trips (invented coordinates). */
class DayPhasesTest {

    private val p = DayParams()

    private fun day(): Sim {
        val s = Sim("2026-12-10T07:00:00Z")
        s.still(30); s.move(3, 4.5, "walking"); s.move(25, 48.0, "vehicle"); s.still(60)
        return s
    }

    @Test fun `the day records are the day view's stays and trips`() {
        val s = day()
        val sum = DayBuilder.build(s.fixes, p, ZoneId.of("UTC"), PlaceTable(emptyList(), p.stayRadiusM),
            java.time.Instant.parse("2027-01-01T00:00:00Z").toEpochMilli(), emptyMap(), emptyMap())["2026-12-10"]!!
        val recs = DayPhases.of(sum)
        assertEquals(listOf("rest", "walk", "vehicle", "rest"), recs.map { it.activity })
        assertEquals(recs.map { it.start }, recs.map { it.phaseId })
        assertTrue(recs.all { it.refined }) // the day is final
        // The same phases as the point labels (same ids).
        val labelled = PhaseLabeler.label(s.fixes, p)
        assertEquals(labelled.phases.map { it.phaseId }, recs.map { it.phaseId })
        // Parking: the rest after a drive that a parking record ended.
        val drive = recs.first { it.activity == "vehicle" }
        assertEquals("parking", DayPhases.of(sum, setOf(drive.start)).last().activity)
    }

    @Test fun `an unchanged day produces the same upload signature, and a phases record rides in the month file`() {
        val s = day()
        val sum = DayBuilder.build(s.fixes, p, ZoneId.of("UTC"), PlaceTable(emptyList(), p.stayRadiusM),
            java.time.Instant.parse("2027-01-01T00:00:00Z").toEpochMilli(), emptyMap(), emptyMap())["2026-12-10"]!!
        assertEquals(DaysUpload.signature(listOf(sum)), DaysUpload.signature(listOf(sum)))
        val env = DaysUpload.monthEnvelope("2026-12", 1, "2026-12-11T00:00:00Z", listOf(sum))
        assertEquals(Phases.PHASES_VERSION, env.getInt("phases_version"))
        assertEquals(Phases.REFINE_VERSION, env.getInt("refine_version"))
        val ps = env.getJSONArray("days").getJSONObject(0).getJSONArray("phases")
        assertEquals(4, ps.length())
        assertFalse(ps.toString().contains("\"lat\""))
        assertFalse(ps.toString().contains("\"lon\""))
    }

}
