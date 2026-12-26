package io.github.vipemee.hopmap.sync

import io.github.vipemee.hopmap.util.DeviceName
import org.json.JSONObject

/**
 * OF-B6: the username of a group member: the optional property `hopmap_username` of the encrypted position. Absent when the owner set
 * none; older apps ignore it. A received value comes from another phone: it is cleaned and cut like a typed one.
 */
object GroupUsername {
    const val PROP = "hopmap_username"

    fun stamp(properties: JSONObject, username: String) {
        val v = DeviceName.clean(username)
        if (v.isEmpty()) properties.remove(PROP) else properties.put(PROP, v)
    }

    /** The name a member sent, or null. */
    fun read(properties: JSONObject?): String? = DeviceName.clean(properties?.optString(PROP, "")).ifEmpty { null }
}
