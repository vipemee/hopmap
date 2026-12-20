package io.github.vipemee.hopmap.phases

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** PH-2 and PH-5: the contract round trip (write, read with a tolerant reader, old file, carry-forward). Synthetic data. */
class LabelCodecTest {

    private fun feature(tsMs: Long, event: Boolean = false): JSONObject {
        val props = JSONObject().put("timestamp", java.time.Instant.ofEpochMilli(tsMs).toString()).put("accuracy_m", 10)
        return JSONObject().put("type", "Feature").put("properties", props)
            .put("geometry", if (event) JSONObject.NULL else JSONObject().put("type", "Point").put("coordinates", JSONArray().put(1.0).put(2.0)))
    }

    private val walk1 = Label("walk", 1_000L, 80, false)
    private val drive = Label("vehicle", 5_000L, 90, true)

    private fun file(labels: List<Label?>, events: Set<Int> = emptySet()): JSONArray {
        val a = JSONArray()
        labels.indices.forEach { a.put(feature(1_000L + it * 1000L, it in events)) }
        LabelCodec.stamp(a) { f -> labels[Math.round((java.time.Instant.parse(f.getJSONObject("properties").getString("timestamp")).toEpochMilli() - 1_000L) / 1000.0).toInt()] }
        return a
    }

    private fun props(a: JSONArray, i: Int) = a.getJSONObject(i).getJSONObject("properties")

    @Test fun `carry-forward writes a group once per change and the reader restores every point`() {
        val labels = listOf(walk1, walk1, walk1, drive, drive, Label.NONE, Label.NONE)
        val a = file(labels)
        assertTrue(props(a, 0).has("activity")); assertFalse(props(a, 1).has("activity")); assertFalse(props(a, 2).has("phase_id"))
        assertTrue(props(a, 3).has("activity")); assertFalse(props(a, 4).has("refined"))
        // back to unknown is stated explicitly (omission means "same as before", never "default")
        assertEquals("unknown", props(a, 5).getString("activity"))
        assertEquals(0L, props(a, 5).getLong("phase_id"))
        assertFalse(props(a, 5).getBoolean("refined"))
        assertFalse(props(a, 5).has("activity_conf"))
        assertEquals(labels, LabelCodec.resolve(a))
    }

    @Test fun `a default first point writes nothing and still reads as default`() {
        val a = file(listOf(Label.NONE, Label.NONE, walk1))
        assertFalse(props(a, 0).has("activity")); assertFalse(props(a, 1).has("phase_id"))
        assertEquals(listOf(Label.NONE, Label.NONE, walk1), LabelCodec.resolve(a))
    }

    @Test fun `events are skipped and do not break the chain`() {
        val a = file(listOf(walk1, null, walk1, drive), events = setOf(1))
        assertFalse(props(a, 1).has("activity"))
        assertFalse(props(a, 2).has("activity")) // same group as the point before the event
        val r = LabelCodec.resolve(a)
        assertNull(r[1]); assertEquals(walk1, r[2]); assertEquals(drive, r[3])
    }

    @Test fun `a delta is read on its own, its first point states the group`() {
        val delta = file(listOf(drive, drive, drive))
        assertTrue(props(delta, 0).has("activity") && props(delta, 0).has("phase_id"))
        assertEquals(listOf(drive, drive, drive), LabelCodec.resolve(delta))
    }

    @Test fun `an old file without any field reads as unlabelled, an unknown word as unknown, a future key is ignored`() {
        val old = JSONArray().put(feature(1_000L)).put(feature(2_000L))
        assertEquals(listOf(Label.NONE, Label.NONE), LabelCodec.resolve(old))
        val f = JSONArray().put(feature(1_000L))
        props(f, 0).put("activity", "hovercraft").put("phase_id", 7L).put("future_key", 1)
        assertEquals(Label("unknown", 7L, null, false), LabelCodec.resolve(f)[0])
    }

    @Test fun `file fields and the phase record`() {
        val env = LabelCodec.putFileFields(JSONObject(), 5_000L, 60)
        assertEquals(1, env.getInt("phases_version")); assertEquals(Phases.REFINE_VERSION, env.getInt("refine_version"))
        assertEquals(5_000L, env.getLong("phases_complete_until_ts")); assertEquals(60, env.getInt("tz_offset_min"))
        val none = LabelCodec.putFileFields(JSONObject(), 0L, null)
        assertFalse(none.has("phases_complete_until_ts")); assertFalse(none.has("tz_offset_min"))
        val rec = LabelCodec.phaseJson(PhaseRec(5_000L, 5_000L, 9_000L, "vehicle", 90, true, "vehicle", 18_400L, 1_500_000L, 61))
        assertEquals("user", rec.getString("refined_by")); assertEquals(61, rec.getInt("point_count"))
        assertFalse(rec.has("parking_ref"))
    }

    @Test fun `the label bytes per point are small`() {
        // 600 points, 4 phases: only the 4 changes carry a group.
        val labels = List(600) { i -> Label("walk", 1_000L + (i / 150) * 150_000L, 80, i < 450) }
        val plain = JSONArray().also { a -> labels.indices.forEach { a.put(feature(1_000L + it * 1000L)) } }
        val stamped = file(labels)
        val extra = stamped.toString().length - plain.toString().length
        assertTrue("extra $extra bytes", extra / 600.0 < 3.0)
    }
}
