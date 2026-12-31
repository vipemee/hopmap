package io.github.vipemee.hopmap.group

import io.github.vipemee.hopmap.sync.GroupUsername
import io.github.vipemee.hopmap.util.Padding
import io.github.vipemee.pond.Cloud
import io.github.vipemee.pond.GroupMessages
import org.json.JSONObject

/**
 * GT5: the meeting point of a group: one MLS message per phone, `meet/<memberId>.bin`, written when its user proposes a point or
 * cancels it (docs/BACKEND-WEBDAV.md). No Android here: tested with two phones and a server in memory.
 *
 * A group has one meeting point: the newest of its files, even when it is cancelled or over, so that every phone finds the same one.
 */
object MeetingPoints {
    const val FOLDER = "meet"
    private const val VERSION = 1
    private const val KIND = "meet"
    /** Added to what was read: when, by the clock of this phone. */
    private const val SEEN = "_seen"

    /** [at], [until]: when it was proposed (or cancelled) and when it ends. A cancelled one has no place any more. */
    class Meeting(
        val id: String, val at: Long, val until: Long, val lat: Double, val lon: Double, val name: String?, val cancelled: Boolean,
        /** Member id of the phone it comes from, as MLS says. */
        val by: String,
    ) {
        fun live(nowMs: Long) = !cancelled && nowMs < until
    }

    fun file(folder: String, memberId: String) = "$folder/$FOLDER/$memberId.bin"

    fun toJson(m: Meeting): JSONObject = JSONObject().put("v", VERSION).put("kind", KIND).put("id", m.id).put("at", m.at).put("until", m.until).also { o ->
        if (m.cancelled) o.put("cancelled", true) else o.put("lat", m.lat).put("lon", m.lon)
        GroupUsername.stamp(o, m.name.orEmpty())
    }

    /** Null for anything that is not a meeting point this version knows. */
    fun parse(o: JSONObject, by: String): Meeting? = try {
        val cancelled = o.optBoolean("cancelled")
        val lat = if (cancelled) 0.0 else o.getDouble("lat")
        val lon = if (cancelled) 0.0 else o.getDouble("lon")
        val sent = o.getLong("at")
        // The clock of the sender may be ahead: a point is never newer than its first reading, and it lasts as long as it says.
        val at = minOf(sent, o.optLong(SEEN, sent))
        val id = o.getString("id")
        if (o.optInt("v") != VERSION || o.optString("kind") != KIND || id.isEmpty() || lat !in -90.0..90.0 || lon !in -180.0..180.0) null
        else Meeting(id, at, at + (o.getLong("until") - sent), lat, lon, GroupUsername.read(o), cancelled, by)
    } catch (e: Exception) {
        null
    }

    /** Padded to a multiple of [bucket] bytes: the size does not tell a proposal from a cancellation. */
    fun seal(messages: GroupMessages, m: Meeting, bucket: Int): ByteArray =
        messages.encryptApplicationMessage(Padding.padJson(toJson(m).toString(), bucket).toByteArray())

    /** As [GroupPositions.read]: signed by the member the file is named after, read once. Returns the ids of all files, this phone's included. */
    fun read(cloud: Cloud, messages: GroupMessages, folder: String, ownId: String, known: MutableMap<String, GroupPositions.Read>, nowMs: Long): Set<String> =
        GroupPositions.readFolder(cloud, messages, "$folder/$FOLDER", ownId, known) { member, o ->
            requireNotNull(parse(o, member)) { "not a meeting point" }
            o.put(SEEN, nowMs)
        }

    /** The meeting points in [known], of the [members] still there. */
    fun of(known: Map<String, GroupPositions.Read>, members: Collection<String>): List<Meeting> {
        val present = members.map { it.lowercase() }.toSet()
        return known.filterKeys { it.lowercase() in present }.mapNotNull { (id, r) -> r.position?.let { parse(JSONObject(it), id) } }
    }

    fun newest(all: Collection<Meeting>): Meeting? = all.maxWithOrNull(compareBy({ it.at }, { it.by.lowercase() }))
}
