package io.github.vipemee.hopmap.ui

import io.github.vipemee.hopmap.group.GroupPositions
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

/** Who a position stands for, on the map and on the direction screen. */
class MemberPointsTest {
    private fun at(time: String, sender: String?) = JSONObject(
        """{"type":"Feature","geometry":{"type":"Point","coordinates":[2.0,48.0]},"properties":{"timestamp":"2026-12-31T$time:00.000Z"}}""",
    ).also { f -> sender?.let { f.getJSONObject("properties").put(GroupPositions.SENDER, it) } }

    private val people = MemberPoints.People("me", mapOf("me" to "alice", "tablet" to "alice", "b1" to "bob", "b2" to "bob"), setOf("me", "tablet", "b1", "b2", "c"), "alice")

    @Test fun `one per person, one per phone of the own account, nobody who left`() {
        val points = JSONArray(listOf(at("10:00", "b1"), at("10:05", "B2"), at("10:02", "c"), at("10:03", "tablet"), at("10:04", "me"), at("10:06", "gone")))
        assertEquals(mapOf("bob" to 1, "c" to 2, "own:tablet" to 3, "own:self" to 4), MemberPoints.newest(points, people))
    }

    @Test fun `the newest wins whatever the order`() {
        assertEquals(mapOf("bob" to 0), MemberPoints.newest(JSONArray(listOf(at("10:05", "b2"), at("10:00", "b1"))), people))
    }

    @Test fun `alone, the only point is this phone`() {
        assertEquals(mapOf("own:self" to 0), MemberPoints.newest(JSONArray(listOf(at("10:00", null))), MemberPoints.People(null, emptyMap(), emptySet(), null)))
    }
}
