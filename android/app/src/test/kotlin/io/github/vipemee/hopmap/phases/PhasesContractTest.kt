package io.github.vipemee.hopmap.phases

import io.github.vipemee.hopmap.days.DayParams
import io.github.vipemee.hopmap.days.Fix
import io.github.vipemee.hopmap.days.Sim
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** PH-3, PH-4, PH-5: the 3B marker, the day records, and the contract round trip on a synthetic day (invented coordinates). */
class PhasesContractTest {

    private val p = DayParams()

    private fun day(): Sim {
        val s = Sim("2026-12-10T07:00:00Z")
        s.still(30); s.move(3, 4.5, "walking"); s.move(25, 48.0, "vehicle"); s.still(60)
        return s
    }

    private fun features(fixes: List<Fix>): JSONArray = JSONArray().also { a ->
        for (f in fixes) a.put(JSONObject().put("type", "Feature")
            .put("geometry", JSONObject().put("type", "Point").put("coordinates", JSONArray().put(f.lon).put(f.lat)))
            .put("properties", JSONObject().put("timestamp", java.time.Instant.ofEpochMilli(f.t).toString()).put("accuracy_m", f.acc).put("movement", f.movement)))
    }

    @Test fun `write then read gives the labels back and a phase id is the first point's epoch ms`() {
        val s = day()
        val r = PhaseLabeler.label(s.fixes, p)
        val a = features(s.fixes)
        var i = 0
        LabelCodec.stamp(a) { r.labels[i++] }
        assertEquals(r.labels, LabelCodec.resolve(a).map { it!! })
        // The viewer's conversion: Date.parse(ISO) of the first point of a phase equals its phase_id.
        for (ph in r.phases) {
            val first = (0 until a.length()).first { LabelCodec.resolve(a)[it]!!.phaseId == ph.phaseId }
            val ms = java.time.Instant.parse(a.getJSONObject(first).getJSONObject("properties").getString("timestamp")).toEpochMilli()
            assertEquals(ph.phaseId, ms)
        }
        // At most one group per phase is written.
        val written = (0 until a.length()).count { a.getJSONObject(it).getJSONObject("properties").has("activity") }
        assertEquals(r.phases.size, written)
    }

    @Test fun `3B a new refine_version changes nothing already uploaded until the owner taps`() {
        val s = day()
        val fresh = PhaseLabeler.label(s.fixes, p)
        // First base: every day is stored with the current version.
        val first = BaseLabels.compute(s.fixes, fresh, DayLabelStore(), relabelAll = false, current = 1)
        assertEquals(fresh.labels, first.labels)
        assertEquals(0, first.store.pendingDays(1))
        // The algorithm changes (version 2): the next base still writes the uploaded labels.
        val other = fresh.labels.map { Label("walk", 1L, 50, true) } // what a changed algorithm might say
        val changed = PhaseLabeler.Result(other, fresh.phases, fresh.completeUntilTs)
        val stored = DayLabelStore.fromJson(first.store.toJson()) // survives its own JSON
        assertEquals(1, stored.pendingDays(2))
        val later = BaseLabels.compute(s.fixes, changed, stored, relabelAll = false, current = 2)
        assertEquals(fresh.labels, later.labels)
        assertEquals(1, later.keptOldDays)
        assertEquals(1, later.store.pendingDays(2))
        // The owner taps: the new labels go out and the day is stored under the new version.
        val tapped = BaseLabels.compute(s.fixes, changed, stored, relabelAll = true, current = 2)
        assertEquals(other, tapped.labels)
        assertEquals(0, tapped.store.pendingDays(2))
        assertNotEquals(fresh.labels, tapped.labels)
    }

    @Test fun `a day at the current version is labelled fresh at every base (live labels settle)`() {
        val s = day()
        val fresh = PhaseLabeler.label(s.fixes, p)
        val store = BaseLabels.compute(s.fixes, fresh, DayLabelStore(), false, 1).store
        val other = PhaseLabeler.Result(fresh.labels.map { Label("run", 2L, null, true) }, fresh.phases, 0L)
        assertEquals(other.labels, BaseLabels.compute(s.fixes, other, store, false, 1).labels)
    }

    @Test fun `the label store round trips and an unreadable store reads as empty`() {
        val e = DayLabelStore(mapOf("2026-12-10" to DayLabelStore.Entry(1, listOf(DayLabelStore.Run(1_000L, Label("walk", 1_000L, 80, true))))))
        val back = DayLabelStore.fromJson(e.toJson())
        assertEquals(Label("walk", 1_000L, 80, true), back.days.getValue("2026-12-10").labelAt(5_000L))
        assertEquals(0, DayLabelStore.fromJson("not json").days.size)
        assertEquals(0, DayLabelStore.fromJson(null).days.size)
    }
}
